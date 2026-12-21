package com.virtualcard.idempotency.service;

import static com.virtualcard.common.domain.MoneyFixtures.eur;
import static com.virtualcard.common.domain.MoneyFixtures.usd;
import static org.assertj.core.api.Assertions.assertThat;

import com.virtualcard.common.domain.Money;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class StoredMoneyModuleTest {

    private final JsonMapper json =
            JsonMapper.builder().addModule(new StoredMoneyModule()).build();

    @Test
    void readsWhatItWrites() {
        Money money = usd("10.50");

        assertThat(json.writeValueAsString(money)).isEqualTo("{\"amount\":10.50,\"currency\":\"USD\"}");
        assertThat(json.readValue(json.writeValueAsString(money), Money.class)).isEqualTo(money);
    }

    @Test
    void readsABareNumberStoredBeforeCurrenciesAsEuros() {
        assertThat(json.readValue("100.50", Money.class)).isEqualTo(eur("100.50"));
        assertThat(json.readValue("100", Money.class)).isEqualTo(eur("100.00"));
    }

    @Test
    void keepsTheExactAmount() {
        assertThat(json.readValue("{\"currency\":\"EUR\",\"amount\":0.10}", Money.class).amount())
                .isEqualByComparingTo("0.10");
    }
}
