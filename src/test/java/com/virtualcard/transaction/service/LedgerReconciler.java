package com.virtualcard.transaction.service;

import com.virtualcard.card.domain.Card;
import com.virtualcard.card.domain.CardNotFoundException;
import com.virtualcard.card.persistence.CardRepository;
import com.virtualcard.transaction.persistence.TransactionRepository;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Checks that a card's balance equals the signed sum of its SUCCESSFUL ledger rows. The tests run it after every
 * concurrency scenario; running it nightly over all cards, with an alert, is future work.
 */
@Component
public class LedgerReconciler {

    private final CardRepository cards;
    private final TransactionRepository transactions;

    public LedgerReconciler(CardRepository cards, TransactionRepository transactions) {
        this.cards = cards;
        this.transactions = transactions;
    }

    /**
     * Compares both balances in one snapshot, so a payment committed between the two reads is not reported as a
     * mismatch.
     *
     * @throws CardNotFoundException if the card does not exist
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Reconciliation reconcile(UUID cardId) {
        Card card = cards.findById(cardId).orElseThrow(() -> new CardNotFoundException(cardId));
        return new Reconciliation(cardId, card.balance(), transactions.sumSuccessfulByCard(cardId));
    }
}
