package com.virtualcard.common.domain;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * An amount in a currency, always with two decimal places, so 10 and 10.00 are equal. Arithmetic and comparisons
 * refuse to mix currencies: there are no exchange rates, so mixing them would always be a bug.
 */
public record Money(BigDecimal amount, CurrencyCode currency) {

    public Money {
        Objects.requireNonNull(currency, "currency must not be null");
        amount = MoneyUtil.normalise(amount);
    }

    public static Money of(String amount, CurrencyCode currency) {
        return new Money(new BigDecimal(amount), currency);
    }

    public static Money zero(CurrencyCode currency) {
        return new Money(BigDecimal.ZERO, currency);
    }

    /**
     * Returns this amount.
     *
     * @throws IllegalArgumentException if it is zero or negative
     */
    public Money requirePositive() {
        MoneyUtil.requirePositive(amount);
        return this;
    }

    public boolean isPositive() {
        return amount.signum() > 0;
    }

    public boolean isNegative() {
        return amount.signum() < 0;
    }

    public boolean isIn(CurrencyCode other) {
        return currency == other;
    }

    /** @throws IllegalArgumentException if the currencies differ */
    public Money plus(Money other) {
        requireSameCurrency(other);
        return new Money(amount.add(other.amount), currency);
    }

    /** @throws IllegalArgumentException if the currencies differ */
    public Money minus(Money other) {
        requireSameCurrency(other);
        return new Money(amount.subtract(other.amount), currency);
    }

    /** @throws IllegalArgumentException if the currencies differ */
    public boolean isLessThan(Money other) {
        requireSameCurrency(other);
        return amount.compareTo(other.amount) < 0;
    }

    private void requireSameCurrency(Money other) {
        if (other.currency != currency) {
            throw new IllegalArgumentException("cannot combine " + currency + " with " + other.currency);
        }
    }

    /** For logs, such as {@code 10.50 EUR}. */
    @Override
    public String toString() {
        return amount.toPlainString() + " " + currency;
    }
}
