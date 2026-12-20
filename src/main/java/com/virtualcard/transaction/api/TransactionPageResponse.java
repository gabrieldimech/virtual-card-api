package com.virtualcard.transaction.api;

import com.virtualcard.transaction.domain.Transaction;
import java.util.List;

record TransactionPageResponse(List<TransactionResponse> items, int page, int size) {

    static TransactionPageResponse from(List<Transaction> transactions, int page, int size) {
        return new TransactionPageResponse(
                transactions.stream().map(TransactionResponse::from).toList(), page, size);
    }
}
