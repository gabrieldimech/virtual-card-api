package com.virtualcard.transaction.adapter.out.persistence;

import static com.virtualcard.common.domain.MoneyFixtures.eur;
import static com.virtualcard.common.domain.MoneyFixtures.usd;
import static com.virtualcard.transaction.domain.TransactionStatus.DECLINED;
import static com.virtualcard.transaction.domain.TransactionStatus.PENDING;
import static com.virtualcard.transaction.domain.TransactionStatus.SUCCESSFUL;
import static com.virtualcard.transaction.domain.TransactionType.INITIAL_LOAD;
import static com.virtualcard.transaction.domain.TransactionType.SPEND;
import static com.virtualcard.transaction.domain.TransactionType.TOP_UP;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.virtualcard.PersistenceSlice;
import com.virtualcard.card.application.port.out.CardStore;
import com.virtualcard.card.domain.Card;
import com.virtualcard.card.domain.CardStatus;
import com.virtualcard.card.domain.CardType;
import com.virtualcard.card.domain.DeclineReason;
import com.virtualcard.transaction.application.port.out.TransactionStore;
import com.virtualcard.transaction.domain.Transaction;
import com.virtualcard.transaction.domain.TransactionStatus;
import com.virtualcard.transaction.domain.TransactionType;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

@PersistenceSlice
class JooqTransactionStoreIT {

    private static final Instant START = Instant.parse("2026-01-01T10:00:00.123456Z");

    @Autowired
    private TransactionStore transactions;

    @Autowired
    private CardStore cards;

    private UUID cardId;

    @BeforeEach
    void createCard() {
        cardId = insertCard();
    }

    @ParameterizedTest
    @EnumSource(TransactionType.class)
    void insertsAndFindsTransactionOfEveryType(TransactionType type) {
        Transaction transaction = insert(cardId, type, "12.34", SUCCESSFUL, START);

        assertThat(transactions.findByCardId(cardId, 0, 10)).containsExactly(transaction);
    }

    @ParameterizedTest
    @EnumSource(DeclineReason.class)
    void insertsAndFindsDeclinedTransactionWithReason(DeclineReason reason) {
        Transaction declined = new Transaction(
                UUID.randomUUID(), cardId, SPEND, eur("12.34"), DECLINED, reason, START);

        transactions.insert(declined);

        assertThat(transactions.findByCardId(cardId, 0, 10)).containsExactly(declined);
    }

    @Test
    void rejectsTransactionForUnknownCard() {
        assertThatExceptionOfType(DataIntegrityViolationException.class)
                .isThrownBy(() -> insert(UUID.randomUUID(), SPEND, "1.00", SUCCESSFUL, START))
                .withMessageContaining("fk_card_transaction_card");
    }

    @Test
    void returnsPagesNewestFirst() {
        List<Transaction> oldestFirst = IntStream.range(0, 5)
                .mapToObj(i -> insert(cardId, TOP_UP, "1.00", SUCCESSFUL, START.plusSeconds(i)))
                .toList();

        assertThat(transactions.findByCardId(cardId, 0, 2)).containsExactly(oldestFirst.get(4), oldestFirst.get(3));
        assertThat(transactions.findByCardId(cardId, 1, 2)).containsExactly(oldestFirst.get(2), oldestFirst.get(1));
        assertThat(transactions.findByCardId(cardId, 2, 2)).containsExactly(oldestFirst.get(0));
        assertThat(transactions.findByCardId(cardId, 3, 2)).isEmpty();
    }

    @Test
    void pagesDoNotOverlapWhenTimestampsAreEqual() {
        List<Transaction> inserted = IntStream.range(0, 5)
                .mapToObj(i -> insert(cardId, TOP_UP, "1.00", SUCCESSFUL, START))
                .toList();

        List<Transaction> paged = new ArrayList<>();
        for (int page = 0; page < 3; page++) {
            paged.addAll(transactions.findByCardId(cardId, page, 2));
        }

        assertThat(paged).containsExactlyInAnyOrderElementsOf(inserted);
    }

    @Test
    void findsOnlyTheGivenCardsTransactions() {
        insert(insertCard(), TOP_UP, "1.00", SUCCESSFUL, START);

        assertThat(transactions.findByCardId(cardId, 0, 10)).isEmpty();
    }

    @Test
    void rejectsInvalidPaging() {
        assertThatIllegalArgumentException().isThrownBy(() -> transactions.findByCardId(cardId, -1, 10));
        assertThatIllegalArgumentException().isThrownBy(() -> transactions.findByCardId(cardId, 0, 0));
    }

    @Test
    void sumsLoadsAndTopUpsMinusSpends() {
        insert(cardId, INITIAL_LOAD, "100.00", SUCCESSFUL, START);
        insert(cardId, TOP_UP, "50.50", SUCCESSFUL, START);
        insert(cardId, SPEND, "30.25", SUCCESSFUL, START);

        assertThat(transactions.sumSuccessfulByCard(cardId)).isEqualTo(eur("120.25"));
    }

    @Test
    void sumIgnoresOtherStatusesAndOtherCards() {
        insert(cardId, INITIAL_LOAD, "100.00", SUCCESSFUL, START);
        insert(cardId, SPEND, "500.00", DECLINED, START);
        insert(cardId, TOP_UP, "7.00", PENDING, START);
        insert(insertCard(), TOP_UP, "9.00", SUCCESSFUL, START);

        assertThat(transactions.sumSuccessfulByCard(cardId)).isEqualTo(eur("100.00"));
    }

    @Test
    void sumIsZeroWithoutTransactions() {
        assertThat(transactions.sumSuccessfulByCard(cardId)).isEqualTo(eur("0.00"));
    }

    @Test
    void sumIsInTheCardsCurrency() {
        UUID dollarCard = UUID.randomUUID();
        cards.insert(new Card(dollarCard, "Test Cardholder", CardType.STANDARD, usd("0.00"), CardStatus.ACTIVE, START, START,
                Instant.parse("2029-01-01T10:00:00Z")));

        assertThat(transactions.sumSuccessfulByCard(dollarCard)).isEqualTo(usd("0.00"));

        transactions.insert(new Transaction(
                UUID.randomUUID(), dollarCard, TOP_UP, usd("12.50"), SUCCESSFUL, null, START));
        assertThat(transactions.sumSuccessfulByCard(dollarCard)).isEqualTo(usd("12.50"));
    }

    @Test
    void sumOfUnknownCardIsRejected() {
        assertThatIllegalArgumentException().isThrownBy(() -> transactions.sumSuccessfulByCard(UUID.randomUUID()));
    }

    @Test
    void declinedRowKeepsTheRequestedCurrency() {
        Transaction declined = new Transaction(
                UUID.randomUUID(), cardId, SPEND, usd("5.00"), DECLINED, DeclineReason.CURRENCY_MISMATCH, START);
        transactions.insert(declined);

        assertThat(transactions.findByCardId(cardId, 0, 10)).containsExactly(declined);
        assertThat(transactions.sumSuccessfulByCard(cardId)).isEqualTo(eur("0.00"));
    }

    private UUID insertCard() {
        UUID id = UUID.randomUUID();
        Instant expires = Instant.parse("2029-01-01T10:00:00Z");
        cards.insert(new Card(
                id, "Test Cardholder", CardType.STANDARD, eur("100.00"), CardStatus.ACTIVE, START, START, expires));
        return id;
    }

    private Transaction insert(
            UUID card, TransactionType type, String amount, TransactionStatus status, Instant createdAt) {
        DeclineReason reason = status == DECLINED ? DeclineReason.INSUFFICIENT_FUNDS : null;
        Transaction transaction =
                new Transaction(UUID.randomUUID(), card, type, eur(amount), status, reason, createdAt);
        transactions.insert(transaction);
        return transaction;
    }
}
