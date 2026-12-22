package com.virtualcard.common.adapter.in.web;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** The largest amount accepted in one request, per operation. */
@Validated
@ConfigurationProperties("virtual-card.limits")
public record AmountLimits(
        @NotNull @Positive BigDecimal maxInitialBalance,
        @NotNull @Positive BigDecimal maxSpend,
        @NotNull @Positive BigDecimal maxTopUp) {

    BigDecimal maximumFor(LimitedAmount amount) {
        return switch (amount) {
            case INITIAL_BALANCE -> maxInitialBalance;
            case SPEND -> maxSpend;
            case TOP_UP -> maxTopUp;
        };
    }
}
