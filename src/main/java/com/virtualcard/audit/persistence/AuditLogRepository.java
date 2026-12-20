package com.virtualcard.audit.persistence;

import static com.virtualcard.jooq.Tables.AUDIT_LOG;

import com.virtualcard.audit.domain.AuditEntry;
import java.time.ZoneOffset;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.springframework.stereotype.Repository;

@Repository
public class AuditLogRepository {

    private final DSLContext dsl;

    public AuditLogRepository(DSLContext dsl) {
        this.dsl = dsl;
    }

    /**
     * Adds the entry unless its event is already in the log.
     *
     * @return whether it was added
     */
    public boolean insertIfAbsent(AuditEntry entry) {
        return dsl.insertInto(AUDIT_LOG)
                        .set(AUDIT_LOG.EVENT_ID, entry.eventId())
                        .set(AUDIT_LOG.EVENT_TYPE, entry.eventType())
                        .set(AUDIT_LOG.AGGREGATE_TYPE, entry.aggregateType())
                        .set(AUDIT_LOG.AGGREGATE_ID, entry.aggregateId())
                        .set(AUDIT_LOG.PAYLOAD, JSONB.valueOf(entry.payload()))
                        .set(AUDIT_LOG.OCCURRED_AT, entry.occurredAt().atOffset(ZoneOffset.UTC))
                        .set(AUDIT_LOG.RECORDED_AT, entry.recordedAt().atOffset(ZoneOffset.UTC))
                        .onConflict(AUDIT_LOG.EVENT_ID)
                        .doNothing()
                        .execute()
                == 1;
    }
}
