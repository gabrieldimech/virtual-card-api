package com.virtualcard.common.domain;

import java.math.BigDecimal;

/** Shorthand for amounts in tests. */
public final class MoneyFixtures {

    private MoneyFixtures() {}

    public static Money money(String amount, CurrencyCode currency) {
        return new Money(new BigDecimal(amount), currency);
    }

    public static Money eur(String amount) {
        return money(amount, CurrencyCode.EUR);
    }

    public static Money usd(String amount) {
        return money(amount, CurrencyCode.USD);
    }
}
