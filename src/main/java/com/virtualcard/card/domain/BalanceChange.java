package com.virtualcard.card.domain;

import com.virtualcard.common.domain.Money;

/** Outcome of a debit or credit. A decline is a normal result, not an exception. */
public sealed interface BalanceChange {

    record Approved(Money newBalance) implements BalanceChange {}

    record Declined(DeclineReason reason) implements BalanceChange {}
}
