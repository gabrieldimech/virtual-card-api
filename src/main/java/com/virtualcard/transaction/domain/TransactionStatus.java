package com.virtualcard.transaction.domain;

public enum TransactionStatus {
    SUCCESSFUL,
    DECLINED,
    /** Reserved for a future authorise/capture flow; not used yet. */
    PENDING
}
