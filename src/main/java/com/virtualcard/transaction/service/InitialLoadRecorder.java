package com.virtualcard.transaction.service;

import com.virtualcard.card.domain.CardCreatedEvent;
import com.virtualcard.transaction.domain.Transaction;
import com.virtualcard.transaction.domain.TransactionStatus;
import com.virtualcard.transaction.domain.TransactionType;
import com.virtualcard.transaction.persistence.TransactionRepository;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Records a new card's initial balance in the ledger, so the card feature does not need to know about the ledger.
 *
 * <p>Runs inside the {@code publishEvent} call of the transaction that creates the card, so the card and its ledger
 * row commit together or not at all. Do not make it asynchronous or move it after the commit. MANDATORY rejects an
 * event that is published outside a transaction.
 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class InitialLoadRecorder {

    private final TransactionRepository transactions;

    public InitialLoadRecorder(TransactionRepository transactions) {
        this.transactions = transactions;
    }

    @EventListener
    public void on(CardCreatedEvent event) {
        // Ledger amounts must be positive. Without a row, the ledger still sums to the zero balance.
        if (event.initialBalance().signum() > 0) {
            transactions.insert(new Transaction(
                    UUID.randomUUID(),
                    event.cardId(),
                    TransactionType.INITIAL_LOAD,
                    event.initialBalance(),
                    TransactionStatus.SUCCESSFUL,
                    null,
                    event.createdAt()));
        }
    }
}
