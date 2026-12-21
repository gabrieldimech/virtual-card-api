package com.virtualcard.transaction.api;

import com.virtualcard.common.api.LimitedAmount;
import com.virtualcard.common.api.WithinLimit;
import com.virtualcard.common.domain.CurrencyCode;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;

record TopUpRequest(
        @NotNull @Positive @Digits(integer = 17, fraction = 2) @WithinLimit(LimitedAmount.TOP_UP) BigDecimal amount,
        @NotNull CurrencyCode currency) {}
