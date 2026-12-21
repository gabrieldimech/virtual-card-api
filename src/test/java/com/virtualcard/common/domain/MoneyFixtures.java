package com.virtualcard.common.domain;

/** Shorthand for amounts in tests. */
public final class MoneyFixtures {

    private MoneyFixtures() {}

    public static Money eur(String amount) {
        return Money.of(amount, CurrencyCode.EUR);
    }

    public static Money usd(String amount) {
        return Money.of(amount, CurrencyCode.USD);
    }
}
