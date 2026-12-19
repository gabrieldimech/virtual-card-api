package com.virtualcard.idempotency.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * The stored outcome of a request, returned again when the same key is replayed.
 *
 * @param requestHash identifies the original request, so reusing the key for a different one is detected
 * @param resourceId the card or transaction the request created
 */
public record IdempotencyRecord(
        String key,
        IdempotentOperation operation,
        String requestHash,
        int responseStatus,
        String responseBody,
        UUID resourceId,
        Instant createdAt) {

    public IdempotencyRecord {
        Objects.requireNonNull(key, "key must not be null");
        Objects.requireNonNull(operation, "operation must not be null");
        Objects.requireNonNull(requestHash, "requestHash must not be null");
        Objects.requireNonNull(responseBody, "responseBody must not be null");
        Objects.requireNonNull(resourceId, "resourceId must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
    }
}
