package com.virtualcard.card.api;

import com.virtualcard.common.api.LimitedAmount;
import com.virtualcard.common.api.WithinLimit;
import com.virtualcard.common.domain.CurrencyCode;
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
        CurrencyCode currency) {

    /** A card created without a currency holds euros, as every card did before currencies were added. */
    CreateCardRequest {
        if (currency == null) {
            currency = CurrencyCode.EUR;
        }
    }
}
