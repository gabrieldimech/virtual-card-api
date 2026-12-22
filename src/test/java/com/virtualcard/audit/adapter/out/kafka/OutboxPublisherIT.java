package com.virtualcard.audit.adapter.out.kafka;

import static com.virtualcard.common.domain.MoneyFixtures.eur;
import static com.virtualcard.jooq.Tables.OUTBOX_EVENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.virtualcard.PostgresTestConfiguration;
import com.virtualcard.card.application.CardService;
import com.virtualcard.card.application.CreateCardCommand;
import com.virtualcard.card.domain.CardType;
import com.virtualcard.jooq.tables.records.OutboxEventRecord;
import com.virtualcard.transaction.application.PaymentService;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.jooq.DSLContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.ProducerFactory;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = "audit.kafka.enabled=true")
@Import(PostgresTestConfiguration.class)
class OutboxPublisherIT {

    @TestConfiguration(proxyBeanMethods = false)
    static class KafkaConfiguration {

        @Bean
        @ServiceConnection
        KafkaContainer kafka() {
            return new KafkaContainer("apache/kafka:4.4.0");
        }
    }

    @Autowired
    private KafkaContainer kafka;

    @Autowired
    private ProducerFactory<?, ?> producerFactory;

    @Autowired
    private CardService cards;

    @Autowired
    private PaymentService payments;

    @Autowired
    private DSLContext dsl;

    @Autowired
    private JsonMapper json;

    @Test
    void eventsReachTheTopicInOrderKeyedByCardAndAreMarkedPublished() {
        UUID cardId = cards.createCard(
                        new CreateCardCommand("Test Cardholder", CardType.STANDARD, eur("100.00")), newKey())
                .id();
        payments.spend(cardId, eur("30.50"), newKey());
        payments.spend(cardId, eur("1000.00"), newKey());

        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(outboxOf(cardId))
                        .hasSize(3)
                        .allSatisfy(row -> assertThat(row.getPublishedAt()).isNotNull()));

        List<OutboxEventRecord> rows = outboxOf(cardId);
        List<ConsumerRecord<String, String>> messages =
                CardEventsReader.read(kafka.getBootstrapServers(), "card-events", cardId, 3);
        assertThat(messages).hasSize(3).extracting(ConsumerRecord::key).containsOnly(cardId.toString());
        for (int i = 0; i < 3; i++) {
            JsonNode message = json.readTree(messages.get(i).value());
            assertThat(message.get("eventId").asString())
                    .isEqualTo(rows.get(i).getId().toString());
            assertThat(message.get("eventType").asString())
                    .isEqualTo(rows.get(i).getEventType());
            assertThat(message.get("payload"))
                    .isEqualTo(json.readTree(rows.get(i).getPayload().data()));
        }
        assertThat(messages.get(1).value()).contains("\"amount\": 30.50").doesNotContain("Cardholder");
    }

    @Test
    void producerWaitsForAllReplicasAndIsIdempotent() {
        assertThat(producerFactory.getConfigurationProperties())
                .containsEntry("acks", "all")
                .containsEntry("enable.idempotence", "true");
    }

    private List<OutboxEventRecord> outboxOf(UUID cardId) {
        return dsl.selectFrom(OUTBOX_EVENT)
                .where(OUTBOX_EVENT.AGGREGATE_ID.eq(cardId))
                .orderBy(OUTBOX_EVENT.SEQUENCE_NUMBER)
                .fetch();
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }
}
