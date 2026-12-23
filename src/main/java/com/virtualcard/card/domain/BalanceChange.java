package com.virtualcard.card.domain;

/** Outcome of a debit or credit. A decline is a normal result, not an exception. */
public sealed interface BalanceChange {

    /** @param card the card after the change, to be saved */
    record Approved(Card card) implements BalanceChange {}

    record Declined(DeclineReason reason) implements BalanceChange {}
}
