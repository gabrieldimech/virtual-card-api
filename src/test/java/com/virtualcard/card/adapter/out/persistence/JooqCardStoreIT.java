package com.virtualcard.card.adapter.out.persistence;

import static com.virtualcard.card.domain.CardStatus.ACTIVE;
import static com.virtualcard.common.domain.MoneyFixtures.eur;
import static com.virtualcard.common.domain.MoneyFixtures.usd;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.virtualcard.PersistenceSlice;
import com.virtualcard.card.application.port.out.CardStore;
import com.virtualcard.card.domain.Card;
import com.virtualcard.card.domain.CardStatus;
import com.virtualcard.card.domain.CardType;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;

@PersistenceSlice
class JooqCardStoreIT {

    private static final Instant CREATED = Instant.parse("2026-01-01T10:00:00.123456Z");
    private static final Instant LATER = Instant.parse("2026-01-02T10:00:00.654321Z");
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

    @Test
    void findByIdForUpdateReturnsTheCardOrEmpty() {
        Card card = insert("100.00", ACTIVE);

        assertThat(cards.findByIdForUpdate(card.id())).contains(card);
        assertThat(cards.findByIdForUpdate(UUID.randomUUID())).isEmpty();
    }

    @Test
    void updateSavesBalanceStatusAndUpdateTimeOfThatCardOnly() {
        Card card = insert("100.00", ACTIVE);
        Card other = insert("100.00", ACTIVE);
        Card changed = new Card(
                card.id(), "Test Cardholder", CardType.STANDARD, eur("69.75"), CardStatus.BLOCKED, CREATED, LATER, EXPIRES);

        cards.update(changed);

        assertThat(cards.findById(card.id())).contains(changed);
        assertThat(cards.findById(other.id())).contains(other);
    }

    @Test
    void storesAndReturnsTheCardsCurrencyAndType() {
        Card card = new Card(UUID.randomUUID(), "Test Cardholder", CardType.SINGLE_USE, usd("100.00"), ACTIVE, CREATED, CREATED, EXPIRES);
        cards.insert(card);

        assertThat(cards.findById(card.id())).contains(card);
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
