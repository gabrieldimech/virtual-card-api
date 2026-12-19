package com.virtualcard.transaction.service;

import java.math.BigDecimal;
import java.util.UUID;

/** A card's stored balance next to the balance its ledger implies. */
public record Reconciliation(UUID cardId, BigDecimal cardBalance, BigDecimal ledgerBalance) {

    public boolean isBalanced() {
        return cardBalance.compareTo(ledgerBalance) == 0;
    }
}
