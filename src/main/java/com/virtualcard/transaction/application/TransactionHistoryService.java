package com.virtualcard.transaction.application;

import com.virtualcard.card.application.port.out.CardStore;
import com.virtualcard.card.domain.CardNotFoundException;
import com.virtualcard.transaction.application.port.out.TransactionStore;
import com.virtualcard.transaction.domain.Transaction;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class TransactionHistoryService {

    private final CardStore cards;
    private final TransactionStore transactions;

    public TransactionHistoryService(CardStore cards, TransactionStore transactions) {
        this.cards = cards;
        this.transactions = transactions;
    }

    /**
     * Returns one page of the card's transactions, newest first.
     *
     * @param page zero-based page number
     * @throws CardNotFoundException if the card does not exist
     */
    public List<Transaction> list(UUID cardId, int page, int size) {
        if (cards.findById(cardId).isEmpty()) {
            throw new CardNotFoundException(cardId);
        }
        return transactions.findByCardId(cardId, page, size);
    }
}
