package com.virtualcard.transaction.api;

import com.virtualcard.transaction.service.PaymentResult;
import java.math.BigDecimal;

/** A successful payment and the card's balance right after it. */
record PaymentResponse(TransactionResponse transaction, BigDecimal newBalance) {

    static PaymentResponse from(PaymentResult.Approved approved) {
        return new PaymentResponse(TransactionResponse.from(approved.transaction()), approved.newBalance().amount());
    }
}
