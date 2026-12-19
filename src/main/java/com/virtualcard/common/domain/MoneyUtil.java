package com.virtualcard.common.domain;

import java.math.BigDecimal;
import java.util.Objects;

/** Rules shared by every monetary value: two decimal places, never rounded. */
public final class MoneyUtil {

    private static final int SCALE = 2;

    private MoneyUtil() {}

    /**
     * Returns the value with exactly two decimal places.
     *
     * @throws IllegalArgumentException if that would lose precision
     */
    public static BigDecimal normalise(BigDecimal value) {
        Objects.requireNonNull(value, "amount must not be null");
        if (value.stripTrailingZeros().scale() > SCALE) {
            throw new IllegalArgumentException("amount must have at most " + SCALE + " decimal places");
        }
        return value.setScale(SCALE);
    }

    /**
     * Returns the normalised amount.
     *
     * @throws IllegalArgumentException if the amount is zero, negative or has more than two decimal places
     */
    public static BigDecimal requirePositive(BigDecimal amount) {
        BigDecimal normalised = normalise(amount);
        if (normalised.signum() <= 0) {
            throw new IllegalArgumentException("amount must be greater than zero");
        }
        return normalised;
    }
}
