package com.virtualcard.idempotency.adapter.out.persistence;

import static com.virtualcard.jooq.Tables.IDEMPOTENCY_KEY;

import com.virtualcard.idempotency.application.port.out.IdempotencyStore;
import com.virtualcard.idempotency.domain.IdempotencyRecord;
import com.virtualcard.idempotency.domain.IdempotentOperation;
import com.virtualcard.jooq.tables.records.IdempotencyKeyRecord;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Repository;

@Repository
public class JooqIdempotencyStore implements IdempotencyStore {

    private final DSLContext dsl;

    public JooqIdempotencyStore(DSLContext dsl) {
        this.dsl = dsl;
    }

    @Override
    public Optional<IdempotencyRecord> find(String key, IdempotentOperation operation) {
        return dsl.selectFrom(IDEMPOTENCY_KEY)
                .where(IDEMPOTENCY_KEY.KEY.eq(key))
                .and(IDEMPOTENCY_KEY.OPERATION.eq(operation.name()))
                .fetchOptional(JooqIdempotencyStore::toIdempotencyRecord);
    }

    /**
     * Stores the outcome of a request.
     *
     * @throws org.springframework.dao.DuplicateKeyException if the key was already used for this operation, which
     *     is how a race between two requests with the same key is detected
     */
    @Override
    public void insert(IdempotencyRecord record) {
        dsl.insertInto(IDEMPOTENCY_KEY)
                .set(IDEMPOTENCY_KEY.KEY, record.key())
                .set(IDEMPOTENCY_KEY.OPERATION, record.operation().name())
                .set(IDEMPOTENCY_KEY.REQUEST_HASH, record.requestHash())
                .set(IDEMPOTENCY_KEY.RESPONSE_STATUS, record.responseStatus())
                .set(IDEMPOTENCY_KEY.RESPONSE_BODY, record.responseBody())
                .set(IDEMPOTENCY_KEY.RESOURCE_ID, record.resourceId())
                .set(IDEMPOTENCY_KEY.CREATED_AT, record.createdAt().atOffset(ZoneOffset.UTC))
                .execute();
    }

    /** The keys are picked in a CTE because PostgreSQL runs a locking CTE exactly once, so the limit always holds. */
    @Override
    public int deleteCreatedBefore(Instant cutoff, int limit) {
        var oldest = DSL.name("oldest")
                .as(DSL.select(IDEMPOTENCY_KEY.KEY, IDEMPOTENCY_KEY.OPERATION)
                        .from(IDEMPOTENCY_KEY)
                        .where(IDEMPOTENCY_KEY.CREATED_AT.lt(cutoff.atOffset(ZoneOffset.UTC)))
                        .orderBy(IDEMPOTENCY_KEY.CREATED_AT)
                        .limit(limit)
                        .forUpdate()
                        .skipLocked());
        return dsl.with(oldest)
                .delete(IDEMPOTENCY_KEY)
                .where(DSL.row(IDEMPOTENCY_KEY.KEY, IDEMPOTENCY_KEY.OPERATION)
                        .in(DSL.select(oldest.field(IDEMPOTENCY_KEY.KEY), oldest.field(IDEMPOTENCY_KEY.OPERATION))
                                .from(oldest)))
                .execute();
    }

    private static IdempotencyRecord toIdempotencyRecord(IdempotencyKeyRecord row) {
        return new IdempotencyRecord(
                row.getKey(),
                IdempotentOperation.valueOf(row.getOperation()),
                row.getRequestHash(),
                row.getResponseStatus(),
                row.getResponseBody(),
                row.getResourceId(),
                row.getCreatedAt().toInstant());
    }
}
