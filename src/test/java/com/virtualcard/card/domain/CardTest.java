package com.virtualcard.card.domain;

import static com.virtualcard.common.domain.MoneyFixtures.eur;
import static com.virtualcard.common.domain.MoneyFixtures.money;
import static com.virtualcard.card.domain.CardStatus.ACTIVE;
import static com.virtualcard.card.domain.CardStatus.BLOCKED;
import static com.virtualcard.card.domain.CardStatus.CLOSED;
import static com.virtualcard.card.domain.DeclineReason.CARD_EXPIRED;
import static com.virtualcard.card.domain.DeclineReason.CARD_NOT_ACTIVE;
import static com.virtualcard.card.domain.DeclineReason.CURRENCY_MISMATCH;
import static com.virtualcard.card.domain.DeclineReason.INSUFFICIENT_FUNDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import com.virtualcard.card.domain.BalanceChange.Approved;
import com.virtualcard.card.domain.BalanceChange.Declined;
import com.virtualcard.common.domain.CurrencyCode;
import com.virtualcard.common.domain.Money;
import java.time.Instant;
import java.time.Period;
import java.util.UUID;
import java.util.function.Function;
import org.assertj.core.api.ThrowingConsumer;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class CardTest {

    private static final UUID ID = UUID.randomUUID();
    private static final Instant CREATED = Instant.parse("2026-01-01T10:00:00Z");
    private static final Instant LATER = Instant.parse("2026-01-02T10:00:00Z");
    private static final Instant EXPIRES = Instant.parse("2029-01-01T10:00:00Z");

    @Nested
    class Creation {

        @Test
        void issuesAnActiveCardThatExpiresAfterItsValidity() {
            Card issued = Card.issue("Test Cardholder", CardType.STANDARD, eur("10"), Period.ofYears(3), CREATED);

            assertThat(issued)
                    .isEqualTo(new Card(
                            issued.id(), "Test Cardholder", CardType.STANDARD, eur("10"), ACTIVE, CREATED, CREATED, EXPIRES));
        }

        @Test
        void toStringLeavesOutTheCardholderName() {
            assertThat(card("10", ACTIVE).toString()).contains(ID.toString()).doesNotContain("Test Cardholder");
        }

        @Test
        void allowsZeroBalanceAndNormalisesScale() {
            assertThat(card("0", ACTIVE).balance()).isEqualTo(eur("0.00"));
        }

        @Test
        void rejectsNegativeBalance() {
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> card("-0.01", ACTIVE))
                    .withMessageContaining("balance must not be negative");
        }

        @ParameterizedTest
        @ValueSource(strings = {"", "   "})
        void rejectsBlankCardholderName(String name) {
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> new Card(ID, name, CardType.STANDARD, eur("10"), ACTIVE, CREATED, CREATED, EXPIRES))
                    .withMessageContaining("cardholderName");
        }
    }

    @Nested
    class Debit {

        @ParameterizedTest
        @CsvSource({"30.00, 70.00", "0.01, 99.99", "99.99, 0.01", "30, 70.00"})
        void approvesWhenFundsAreSufficient(String amount, String newBalance) {
            assertThat(card("100.00", ACTIVE).debit(eur(amount), LATER)).satisfies(approved(newBalance));
        }

        @ParameterizedTest
        @ValueSource(strings = {"100.00", "100", "100.0"})
        void approvesExactBalanceLeavingZero(String amount) {
            assertThat(card("100.00", ACTIVE).debit(eur(amount), LATER)).satisfies(approved("0.00"));
        }

        @ParameterizedTest
        @CsvSource({"100.00, 100.01", "0.00, 0.01"})
        void declinesWhenAmountExceedsBalance(String balance, String amount) {
            assertThat(card(balance, ACTIVE).debit(eur(amount), LATER))
                    .isEqualTo(new Declined(INSUFFICIENT_FUNDS));
        }

        @ParameterizedTest
        @EnumSource(value = CardStatus.class, names = "ACTIVE", mode = EnumSource.Mode.EXCLUDE)
        void declinesInactiveCard(CardStatus status) {
            assertThat(card("100.00", status).debit(eur("1"), LATER)).isEqualTo(new Declined(CARD_NOT_ACTIVE));
        }

        @Test
        void reportsInactiveCardBeforeInsufficientFunds() {
            assertThat(card("0.00", BLOCKED).debit(eur("1"), LATER)).isEqualTo(new Declined(CARD_NOT_ACTIVE));
        }

        @Test
        void declinesPaymentInAnotherCurrency() {
            assertThat(card("100.00", ACTIVE).debit(money("1.00", CurrencyCode.USD), LATER))
                    .isEqualTo(new Declined(CURRENCY_MISMATCH));
        }

        @Test
        void reportsCurrencyMismatchBeforeInsufficientFunds() {
            assertThat(card("0.00", ACTIVE).debit(money("1.00", CurrencyCode.GBP), LATER))
                    .isEqualTo(new Declined(CURRENCY_MISMATCH));
        }

        @Test
        void reportsInactiveCardBeforeCurrencyMismatch() {
            assertThat(card("100.00", BLOCKED).debit(money("1.00", CurrencyCode.USD), LATER))
                    .isEqualTo(new Declined(CARD_NOT_ACTIVE));
        }

        @Test
        void approvesInTheCardsOwnCurrency() {
            Card usd = new Card(
                    ID, "Test Cardholder", CardType.STANDARD, money("100.00", CurrencyCode.USD), ACTIVE, CREATED, CREATED, EXPIRES);

            assertThat(usd.currency()).isEqualTo(CurrencyCode.USD);
            assertThat(usd.debit(money("30.00", CurrencyCode.USD), LATER))
                    .isEqualTo(new Approved(new Card(
                            ID, "Test Cardholder", CardType.STANDARD, money("70.00", CurrencyCode.USD), ACTIVE, CREATED, LATER, EXPIRES)));
        }

        @ParameterizedTest
        @EnumSource(CardStatus.class)
        void rejectsInvalidAmountsWhateverTheStatus(CardStatus status) {
            assertRejectsInvalidAmounts(amount -> card("100.00", status).debit(amount, LATER));
        }
    }

    @Nested
    class Credit {

        @ParameterizedTest
        @CsvSource({"100.00, 50.00, 150.00", "0.00, 0.01, 0.01", "99.99, 0.01, 100.00"})
        void approvesOnActiveCard(String balance, String amount, String newBalance) {
            assertThat(card(balance, ACTIVE).credit(eur(amount), LATER)).satisfies(approved(newBalance));
        }

        @ParameterizedTest
        @EnumSource(value = CardStatus.class, names = "ACTIVE", mode = EnumSource.Mode.EXCLUDE)
        void declinesInactiveCard(CardStatus status) {
            assertThat(card("100.00", status).credit(eur("1"), LATER)).isEqualTo(new Declined(CARD_NOT_ACTIVE));
        }

        @Test
        void declinesTopUpInAnotherCurrency() {
            assertThat(card("100.00", ACTIVE).credit(money("1.00", CurrencyCode.USD), LATER))
                    .isEqualTo(new Declined(CURRENCY_MISMATCH));
        }

        @ParameterizedTest
        @EnumSource(CardStatus.class)
        void rejectsInvalidAmountsWhateverTheStatus(CardStatus status) {
            assertRejectsInvalidAmounts(amount -> card("100.00", status).credit(amount, LATER));
        }
    }

    @Nested
    class Expiry {

        @Test
        void cardExpiresAtTheExactMoment() {
            Card card = card("100.00", ACTIVE);

            assertThat(card.isExpired(EXPIRES.minusNanos(1))).isFalse();
            assertThat(card.isExpired(EXPIRES)).isTrue();
            assertThat(card.debit(eur("1"), EXPIRES.minusNanos(1))).satisfies(approved("99.00"));
        }

        @ParameterizedTest
        @EnumSource(CardStatus.class)
        void expiryIsTheReasonWhateverTheStatusOrBalance(CardStatus status) {
            assertThat(card("0.00", status).debit(eur("1"), EXPIRES)).isEqualTo(new Declined(CARD_EXPIRED));
            assertThat(card("0.00", status).credit(eur("1"), EXPIRES)).isEqualTo(new Declined(CARD_EXPIRED));
        }
    }

    @Nested
    class StatusChange {

        @ParameterizedTest
        @CsvSource({"ACTIVE, BLOCKED", "BLOCKED, ACTIVE", "ACTIVE, CLOSED", "BLOCKED, CLOSED"})
        void allowsTransition(CardStatus from, CardStatus to) {
            assertThat(from.canTransitionTo(to)).isTrue();
            assertThat(card("100.00", from).changeStatus(to, LATER))
                    .isEqualTo(new Card(ID, "Test Cardholder", CardType.STANDARD, eur("100.00"), to, CREATED, LATER, EXPIRES));
        }

        @ParameterizedTest
        @EnumSource(value = CardStatus.class, names = "CLOSED", mode = EnumSource.Mode.EXCLUDE)
        void forbidsLeavingClosed(CardStatus to) {
            assertThat(CLOSED.canTransitionTo(to)).isFalse();
            assertThatExceptionOfType(InvalidStatusTransitionException.class)
                    .isThrownBy(() -> card("100.00", CLOSED).changeStatus(to, LATER))
                    .withMessage("Card status cannot change from CLOSED to " + to);
        }

        @Test
        void cannotBeUnblockedFromTheMomentItExpires() {
            Card blocked = card("100.00", BLOCKED);

            assertThat(blocked.changeStatus(ACTIVE, EXPIRES.minusNanos(1)).status()).isEqualTo(ACTIVE);
            assertThatExceptionOfType(CardExpiredException.class)
                    .isThrownBy(() -> blocked.changeStatus(ACTIVE, EXPIRES));
        }

        @Test
        void canStillBeBlockedOrClosedOnceExpired() {
            assertThat(card("100.00", ACTIVE).changeStatus(BLOCKED, EXPIRES).status()).isEqualTo(BLOCKED);
            assertThat(card("100.00", BLOCKED).changeStatus(CLOSED, EXPIRES).status()).isEqualTo(CLOSED);
        }

        @ParameterizedTest
        @EnumSource(CardStatus.class)
        void sameStatusIsANoOp(CardStatus status) {
            Card card = card("100.00", status);

            assertThat(status.canTransitionTo(status)).isFalse();
            assertThat(card.changeStatus(status, LATER)).isSameAs(card);
        }
    }

    private static void assertRejectsInvalidAmounts(Function<Money, BalanceChange> operation) {
        for (String amount : new String[] {"0", "0.00", "-0.01", "-100.00", "1.001"}) {
            assertThatIllegalArgumentException()
                    .as("amount %s", amount)
                    .isThrownBy(() -> operation.apply(eur(amount)));
        }
        assertThatNullPointerException().isThrownBy(() -> operation.apply(null));
    }

    @Nested
    class Types {

        @Test
        void standardCardStaysActiveAfterASpendAndCanBeToppedUp() {
            Card card = card("100.00", ACTIVE);

            assertThat(card.type()).isEqualTo(CardType.STANDARD);
            assertThat(card.type().statusAfterSpend(card.status())).isEqualTo(ACTIVE);
            assertThat(card.credit(eur("1"), LATER)).satisfies(approved("101.00"));
        }

        @Test
        void singleUseCardSpendsOnceAndThenCloses() {
            Card card = singleUse("100.00", ACTIVE);

            assertThat(card.debit(eur("30"), LATER))
                    .isEqualTo(new Approved(new Card(
                            ID, "Test Cardholder", CardType.SINGLE_USE, eur("70.00"), CLOSED, CREATED, LATER, EXPIRES)));
        }

        @Test
        void singleUseCardCannotBeToppedUp() {
            assertThat(singleUse("100.00", ACTIVE).credit(eur("1"), LATER))
                    .isEqualTo(new Declined(DeclineReason.TOP_UP_NOT_ALLOWED));
        }

        @Test
        void inactiveSingleUseCardIsReportedAsNotActive() {
            assertThat(singleUse("70.00", CLOSED).debit(eur("1"), LATER)).isEqualTo(new Declined(CARD_NOT_ACTIVE));
            assertThat(singleUse("70.00", CLOSED).credit(eur("1"), LATER)).isEqualTo(new Declined(CARD_NOT_ACTIVE));
        }

        @Test
        void typeAndExpiryAreRequired() {
            assertThatNullPointerException()
                    .isThrownBy(() -> new Card(ID, "Test Cardholder", null, eur("1"), ACTIVE, CREATED, CREATED, EXPIRES));
            assertThatNullPointerException()
                    .isThrownBy(() -> new Card(
                            ID, "Test Cardholder", CardType.STANDARD, eur("1"), ACTIVE, CREATED, CREATED, null));
        }

        @Test
        void aTypeAnswersWithItsRules() {
            Card card = card("100.00", ACTIVE);

            assertThat(CardType.STANDARD.declinesTopUp(card, eur("1"))).isEmpty();
            assertThat(CardType.STANDARD.declinesSpend(card, eur("1"))).isEmpty();
            assertThat(CardType.STANDARD.statusAfterSpend(ACTIVE)).isEqualTo(ACTIVE);
            assertThat(CardType.STANDARD.requiresInitialBalance()).isFalse();
            assertThat(CardType.SINGLE_USE.declinesTopUp(card, eur("1"))).contains(DeclineReason.TOP_UP_NOT_ALLOWED);
            assertThat(CardType.SINGLE_USE.declinesSpend(card, eur("1"))).isEmpty();
            assertThat(CardType.SINGLE_USE.statusAfterSpend(ACTIVE)).isEqualTo(CLOSED);
            assertThat(CardType.SINGLE_USE.requiresInitialBalance()).isTrue();
        }
    }

    private static Card singleUse(String balance, CardStatus status) {
        return new Card(ID, "Test Cardholder", CardType.SINGLE_USE, eur(balance), status, CREATED, CREATED, EXPIRES);
    }

    /** An approval that leaves the card with this balance. */
    private static ThrowingConsumer<BalanceChange> approved(String newBalance) {
        return change -> assertThat(change).isInstanceOfSatisfying(Approved.class, approved -> assertThat(
                        approved.card().balance())
                .isEqualTo(eur(newBalance)));
    }

    private static Card card(String balance, CardStatus status) {
        return new Card(ID, "Test Cardholder", CardType.STANDARD, eur(balance), status, CREATED, CREATED, EXPIRES);
    }
}
