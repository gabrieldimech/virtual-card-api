package com.virtualcard.idempotency.domain;

import static com.virtualcard.common.domain.MoneyFixtures.eur;
import static com.virtualcard.common.domain.MoneyFixtures.usd;
import static com.virtualcard.idempotency.domain.IdempotentOperation.SPEND;
import static com.virtualcard.idempotency.domain.IdempotentOperation.TOP_UP;
import static org.assertj.core.api.Assertions.assertThat;

import com.virtualcard.common.domain.CurrencyCode;
import com.virtualcard.common.domain.Money;
import org.junit.jupiter.api.Test;

class RequestHashTest {

    @Test
    void isStableSha256Hex() {
        assertThat(RequestHash.of(SPEND, "card", "10.00"))
                .matches("[0-9a-f]{64}")
                .isEqualTo(RequestHash.of(SPEND, "card", "10.00"));
    }

    @Test
    void changesWithOperationValuesAndBoundaries() {
        assertThat(RequestHash.of(SPEND, "ab", "c"))
                .isNotEqualTo(RequestHash.of(TOP_UP, "ab", "c"))
                .isNotEqualTo(RequestHash.of(SPEND, "ab", "d"))
                .isNotEqualTo(RequestHash.of(SPEND, "a", "bc"));
    }

    @Test
    void euroAmountHashesAsBeforeCurrenciesExistedAndOtherCurrenciesDiffer() {
        assertThat(RequestHash.of(SPEND, eur("10"), "card")).isEqualTo(RequestHash.of(SPEND, "card", "10.00"));
        assertThat(RequestHash.of(SPEND, usd("10"), "card"))
                .isEqualTo(RequestHash.of(SPEND, "card", "10.00", "USD"))
                .isNotEqualTo(RequestHash.of(SPEND, eur("10"), "card"))
                .isNotEqualTo(RequestHash.of(SPEND, Money.of("10", CurrencyCode.GBP), "card"));
    }
}
