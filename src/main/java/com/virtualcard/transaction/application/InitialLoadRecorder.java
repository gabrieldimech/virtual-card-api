package com.virtualcard.transaction.application;

import com.virtualcard.card.application.port.out.CardLedger;
import com.virtualcard.card.domain.Card;
import com.virtualcard.transaction.application.port.out.TransactionStore;
import com.virtualcard.transaction.domain.Transaction;
import com.virtualcard.transaction.domain.TransactionStatus;
import com.virtualcard.transaction.domain.TransactionType;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Writes a new card's balance to the ledger. MANDATORY refuses a call outside the card's transaction. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class InitialLoadRecorder implements CardLedger {

    private final TransactionStore transactions;

    public InitialLoadRecorder(TransactionStore transactions) {
        this.transactions = transactions;
    }

    @Override
    public void recordInitialLoad(Card card) {
        // Ledger amounts must be positive. Without a row, the ledger still sums to the zero balance.
        if (card.balance().isPositive()) {
            transactions.insert(new Transaction(
                    UUID.randomUUID(),
                    card.id(),
                    TransactionType.INITIAL_LOAD,
                    card.balance(),
                    TransactionStatus.SUCCESSFUL,
                    null,
                    card.createdAt()));
        }
    }
}
