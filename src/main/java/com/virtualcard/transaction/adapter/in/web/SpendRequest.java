package com.virtualcard.transaction.adapter.in.web;

import com.virtualcard.common.adapter.in.web.LimitedAmount;
import com.virtualcard.common.adapter.in.web.WithinLimit;
import com.virtualcard.common.domain.CurrencyCode;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;

record SpendRequest(
        @NotNull @Positive @Digits(integer = 17, fraction = 2) @WithinLimit(LimitedAmount.SPEND) BigDecimal amount,
        @NotNull CurrencyCode currency) {}
