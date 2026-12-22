package com.virtualcard.audit.adapter.in.kafka;

import static com.virtualcard.common.domain.MoneyFixtures.eur;
import static com.virtualcard.jooq.Tables.AUDIT_LOG;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.virtualcard.PostgresTestConfiguration;
import com.virtualcard.audit.adapter.out.kafka.CardEventsReader;
import com.virtualcard.audit.application.port.out.AuditLogStore;
import com.virtualcard.audit.domain.AuditEntry;
import com.virtualcard.card.application.CardService;
import com.virtualcard.card.application.CreateCardCommand;
import com.virtualcard.card.domain.CardType;
import com.virtualcard.jooq.tables.records.AuditLogRecord;
import com.virtualcard.transaction.application.PaymentService;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.jooq.DSLContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.kafka.KafkaContainer;

/** Messages of one card share a partition, so a later one arriving proves the earlier ones were handled. */
@SpringBootTest(
        properties = {"audit.kafka.enabled=true", "spring.kafka.consumer.properties.[metadata.max.age.ms]=1000"})
@Import(PostgresTestConfiguration.class)
class AuditConsumerIT {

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
    private KafkaTemplate<String, String> template;

    @Autowired
    private CardService cards;

    @Autowired
    private PaymentService payments;

    @Autowired
    private DSLContext dsl;

    @MockitoSpyBean
    private AuditLogStore auditLog;

    private final UUID cardId = UUID.randomUUID();

    @Test
    void cardAndPaymentEndUpInTheAuditLog() {
        UUID card = cards.createCard(
                        new CreateCardCommand("Test Cardholder", CardType.STANDARD, eur("100.50")), newKey())
                .id();
        payments.spend(card, eur("1000.00"), newKey());

        awaitRows(card, 2);

        List<AuditLogRecord> rows = auditLogOf(card);
        assertThat(rows)
                .extracting(AuditLogRecord::getEventType)
                .containsExactly("CardCreated", "TransactionRecorded");
        assertThat(rows.getFirst().getPayload().data())
                .contains("\"initialBalance\": 100.50")
                .doesNotContain("Cardholder");
        assertThat(rows.getLast().getPayload().data())
                .contains("\"amount\": 1000.00", "\"status\": \"DECLINED\"", "\"INSUFFICIENT_FUNDS\"");
    }

    @Test
    void eventDeliveredTwiceIsStoredOnce() throws Exception {
        UUID eventId = UUID.randomUUID();
        String event = event(eventId);

        send(event);
        send(event);
        UUID last = UUID.randomUUID();
        send(event(last));

        awaitRows(cardId, 2);
        assertThat(auditLogOf(cardId))
                .extracting(AuditLogRecord::getEventId)
                .containsExactlyInAnyOrder(eventId, last);
        // Both deliveries reached the database, so ON CONFLICT ignored the second
        verify(auditLog, times(2)).insertIfAbsent(isEvent(eventId));
    }

    @ParameterizedTest
    @ValueSource(strings = {"not json", "{\"eventType\":\"NoId\"}", "{\"eventId\":\"not-a-uuid\"}"})
    void invalidMessageGoesToTheDeadLetterTopicWithoutBlockingTheNext(String invalid) throws Exception {
        send(invalid);
        send(event(UUID.randomUUID()));

        // Well before the retries of a temporary failure would be over
        awaitRows(cardId, 1);
        assertThat(CardEventsReader.read(kafka.getBootstrapServers(), "card-events-dlt", cardId, 1))
                .extracting(ConsumerRecord::value)
                .containsExactly(invalid);
    }

    @Test
    void temporaryFailureIsRetried() throws Exception {
        UUID eventId = UUID.randomUUID();
        doThrow(new QueryTimeoutException("database busy"))
                .doCallRealMethod()
                .when(auditLog)
                .insertIfAbsent(isEvent(eventId));

        send(event(eventId));

        awaitRows(cardId, 1);
        verify(auditLog, times(2)).insertIfAbsent(isEvent(eventId));
    }

    private static AuditEntry isEvent(UUID eventId) {
        return argThat(entry -> entry != null && entry.eventId().equals(eventId));
    }

    private void send(String message) throws Exception {
        template.send("card-events", cardId.toString(), message).get(30, TimeUnit.SECONDS);
    }

    private String event(UUID eventId) {
        // newField: producers may add fields without breaking this consumer
        return """
                {"eventId":"%s","eventType":"Test","aggregateType":"CARD","aggregateId":"%s",\
                "occurredAt":"%s","payload":{"amount":1.50},"newField":1}"""
                .formatted(eventId, cardId, Instant.parse("2026-01-01T10:00:00Z"));
    }

    private void awaitRows(UUID card, int expected) {
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(auditLogOf(card)).hasSize(expected));
    }

    private List<AuditLogRecord> auditLogOf(UUID card) {
        return dsl.selectFrom(AUDIT_LOG)
                .where(AUDIT_LOG.AGGREGATE_ID.eq(card))
                .orderBy(AUDIT_LOG.OCCURRED_AT)
                .fetch();
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }
}
