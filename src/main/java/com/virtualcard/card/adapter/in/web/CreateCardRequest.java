package com.virtualcard.card.adapter.in.web;

import com.virtualcard.card.domain.CardType;
import com.virtualcard.common.adapter.in.web.LimitedAmount;
import com.virtualcard.common.adapter.in.web.WithinLimit;
import com.virtualcard.common.domain.CurrencyCode;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

record CreateCardRequest(
        @NotBlank @Size(max = 255) String cardholderName,
        @NotNull @PositiveOrZero @Digits(integer = 17, fraction = 2) @WithinLimit(LimitedAmount.INITIAL_BALANCE)
                BigDecimal initialBalance,
        CurrencyCode currency,
        CardType type) {

    /** Without a currency a card holds euros, and without a type it is STANDARD. */
    CreateCardRequest {
        if (currency == null) {
            currency = CurrencyCode.EUR;
        }
        if (type == null) {
            type = CardType.STANDARD;
        }
    }

    /** Checked here too, so the client gets a 400 naming the field rather than an error from the service. */
    @AssertTrue(message = "must be greater than 0 for this card type")
    boolean isInitialBalanceEnoughForType() {
        return initialBalance == null || !type.requiresInitialBalance() || initialBalance.signum() > 0;
    }
}
