package com.virtualcard.card.application.port.out;

import com.virtualcard.card.domain.Card;

/**
 * The ledger, as card creation needs it. A card's balance must always equal the sum of its ledger, so a new card's
 * balance is recorded in the transaction that creates the card. The transaction feature implements it, so this
 * feature does not depend on the ledger.
 */
public interface CardLedger {

    /**
     * Records the new card's balance as its initial load, or nothing if the balance is zero. Call it in the
     * transaction that inserts the card.
     */
    void recordInitialLoad(Card card);
}
