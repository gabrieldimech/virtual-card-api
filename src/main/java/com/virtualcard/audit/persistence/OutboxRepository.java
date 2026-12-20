package com.virtualcard.audit.persistence;

import static com.virtualcard.jooq.Tables.OUTBOX_EVENT;

import com.virtualcard.audit.domain.OutboxEvent;
import java.time.ZoneOffset;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.springframework.stereotype.Repository;

@Repository
public class OutboxRepository {

    private final DSLContext dsl;

    public OutboxRepository(DSLContext dsl) {
        this.dsl = dsl;
    }

    /** Adds the event as unpublished. */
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
}
