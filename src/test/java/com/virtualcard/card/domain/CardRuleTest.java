package com.virtualcard.card.domain;

import static com.virtualcard.card.domain.CardStatus.ACTIVE;
import static com.virtualcard.card.domain.CardStatus.CLOSED;
import static org.assertj.core.api.Assertions.assertThat;

import com.virtualcard.common.domain.CurrencyCode;
import com.virtualcard.common.domain.Money;
import org.junit.jupiter.api.Test;

class CardRuleTest {

    private static final Money AMOUNT = Money.of("10.00", CurrencyCode.EUR);

    @Test
    void noTopUpsDeclinesTopUpsOnlyAndNeedsAnInitialBalance() {
        CardRule rule = new CardRule.NoTopUps();

        assertThat(rule.declinesTopUp(AMOUNT)).contains(DeclineReason.TOP_UP_NOT_ALLOWED);
        assertThat(rule.declinesSpend(AMOUNT)).isEmpty();
        assertThat(rule.statusAfterSpend(ACTIVE)).isEqualTo(ACTIVE);
        assertThat(rule.requiresInitialBalance()).isTrue();
    }

    @Test
    void closesAfterSpendClosesTheCardAndDeclinesNothing() {
        CardRule rule = new CardRule.ClosesAfterSpend();

        assertThat(rule.statusAfterSpend(ACTIVE)).isEqualTo(CLOSED);
        assertThat(rule.declinesTopUp(AMOUNT)).isEmpty();
        assertThat(rule.declinesSpend(AMOUNT)).isEmpty();
        assertThat(rule.requiresInitialBalance()).isFalse();
    }
}
