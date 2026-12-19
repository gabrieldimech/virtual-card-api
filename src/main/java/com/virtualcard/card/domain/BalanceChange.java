package com.virtualcard.card.domain;

import com.virtualcard.transaction.domain.DeclineReason;
import java.math.BigDecimal;

/** Outcome of a debit or credit. A decline is a normal result, not an exception. */
public sealed interface BalanceChange {

    record Approved(BigDecimal newBalance) implements BalanceChange {}

    record Declined(DeclineReason reason) implements BalanceChange {}
}
