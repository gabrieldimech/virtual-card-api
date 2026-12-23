package com.virtualcard.idempotency.domain;

import static com.virtualcard.common.domain.MoneyFixtures.money;
import static com.virtualcard.common.domain.MoneyFixtures.eur;
import static com.virtualcard.common.domain.MoneyFixtures.usd;
import static com.virtualcard.idempotency.domain.IdempotentOperation.SPEND;
import static com.virtualcard.idempotency.domain.IdempotentOperation.TOP_UP;
import static org.assertj.core.api.Assertions.assertThat;

import com.virtualcard.common.domain.Money;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RequestHashTest {

    private static final UUID CARD = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Test
    void isStableSha256Hex() {
        assertThat(RequestHash.of(SPEND, CARD, eur("10")))
                .matches("[0-9a-f]{64}")
                .isEqualTo(RequestHash.of(SPEND, CARD, eur("10.00")));
    }

    @Test
    void changesWithOperationValuesAndBoundaries() {
        assertThat(RequestHash.of(SPEND, "ab", "c"))
                .isNotEqualTo(RequestHash.of(TOP_UP, "ab", "c"))
                .isNotEqualTo(RequestHash.of(SPEND, "ab", "d"))
                .isNotEqualTo(RequestHash.of(SPEND, "a", "bc"));
    }

    @Test
    void amountIsHashedWithItsCurrency() {
        assertThat(RequestHash.of(SPEND, CARD, eur("10")))
                .isNotEqualTo(RequestHash.of(SPEND, CARD, usd("10")))
                .isNotEqualTo(RequestHash.of(SPEND, CARD, eur("10.01")));
    }

    /** The hash is built from toString(), so a change to how Money is written would change every stored hash. */
    @Test
    void moneyIsWrittenWithTwoDecimalsAndItsCurrency() {
        assertThat(eur("10")).hasToString("10.00 EUR");
        assertThat(money("0.5", usd("1").currency())).hasToString("0.50 USD");
    }
}
