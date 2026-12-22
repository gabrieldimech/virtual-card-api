package com.virtualcard.transaction.adapter.in.web;

import com.virtualcard.transaction.application.PaymentResult;
import java.math.BigDecimal;

/** A successful payment and the card's balance right after it. */
record PaymentResponse(TransactionResponse transaction, BigDecimal newBalance) {

    static PaymentResponse from(PaymentResult.Approved approved) {
        return new PaymentResponse(TransactionResponse.from(approved.transaction()), approved.newBalance().amount());
    }
}
