package com.virtualcard.transaction.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.virtualcard.transaction.domain.DeclineReason;
import com.virtualcard.transaction.domain.Transaction;
import com.virtualcard.transaction.domain.TransactionStatus;
import com.virtualcard.transaction.domain.TransactionType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** {@code declineReason} is present only on declined transactions. */
@JsonInclude(JsonInclude.Include.NON_NULL)
record TransactionResponse(
        UUID id,
        UUID cardId,
        TransactionType type,
        BigDecimal amount,
        TransactionStatus status,
        DeclineReason declineReason,
        Instant createdAt) {

    static TransactionResponse from(Transaction transaction) {
        return new TransactionResponse(
                transaction.id(),
                transaction.cardId(),
                transaction.type(),
                transaction.amount(),
                transaction.status(),
                transaction.declineReason(),
                transaction.createdAt());
    }
}
