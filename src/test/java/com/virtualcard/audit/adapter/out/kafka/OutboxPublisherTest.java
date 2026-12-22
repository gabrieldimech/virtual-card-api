package com.virtualcard.audit.adapter.out.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.virtualcard.audit.application.AuditProperties;
import com.virtualcard.audit.application.port.out.OutboxStore;
import com.virtualcard.audit.domain.OutboxEvent;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaAdminOperations;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(MockitoExtension.class)
class OutboxPublisherTest {

    private static final Instant NOW = Instant.parse("2026-01-01T10:00:00Z");
    private static final KafkaException UNREACHABLE = new KafkaException("Send failed", new TimeoutException("no broker"));

    @Mock
    private OutboxStore outbox;

    @Mock
    private KafkaTemplate<String, String> kafka;

    @Mock
    private KafkaAdminOperations admin;

    @Mock
    private PlatformTransactionManager transactionManager;

    @Mock
    private Clock clock;

    private OutboxPublisher publisher;

    @BeforeEach
    void setUp() {
        AuditProperties properties = new AuditProperties(
                new AuditProperties.Outbox(Duration.ofDays(7), "-"),
                new AuditProperties.Kafka(
                        true, "events", "events-dlt", 1, Duration.ofMillis(500), 10, Duration.ofSeconds(1), Duration.ofSeconds(3),
                        new AuditProperties.ConsumerRetry(Duration.ofSeconds(1), Duration.ofSeconds(30), 8)));
        publisher = new OutboxPublisher(
                outbox,
                kafka,
                admin,
                new TransactionTemplate(transactionManager),
                JsonMapper.builder().build(),
                properties,
                clock);
        at(0);
    }

    @Test
    void sendsBatchesUntilTheOutboxIsEmpty() {
        OutboxEvent first = event();
        OutboxEvent second = event();
        when(outbox.lockNextBatch(10)).thenReturn(List.of(first), List.of(second), List.of());
        when(kafka.send(anyString(), anyString(), anyString())).thenReturn(acknowledged());

        publisher.publishPending();

        verify(kafka)
                .send(
                        "events",
                        first.aggregateId().toString(),
                        "{\"eventId\":\"%s\",\"eventType\":\"Test\",\"aggregateType\":\"CARD\",\"aggregateId\":\"%s\",\"occurredAt\":\"2026-01-01T10:00:00Z\",\"payload\":{\"amount\": 1.50}}"
                                .formatted(first.id(), first.aggregateId()));
        verify(outbox).markPublished(List.of(first.id()), NOW);
        verify(outbox).markPublished(List.of(second.id()), NOW);
    }

    @Test
    void marksOnlyAcknowledgedEventsAndDoesNotBackOffWhileSomeSucceed() {
        OutboxEvent tooLarge = event();
        OutboxEvent refused = event();
        OutboxEvent good = event();
        when(outbox.lockNextBatch(10)).thenReturn(List.of(tooLarge, refused, good));
        when(kafka.send(any(), eq(tooLarge.aggregateId().toString()), any()))
                .thenThrow(new KafkaException("Send failed", new RecordTooLargeException("too large")));
        when(kafka.send(any(), eq(refused.aggregateId().toString()), any()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("refused")));
        when(kafka.send(any(), eq(good.aggregateId().toString()), any())).thenReturn(acknowledged());

        publisher.publishPending();
        verify(outbox).markPublished(List.of(good.id()), NOW);

        publisher.publishPending();
        verify(outbox, times(2)).lockNextBatch(10);
    }

    @Test
    void stopsTheBatchWhenKafkaIsUnreachable() {
        when(outbox.lockNextBatch(10)).thenReturn(List.of(event(), event(), event()));
        when(kafka.send(anyString(), anyString(), anyString())).thenThrow(UNREACHABLE);

        publisher.publishPending();

        verify(kafka, times(1)).send(anyString(), anyString(), anyString());
        verify(outbox).markPublished(List.of(), NOW);
    }

    @Test
    void backsOffLongerAfterEachFailureUpToTheMaximumAndResetsAfterSuccess() {
        doThrow(UNREACHABLE).when(admin).createOrModifyTopics(any(), any());

        assertAttempts(0, true);
        assertAttempts(999, false);
        assertAttempts(1_000, true); // then waits 2s
        assertAttempts(2_999, false);
        assertAttempts(3_000, true); // would wait 4s, capped at 3s
        assertAttempts(5_999, false);
        assertAttempts(6_000, true);
        verifyNoInteractions(outbox, kafka);

        reset(admin);
        when(outbox.lockNextBatch(anyInt())).thenReturn(List.of());
        assertAttempts(9_000, true);

        // Topic known, so a failure now comes from the outbox read; the backoff starts at 1s again
        when(outbox.lockNextBatch(anyInt())).thenThrow(new IllegalStateException("database"));
        at(9_001);
        publisher.publishPending();
        verify(admin, never()).createOrModifyTopics(any(), any());
        assertAttempts(10_000, false);
        assertAttempts(10_001, true);
    }

    private void assertAttempts(long millis, boolean expected) {
        at(millis);
        clearInvocations(admin);
        publisher.publishPending();
        verify(admin, times(expected ? 1 : 0)).createOrModifyTopics(any(), any());
        clearInvocations(admin);
    }

    private void at(long millis) {
        when(clock.instant()).thenReturn(NOW.plusMillis(millis));
    }

    @SuppressWarnings("unchecked")
    private static CompletableFuture<SendResult<String, String>> acknowledged() {
        return CompletableFuture.completedFuture(mock(SendResult.class));
    }

    private static OutboxEvent event() {
        return new OutboxEvent(UUID.randomUUID(), "CARD", UUID.randomUUID(), "Test", "{\"amount\": 1.50}", NOW);
    }
}
