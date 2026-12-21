package com.virtualcard.transaction.domain;

import com.virtualcard.card.domain.DeclineReason;
import com.virtualcard.common.domain.Money;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** An entry in the append-only ledger. {@code declineReason} is set only when the status is DECLINED. */
public record Transaction(
        UUID id,
        UUID cardId,
        TransactionType type,
        Money amount,
        TransactionStatus status,
        DeclineReason declineReason,
        Instant createdAt) {

    public Transaction {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(cardId, "cardId must not be null");
        Objects.requireNonNull(type, "type must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        Objects.requireNonNull(amount, "amount must not be null").requirePositive();
        if ((status == TransactionStatus.DECLINED) != (declineReason != null)) {
            throw new IllegalArgumentException("declineReason must be set if and only if the status is DECLINED");
        }
    }
}
