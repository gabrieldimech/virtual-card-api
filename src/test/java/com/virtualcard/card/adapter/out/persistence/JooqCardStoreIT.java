package com.virtualcard.card.adapter.out.persistence;

import static com.virtualcard.card.domain.CardStatus.ACTIVE;
import static com.virtualcard.common.domain.MoneyFixtures.eur;
import static com.virtualcard.common.domain.MoneyFixtures.usd;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.virtualcard.PersistenceSlice;
import com.virtualcard.card.application.port.out.CardStore;
import com.virtualcard.card.domain.Card;
import com.virtualcard.card.domain.CardStatus;
import com.virtualcard.card.domain.CardType;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;

@PersistenceSlice
class JooqCardStoreIT {

    private static final Instant CREATED = Instant.parse("2026-01-01T10:00:00.123456Z");
    private static final Instant EXPIRES = Instant.parse("2029-01-01T10:00:00.123456Z");

    @Autowired
    private CardStore cards;

    @ParameterizedTest
    @EnumSource(CardStatus.class)
    void insertsAndFindsCard(CardStatus status) {
        Card card = card("100.50", status);

        cards.insert(card);

        assertThat(cards.findById(card.id())).contains(card);
    }

    @Test
    void findByIdIsEmptyForUnknownCard() {
        assertThat(cards.findById(UUID.randomUUID())).isEmpty();
    }

    @Test
    void rejectsDuplicateId() {
        Card card = insert("10.00", ACTIVE);

        assertThatExceptionOfType(DuplicateKeyException.class).isThrownBy(() -> cards.insert(card));
    }

    @ParameterizedTest
    @CsvSource({"30.25, 69.75", "100.00, 0.00"})
    void debitReturnsAndStoresNewBalance(String amount, String newBalance) {
        Card card = insert("100.00", ACTIVE);
        Card other = insert("100.00", ACTIVE);

        assertThat(cards.debitIfAllowed(card.id(), eur(amount), CREATED)).contains(eur(newBalance));

        Card updated = cards.findById(card.id()).orElseThrow();
        assertThat(updated.balance()).isEqualTo(eur(newBalance));
        assertThat(updated.updatedAt()).isAfter(CREATED);
        assertThat(updated.createdAt()).isEqualTo(CREATED);
        assertThat(cards.findById(other.id())).contains(other);
    }

    @Test
    void debitIsEmptyAndChangesNothingForInsufficientFunds() {
        Card card = insert("100.00", ACTIVE);

        assertThat(cards.debitIfAllowed(card.id(), eur("100.01"), CREATED)).isEmpty();

        assertThat(cards.findById(card.id())).contains(card);
    }

    @ParameterizedTest
    @EnumSource(value = CardStatus.class, names = "ACTIVE", mode = EnumSource.Mode.EXCLUDE)
    void debitIsEmptyAndChangesNothingForInactiveCard(CardStatus status) {
        Card card = insert("100.00", status);

        assertThat(cards.debitIfAllowed(card.id(), eur("1"), CREATED)).isEmpty();

        assertThat(cards.findById(card.id())).contains(card);
    }

    @Test
    void debitAndCreditAreEmptyAndChangeNothingForAnotherCurrency() {
        Card card = insert("100.00", ACTIVE);

        assertThat(cards.debitIfAllowed(card.id(), usd("1.00"), CREATED)).isEmpty();
        assertThat(cards.creditIfAllowed(card.id(), usd("1.00"), CREATED)).isEmpty();

        assertThat(cards.findById(card.id())).contains(card);
    }

    @Test
    void singleUseCardIsClosedByTheSameStatementAsItsSpend() {
        Card card = singleUse("100.00");

        assertThat(cards.debitIfAllowed(card.id(), eur("30.00"), CREATED)).contains(eur("70.00"));

        Card spent = cards.findById(card.id()).orElseThrow();
        assertThat(spent.type()).isEqualTo(CardType.SINGLE_USE);
        assertThat(spent.status()).isEqualTo(CardStatus.CLOSED);
        assertThat(spent.balance()).isEqualTo(eur("70.00"));
        assertThat(cards.debitIfAllowed(card.id(), eur("1.00"), CREATED)).isEmpty();
    }

    @Test
    void singleUseCardCannotBeToppedUpAndADeclinedSpendLeavesItOpen() {
        Card card = singleUse("10.00");

        assertThat(cards.creditIfAllowed(card.id(), eur("1.00"), CREATED)).isEmpty();
        assertThat(cards.debitIfAllowed(card.id(), eur("10.01"), CREATED)).isEmpty();

        assertThat(cards.findById(card.id())).contains(card);
    }

    @Test
    void standardCardStaysActiveAfterASpend() {
        Card card = insert("100.00", ACTIVE);

        cards.debitIfAllowed(card.id(), eur("100.00"), CREATED);

        assertThat(cards.findById(card.id()).orElseThrow().status()).isEqualTo(ACTIVE);
    }

    private Card singleUse(String balance) {
        Card card = new Card(
                UUID.randomUUID(), "Test Cardholder", CardType.SINGLE_USE, eur(balance), ACTIVE, CREATED, CREATED, EXPIRES);
        cards.insert(card);
        return card;
    }

    @Test
    void storesAndReturnsTheCardsCurrency() {
        Card card = new Card(UUID.randomUUID(), "Test Cardholder", CardType.STANDARD, usd("100.00"), ACTIVE, CREATED, CREATED, EXPIRES);
        cards.insert(card);

        assertThat(cards.findById(card.id())).contains(card);
        assertThat(cards.debitIfAllowed(card.id(), usd("30.00"), CREATED)).contains(usd("70.00"));
        assertThat(cards.creditIfAllowed(card.id(), usd("5.00"), CREATED)).contains(usd("75.00"));
    }

    @Test
    void creditReturnsAndStoresNewBalance() {
        Card card = insert("0.00", ACTIVE);
        Card other = insert("5.00", ACTIVE);

        assertThat(cards.creditIfAllowed(card.id(), eur("50.25"), CREATED)).contains(eur("50.25"));

        Card updated = cards.findById(card.id()).orElseThrow();
        assertThat(updated.balance()).isEqualTo(eur("50.25"));
        assertThat(updated.updatedAt()).isAfter(CREATED);
        assertThat(cards.findById(other.id())).contains(other);
    }

    @ParameterizedTest
    @EnumSource(value = CardStatus.class, names = "ACTIVE", mode = EnumSource.Mode.EXCLUDE)
    void creditIsEmptyAndChangesNothingForInactiveCard(CardStatus status) {
        Card card = insert("100.00", status);

        assertThat(cards.creditIfAllowed(card.id(), eur("1"), CREATED)).isEmpty();

        assertThat(cards.findById(card.id())).contains(card);
    }

    @Test
    void debitAndCreditWorkUntilTheCardExpires() {
        Card card = insert("100.00", ACTIVE);
        Instant lastMoment = EXPIRES.minusNanos(1_000);

        assertThat(cards.debitIfAllowed(card.id(), eur("1"), EXPIRES)).isEmpty();
        assertThat(cards.creditIfAllowed(card.id(), eur("1"), EXPIRES)).isEmpty();
        assertThat(cards.findById(card.id())).contains(card);

        assertThat(cards.debitIfAllowed(card.id(), eur("1"), lastMoment)).contains(eur("99.00"));
        assertThat(cards.creditIfAllowed(card.id(), eur("1"), lastMoment)).contains(eur("100.00"));
    }

    @Test
    void debitAndCreditAreEmptyForUnknownCard() {
        assertThat(cards.debitIfAllowed(UUID.randomUUID(), eur("1"), CREATED)).isEmpty();
        assertThat(cards.creditIfAllowed(UUID.randomUUID(), eur("1"), CREATED)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.00", "-1.00", "1.001"})
    void debitAndCreditRejectInvalidAmounts(String amount) {
        Card card = insert("100.00", ACTIVE);

        assertThatIllegalArgumentException().isThrownBy(() -> cards.debitIfAllowed(card.id(), eur(amount), CREATED));
        assertThatIllegalArgumentException().isThrownBy(() -> cards.creditIfAllowed(card.id(), eur(amount), CREATED));

        assertThat(cards.findById(card.id())).contains(card);
    }

    @ParameterizedTest
    @CsvSource({"ACTIVE, BLOCKED", "BLOCKED, ACTIVE", "ACTIVE, CLOSED", "BLOCKED, CLOSED"})
    void changesStatusWhenAllowed(CardStatus from, CardStatus to) {
        Card card = insert("100.00", from);
        Card other = insert("100.00", from);

        Card changed = cards.changeStatusIfAllowed(card.id(), to).orElseThrow();

        assertThat(changed.status()).isEqualTo(to);
        assertThat(changed.balance()).isEqualTo(card.balance());
        assertThat(changed.updatedAt()).isAfter(CREATED);
        assertThat(cards.findById(card.id())).contains(changed);
        assertThat(cards.findById(other.id())).contains(other);
    }

    @ParameterizedTest
    @EnumSource(CardStatus.class)
    void changingToTheCurrentStatusReturnsTheCardUnchanged(CardStatus status) {
        Card card = insert("100.00", status);

        assertThat(cards.changeStatusIfAllowed(card.id(), status)).contains(card);

        assertThat(cards.findById(card.id())).contains(card);
    }

    @ParameterizedTest
    @EnumSource(value = CardStatus.class, names = "CLOSED", mode = EnumSource.Mode.EXCLUDE)
    void closedCardCannotBeReopened(CardStatus to) {
        Card card = insert("100.00", CardStatus.CLOSED);

        assertThat(cards.changeStatusIfAllowed(card.id(), to)).isEmpty();

        assertThat(cards.findById(card.id())).contains(card);
    }

    @Test
    void changeStatusIsEmptyForUnknownCard() {
        assertThat(cards.changeStatusIfAllowed(UUID.randomUUID(), CardStatus.BLOCKED)).isEmpty();
    }

    private Card insert(String balance, CardStatus status) {
        Card card = card(balance, status);
        cards.insert(card);
        return card;
    }

    private static Card card(String balance, CardStatus status) {
        return new Card(UUID.randomUUID(), "Test Cardholder", CardType.STANDARD, eur(balance), status, CREATED, CREATED, EXPIRES);
    }
}
