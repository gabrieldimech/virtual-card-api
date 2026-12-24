package com.virtualcard.idempotency.adapter.out.persistence;

import static com.virtualcard.idempotency.domain.IdempotentOperation.SPEND;
import static com.virtualcard.idempotency.domain.IdempotentOperation.TOP_UP;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.virtualcard.PersistenceSlice;
import com.virtualcard.idempotency.application.port.out.IdempotencyStore;
import com.virtualcard.idempotency.domain.IdempotencyRecord;
import com.virtualcard.idempotency.domain.IdempotentOperation;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;

@PersistenceSlice
class JooqIdempotencyStoreIT {

    @Autowired
    private IdempotencyStore idempotency;

    @ParameterizedTest
    @EnumSource(IdempotentOperation.class)
    void insertsAndFindsRecordWithBodyUnchanged(IdempotentOperation operation) {
        IdempotencyRecord record = record("key-1", operation);

        idempotency.insert(record);

        assertThat(idempotency.find("key-1", operation)).contains(record);
    }

    @Test
    void findIsEmptyForUnknownKeyOrOtherOperation() {
        idempotency.insert(record("key-1", SPEND));

        assertThat(idempotency.find("key-2", SPEND)).isEmpty();
        assertThat(idempotency.find("key-1", TOP_UP)).isEmpty();
    }

    @Test
    void sameKeyCanBeUsedForDifferentOperations() {
        IdempotencyRecord spend = record("key-1", SPEND);
        IdempotencyRecord topUp = record("key-1", TOP_UP);

        idempotency.insert(spend);
        idempotency.insert(topUp);

        assertThat(idempotency.find("key-1", SPEND)).contains(spend);
        assertThat(idempotency.find("key-1", TOP_UP)).contains(topUp);
    }

    @Test
    void rejectsSameKeyAndOperationTwice() {
        idempotency.insert(record("key-1", SPEND));

        assertThatExceptionOfType(DuplicateKeyException.class)
                .isThrownBy(() -> idempotency.insert(record("key-1", SPEND)));
    }

    @Test
    void deletesTheOldestRecordsBeforeTheCutoffUpToTheLimit() {
        Instant cutoff = Instant.parse("2026-01-02T00:00:00Z");
        idempotency.insert(record("newer", SPEND, cutoff.minusSeconds(1)));
        idempotency.insert(record("oldest", SPEND, cutoff.minusSeconds(3)));
        idempotency.insert(record("older", SPEND, cutoff.minusSeconds(2)));
        idempotency.insert(record("at-cutoff", SPEND, cutoff));
        // Same key as a deleted record, but a different operation
        idempotency.insert(record("oldest", TOP_UP, cutoff.plusSeconds(1)));

        assertThat(idempotency.deleteCreatedBefore(cutoff, 2)).isEqualTo(2);
        assertThat(idempotency.find("oldest", SPEND)).isEmpty();
        assertThat(idempotency.find("older", SPEND)).isEmpty();
        assertThat(idempotency.find("newer", SPEND)).isPresent();

        assertThat(idempotency.deleteCreatedBefore(cutoff, 2)).isEqualTo(1);
        assertThat(idempotency.deleteCreatedBefore(cutoff, 2)).isZero();
        assertThat(idempotency.find("at-cutoff", SPEND)).isPresent();
        assertThat(idempotency.find("oldest", TOP_UP)).isPresent();
    }

    private static IdempotencyRecord record(String key, IdempotentOperation operation) {
        return record(key, operation, Instant.parse("2026-01-01T10:00:00.123456Z"));
    }

    private static IdempotencyRecord record(String key, IdempotentOperation operation, Instant createdAt) {
        // Key order and spacing that JSONB would not preserve
        String body = "{\"status\": \"DECLINED\",  \"amount\":10.00}";
        return new IdempotencyRecord(
                key,
                operation,
                "a".repeat(64),
                422,
                body,
                UUID.randomUUID(),
                createdAt);
    }
}
