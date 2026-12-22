package com.virtualcard.transaction.application;

import com.virtualcard.common.domain.Money;
import java.util.UUID;

/** A card's stored balance next to the balance its ledger implies. */
public record Reconciliation(UUID cardId, Money cardBalance, Money ledgerBalance) {

    public boolean isBalanced() {
        return cardBalance.equals(ledgerBalance);
    }
}
