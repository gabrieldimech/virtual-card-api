package com.virtualcard.idempotency.domain;

/** The idempotency key was already used for a different request. */
public class IdempotencyConflictException extends RuntimeException {

    public IdempotencyConflictException(String key) {
        super("Idempotency key '" + key + "' was already used for a different request");
    }
}
