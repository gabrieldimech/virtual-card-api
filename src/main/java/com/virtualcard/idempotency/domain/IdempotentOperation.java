package com.virtualcard.idempotency.domain;

/** Operations that require an idempotency key. A key is unique per operation. */
public enum IdempotentOperation {
    CREATE_CARD,
    SPEND,
    TOP_UP
}
