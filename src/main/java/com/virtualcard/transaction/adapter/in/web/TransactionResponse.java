package com.virtualcard.transaction.adapter.in.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.virtualcard.card.domain.DeclineReason;
import com.virtualcard.common.domain.CurrencyCode;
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
        CurrencyCode currency,
        TransactionStatus status,
        DeclineReason declineReason,
        Instant createdAt) {

    static TransactionResponse from(Transaction transaction) {
        return new TransactionResponse(
                transaction.id(),
                transaction.cardId(),
                transaction.type(),
                transaction.amount().amount(),
                transaction.amount().currency(),
                transaction.status(),
                transaction.declineReason(),
                transaction.createdAt());
    }
}
