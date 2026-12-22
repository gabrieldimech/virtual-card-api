package com.virtualcard.audit.adapter.out.persistence;

import static com.virtualcard.jooq.Tables.OUTBOX_EVENT;
import static org.assertj.core.api.Assertions.assertThat;

import com.virtualcard.PostgresTestConfiguration;
import com.virtualcard.audit.adapter.out.kafka.OutboxPublisher;
import com.virtualcard.audit.application.OutboxCleanup;
import com.virtualcard.audit.application.port.out.OutboxStore;
import com.virtualcard.audit.domain.OutboxEvent;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.jooq.DSLContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;

/** Not transactional, so row locks are seen by other connections. Publishing is switched off. */
@SpringBootTest
@Import(PostgresTestConfiguration.class)
class JooqOutboxStoreIT {

    private static final Instant NOW = Instant.parse("2026-01-01T10:00:00Z");

    @Autowired
    private OutboxStore outbox;

    @Autowired
    private OutboxCleanup cleanup;

    @Autowired
    private ObjectProvider<OutboxPublisher> publisher;

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private DSLContext dsl;

    private final UUID cardA = UUID.randomUUID();
    private final UUID cardB = UUID.randomUUID();

    @BeforeEach
    void emptyOutbox() {
        dsl.deleteFrom(OUTBOX_EVENT).execute();
    }

    @Test
    void batchHoldsOnlyTheOldestUnpublishedEventOfEachCard() {
        OutboxEvent a1 = insert(cardA);
        OutboxEvent a2 = insert(cardA);
        OutboxEvent b1 = insert(cardB);

        assertThat(outbox.lockNextBatch(10)).containsExactly(a1, b1);
        assertThat(outbox.lockNextBatch(1)).containsExactly(a1);

        outbox.markPublished(List.of(a1.id()), NOW);
        assertThat(outbox.lockNextBatch(10)).containsExactly(a2, b1);
    }

    @Test
    void anotherInstanceSkipsLockedEventsAndTheirSuccessors() {
        OutboxEvent a1 = insert(cardA);
        insert(cardA);
        OutboxEvent b1 = insert(cardB);

        transaction.executeWithoutResult(status -> {
            assertThat(outbox.lockNextBatch(1)).containsExactly(a1);

            // Returns at once instead of waiting, and leaves card A's second event alone
            assertThat(CompletableFuture.supplyAsync(() -> outbox.lockNextBatch(10)).orTimeout(10, TimeUnit.SECONDS))
                    .succeedsWithin(Duration.ofSeconds(10))
                    .isEqualTo(List.of(b1));
        });
    }

    @Test
    void cleanupDeletesOnlyEventsPublishedBeforeTheRetentionPeriod() {
        OutboxEvent old = insert(UUID.randomUUID());
        OutboxEvent recent = insert(UUID.randomUUID());
        OutboxEvent unpublished = insert(UUID.randomUUID());
        outbox.markPublished(List.of(old.id()), Instant.now().minus(Duration.ofDays(8)));
        outbox.markPublished(List.of(recent.id()), Instant.now().minus(Duration.ofDays(6)));

        cleanup.deleteOldEvents();

        assertThat(dsl.select(OUTBOX_EVENT.ID).from(OUTBOX_EVENT).fetch(OUTBOX_EVENT.ID))
                .containsExactlyInAnyOrder(recent.id(), unpublished.id());
    }

    @Test
    void thereIsNoPublisherWhenKafkaIsSwitchedOff() {
        assertThat(publisher.getIfAvailable()).isNull();
    }

    private OutboxEvent insert(UUID cardId) {
        OutboxEvent event = new OutboxEvent(UUID.randomUUID(), "CARD", cardId, "Test", "{\"a\": 1.50}", NOW);
        outbox.insert(event);
        return event;
    }
}
