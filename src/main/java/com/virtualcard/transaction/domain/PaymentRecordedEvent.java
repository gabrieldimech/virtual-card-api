package com.virtualcard.transaction.domain;

/** Published when a spend or top-up is written to the ledger, whether it succeeded or was declined. */
public record PaymentRecordedEvent(Transaction transaction) {}
