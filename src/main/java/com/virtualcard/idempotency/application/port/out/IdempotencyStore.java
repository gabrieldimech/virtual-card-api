package com.virtualcard.idempotency.application.port.out;

import com.virtualcard.idempotency.domain.IdempotencyRecord;
import com.virtualcard.idempotency.domain.IdempotentOperation;
import java.time.Instant;
import java.util.Optional;

/** Stored results of idempotent requests, one per key and operation. */
public interface IdempotencyStore {

    Optional<IdempotencyRecord> find(String key, IdempotentOperation operation);

    /**
     * Stores the record in the current transaction, so it commits together with the change it protects.
     *
     * @throws org.springframework.dao.DuplicateKeyException if the key is already stored for the operation; this is
     *     how a concurrent duplicate request is detected
     */
    void insert(IdempotencyRecord record);

    /**
     * Deletes the oldest records created before the cutoff, at most {@code limit} of them, skipping any that another
     * instance is deleting.
     *
     * @return how many were deleted
     */
    int deleteCreatedBefore(Instant cutoff, int limit);
}
