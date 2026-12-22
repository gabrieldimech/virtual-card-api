package com.virtualcard.audit.adapter.out.kafka;

import static com.virtualcard.common.domain.MoneyFixtures.eur;
import static com.virtualcard.jooq.Tables.AUDIT_LOG;
import static com.virtualcard.jooq.Tables.OUTBOX_EVENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.virtualcard.PostgresTestConfiguration;
import com.virtualcard.card.application.CardService;
import com.virtualcard.card.application.CreateCardCommand;
import com.virtualcard.card.domain.CardType;
import com.virtualcard.transaction.application.PaymentResult;
import com.virtualcard.transaction.application.PaymentService;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.jooq.DSLContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import org.testcontainers.kafka.KafkaContainer;

/** Starts the application without Kafka, then starts, stops and restarts Kafka while it runs. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "audit.kafka.enabled=true",
            // Shorter waits, so the test does not take minutes
            "audit.kafka.initial-backoff=200ms",
            "audit.kafka.max-backoff=1s",
            "spring.kafka.admin.operation-timeout=2s",
            "spring.kafka.admin.properties.[request.timeout.ms]=1000",
            "spring.kafka.admin.properties.[default.api.timeout.ms]=2000",
            "spring.kafka.producer.properties.[max.block.ms]=1000",
            "spring.kafka.producer.properties.[request.timeout.ms]=1000",
            "spring.kafka.producer.properties.[delivery.timeout.ms]=2000",
            "spring.kafka.properties.[reconnect.backoff.max.ms]=500",
            "spring.kafka.consumer.properties.[metadata.max.age.ms]=1000"
        })
@Import(PostgresTestConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
@DirtiesContext // The scheduler would keep looking for the stopped Kafka while other tests run
class KafkaOutageIT {

    private static final String FAILED = "Outbox publishing failed";

    /** Fixed, because the application needs the address before Kafka runs and it must survive a restart. */
    private static final int PORT = freePort();

    private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0");

    static {
        KAFKA.setPortBindings(List.of(PORT + ":9092"));
    }

    @DynamicPropertySource
    static void kafkaAddress(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", () -> "localhost:" + PORT);
    }

    @AfterAll
    static void removeKafka() {
        KAFKA.stop();
    }

    @LocalServerPort
    private int port;

    @Autowired
    private CardService cards;

    @Autowired
    private PaymentService payments;

    @Autowired
    private DSLContext dsl;

    @Test
    void paymentsWorkWithoutKafkaAndEventsAreSentOnceItIsBack(CapturedOutput output) {
        // Kafka has never been up
        assertReady();
        UUID cardId = cards.createCard(
                        new CreateCardCommand("Test Cardholder", CardType.STANDARD, eur("100.00")), newKey())
                .id();
        assertSpendSucceeds(cardId, "90.00");
        awaitFailures(output, 1);
        assertThat(unpublished(cardId)).isEqualTo(2);

        KAFKA.start();
        awaitAllPublished(cardId);

        // Kafka stops while the application is connected to it
        KAFKA.getDockerClient().stopContainerCmd(KAFKA.getContainerId()).exec();
        int failuresBefore = failures(output);
        assertSpendSucceeds(cardId, "80.00");
        awaitFailures(output, failuresBefore + 1);
        assertThat(unpublished(cardId)).isEqualTo(1);
        assertReady();

        KAFKA.getDockerClient().startContainerCmd(KAFKA.getContainerId()).exec();
        awaitAllPublished(cardId);

        assertThat(CardEventsReader.read("localhost:" + PORT, "card-events", cardId, 3))
                .extracting(message -> message.value().contains("CardCreated"))
                .startsWith(true, false, false);

        // The audit consumer, also started without Kafka, has caught up too
        await().atMost(Duration.ofSeconds(60))
                .untilAsserted(() -> assertThat(dsl.fetchCount(AUDIT_LOG, AUDIT_LOG.AGGREGATE_ID.eq(cardId)))
                        .isEqualTo(3));
    }

    private void assertSpendSucceeds(UUID cardId, String expectedBalance) {
        assertThat(payments.spend(cardId, eur("10"), newKey()))
                .isInstanceOfSatisfying(PaymentResult.Approved.class, approved -> assertThat(approved.newBalance())
                        .isEqualTo(eur(expectedBalance)));
    }

    private void assertReady() {
        assertThat(RestClient.create("http://localhost:" + port)
                        .get()
                        .uri("/actuator/health/readiness")
                        .retrieve()
                        .body(String.class))
                .contains("UP");
    }

    private void awaitAllPublished(UUID cardId) {
        await().atMost(Duration.ofSeconds(60))
                .untilAsserted(() -> assertThat(unpublished(cardId)).isZero());
    }

    private static void awaitFailures(CapturedOutput output, int count) {
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(failures(output)).isGreaterThanOrEqualTo(count));
    }

    private static int failures(CapturedOutput output) {
        return (int) output.getAll().lines().filter(line -> line.contains(FAILED)).count();
    }

    private int unpublished(UUID cardId) {
        return dsl.fetchCount(OUTBOX_EVENT, OUTBOX_EVENT.AGGREGATE_ID.eq(cardId), OUTBOX_EVENT.PUBLISHED_AT.isNull());
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }
}
