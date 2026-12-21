package com.virtualcard.idempotency.domain;

import com.virtualcard.common.domain.ConflictException;

/** The idempotency key was already used for a different request. */
public class IdempotencyConflictException extends ConflictException {

    public IdempotencyConflictException(String key) {
        super(
                "idempotency-key-conflict",
                "Idempotency key conflict",
                "Idempotency key '" + key + "' was already used for a different request");
    }
}
