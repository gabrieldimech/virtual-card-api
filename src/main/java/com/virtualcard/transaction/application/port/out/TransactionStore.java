package com.virtualcard.transaction.application.port.out;

import com.virtualcard.common.domain.CurrencyCode;
import com.virtualcard.common.domain.Money;
import com.virtualcard.transaction.domain.Transaction;
import java.util.List;
import java.util.UUID;

/** The ledger. It is append-only, so there are deliberately no update or delete methods. */
public interface TransactionStore {

    void insert(Transaction transaction);

    /** @return one page of the card's transactions, newest first */
    List<Transaction> findByCardId(UUID cardId, int page, int size);

    /**
     * @param currency the card's currency, which every SUCCESSFUL row has
     * @return the signed sum of the card's SUCCESSFUL transactions, or zero if there are none
     */
    Money sumSuccessfulByCard(UUID cardId, CurrencyCode currency);
}
