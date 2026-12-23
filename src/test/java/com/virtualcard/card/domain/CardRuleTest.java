package com.virtualcard.card.domain;

import static com.virtualcard.common.domain.MoneyFixtures.money;
import static com.virtualcard.card.domain.CardStatus.ACTIVE;
import static com.virtualcard.card.domain.CardStatus.CLOSED;
import static org.assertj.core.api.Assertions.assertThat;

import com.virtualcard.common.domain.CurrencyCode;
import com.virtualcard.common.domain.Money;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CardRuleTest {

    private static final Money AMOUNT = money("10.00", CurrencyCode.EUR);
    private static final Instant NOW = Instant.parse("2026-01-01T10:00:00Z");
    private static final Card CARD = new Card(
            UUID.randomUUID(), "Test Cardholder", CardType.STANDARD, AMOUNT, ACTIVE, NOW, NOW, NOW.plusSeconds(60));

    @Test
    void noTopUpsDeclinesTopUpsOnlyAndNeedsAnInitialBalance() {
        CardRule rule = new CardRule.NoTopUps();

        assertThat(rule.declinesTopUp(CARD, AMOUNT)).contains(DeclineReason.TOP_UP_NOT_ALLOWED);
        assertThat(rule.declinesSpend(CARD, AMOUNT)).isEmpty();
        assertThat(rule.statusAfterSpend(ACTIVE)).isEqualTo(ACTIVE);
        assertThat(rule.requiresInitialBalance()).isTrue();
    }

    @Test
    void closesAfterSpendClosesTheCardAndDeclinesNothing() {
        CardRule rule = new CardRule.ClosesAfterSpend();

        assertThat(rule.statusAfterSpend(ACTIVE)).isEqualTo(CLOSED);
        assertThat(rule.declinesTopUp(CARD, AMOUNT)).isEmpty();
        assertThat(rule.declinesSpend(CARD, AMOUNT)).isEmpty();
        assertThat(rule.requiresInitialBalance()).isFalse();
    }
}
