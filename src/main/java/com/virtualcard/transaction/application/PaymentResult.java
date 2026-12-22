package com.virtualcard.transaction.application;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.virtualcard.card.domain.DeclineReason;
import com.virtualcard.common.domain.Money;
import com.virtualcard.transaction.domain.Transaction;
import java.util.UUID;

/**
 * Outcome of a spend or top-up. A decline is a result, not an exception: throwing would roll back the DECLINED
 * ledger row and the idempotency record.
 *
 * <p>Stored as JSON for replays, so the type names below must not change.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "outcome")
@JsonSubTypes({
    @JsonSubTypes.Type(value = PaymentResult.Approved.class, name = "APPROVED"),
    @JsonSubTypes.Type(value = PaymentResult.Declined.class, name = "DECLINED")
})
public sealed interface PaymentResult {

    /** @param newBalance the card's balance right after this payment */
    record Approved(Transaction transaction, Money newBalance) implements PaymentResult {}

    /** @param transactionId the DECLINED ledger row */
    record Declined(DeclineReason reason, UUID transactionId) implements PaymentResult {}
}
