package com.virtualcard.transaction.service;

import com.virtualcard.card.domain.CardNotFoundException;
import com.virtualcard.card.persistence.CardRepository;
import com.virtualcard.transaction.domain.Transaction;
import com.virtualcard.transaction.persistence.TransactionRepository;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class TransactionHistoryService {

    private final CardRepository cards;
    private final TransactionRepository transactions;

    public TransactionHistoryService(CardRepository cards, TransactionRepository transactions) {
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
