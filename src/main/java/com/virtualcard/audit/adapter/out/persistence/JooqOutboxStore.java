package com.virtualcard.audit.adapter.out.persistence;

import static com.virtualcard.jooq.Tables.OUTBOX_EVENT;

import com.virtualcard.audit.application.port.out.OutboxStore;
import com.virtualcard.audit.domain.OutboxEvent;
import com.virtualcard.jooq.tables.records.OutboxEventRecord;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Repository;

@Repository
public class JooqOutboxStore implements OutboxStore {

    private final DSLContext dsl;

    public JooqOutboxStore(DSLContext dsl) {
        this.dsl = dsl;
    }

    /** Adds the event as unpublished. */
    @Override
    public void insert(OutboxEvent event) {
        dsl.insertInto(OUTBOX_EVENT)
                .set(OUTBOX_EVENT.ID, event.id())
                .set(OUTBOX_EVENT.AGGREGATE_TYPE, event.aggregateType())
                .set(OUTBOX_EVENT.AGGREGATE_ID, event.aggregateId())
                .set(OUTBOX_EVENT.EVENT_TYPE, event.eventType())
                .set(OUTBOX_EVENT.PAYLOAD, JSONB.valueOf(event.payload()))
                .set(OUTBOX_EVENT.CREATED_AT, event.createdAt().atOffset(ZoneOffset.UTC))
                .execute();
    }

    /**
     * Locks the next events to publish until the surrounding transaction ends, skipping those another instance has
     * locked.
     *
     * <p>Returns at most one event per aggregate, its oldest unpublished one. A later event is therefore never sent
     * before an earlier one, even if the earlier one failed or is being sent by another instance.
     */
    @Override
    public List<OutboxEvent> lockNextBatch(int limit) {
        var earlier = OUTBOX_EVENT.as("earlier");
        return dsl.selectFrom(OUTBOX_EVENT)
                .where(OUTBOX_EVENT.PUBLISHED_AT.isNull())
                .and(DSL.notExists(DSL.selectOne()
                        .from(earlier)
                        .where(earlier.AGGREGATE_ID.eq(OUTBOX_EVENT.AGGREGATE_ID))
                        .and(earlier.PUBLISHED_AT.isNull())
                        .and(earlier.SEQUENCE_NUMBER.lt(OUTBOX_EVENT.SEQUENCE_NUMBER))))
                .orderBy(OUTBOX_EVENT.SEQUENCE_NUMBER)
                .limit(limit)
                .forUpdate()
                .of(OUTBOX_EVENT)
                .skipLocked()
                .fetch(JooqOutboxStore::toOutboxEvent);
    }

    @Override
    public void markPublished(Collection<UUID> ids, Instant publishedAt) {
        dsl.update(OUTBOX_EVENT)
                .set(OUTBOX_EVENT.PUBLISHED_AT, publishedAt.atOffset(ZoneOffset.UTC))
                .where(OUTBOX_EVENT.ID.in(ids))
                .execute();
    }

    /** @return how many events were deleted */
    @Override
    public int deletePublishedBefore(Instant cutoff) {
        return dsl.deleteFrom(OUTBOX_EVENT)
                .where(OUTBOX_EVENT.PUBLISHED_AT.lt(cutoff.atOffset(ZoneOffset.UTC)))
                .execute();
    }

    private static OutboxEvent toOutboxEvent(OutboxEventRecord row) {
        return new OutboxEvent(
                row.getId(),
                row.getAggregateType(),
                row.getAggregateId(),
                row.getEventType(),
                row.getPayload().data(),
                row.getCreatedAt().toInstant());
    }
}
