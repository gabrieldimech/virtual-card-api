package com.virtualcard.card.service;

import static com.virtualcard.jooq.Tables.CARD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.tuple;

import com.virtualcard.PostgresTestConfiguration;
import com.virtualcard.card.domain.Card;
import com.virtualcard.card.domain.CardNotFoundException;
import com.virtualcard.card.domain.CardStatus;
import com.virtualcard.card.persistence.CardRepository;
import com.virtualcard.idempotency.domain.IdempotencyConflictException;
import com.virtualcard.idempotency.domain.IdempotencyRecord;
import com.virtualcard.idempotency.domain.IdempotentOperation;
import com.virtualcard.idempotency.domain.RequestHash;
import com.virtualcard.idempotency.persistence.IdempotencyRepository;
import com.virtualcard.transaction.domain.Transaction;
import com.virtualcard.transaction.domain.TransactionStatus;
import com.virtualcard.transaction.domain.TransactionType;
import com.virtualcard.transaction.persistence.TransactionRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.jooq.DSLContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;

/** Not transactional, so commits, rollbacks and races are real. Each test uses its own key and cardholder name. */
@SpringBootTest
@Import(PostgresTestConfiguration.class)
class CardServiceIT {

    @Autowired
    private CardService service;

    @Autowired
    private CardRepository cards;

    @Autowired
    private TransactionRepository transactions;

    @Autowired
    private IdempotencyRepository idempotency;

    @Autowired
    private DSLContext dsl;

    private final String key = UUID.randomUUID().toString();
    private final String name = "Cardholder " + UUID.randomUUID();

    @Test
    void createsCardWithInitialLoadAndIdempotencyRecord() {
        Card card = service.createCard(command("100.50"), key);

        assertThat(card.status()).isEqualTo(CardStatus.ACTIVE);
        assertThat(card.balance()).isEqualTo(new BigDecimal("100.50"));
        assertThat(service.getCard(card.id())).isEqualTo(card);
        assertThat(service.listTransactions(card.id(), 0, 10))
                .extracting(Transaction::type, Transaction::amount, Transaction::status, Transaction::createdAt)
                .containsExactly(tuple(
                        TransactionType.INITIAL_LOAD,
                        new BigDecimal("100.50"),
                        TransactionStatus.SUCCESSFUL,
                        card.createdAt()));
        assertThat(transactions.sumSuccessfulByCard(card.id())).isEqualTo(card.balance());

        IdempotencyRecord stored =
                idempotency.find(key, IdempotentOperation.CREATE_CARD).orElseThrow();
        assertThat(stored.resourceId()).isEqualTo(card.id());
        assertThat(stored.responseStatus()).isEqualTo(201);
    }

    @Test
    void createsCardWithZeroBalanceAndEmptyLedger() {
        Card card = service.createCard(command("0"), key);

        assertThat(service.getCard(card.id()).balance()).isEqualTo(new BigDecimal("0.00"));
        assertThat(service.listTransactions(card.id(), 0, 10)).isEmpty();
        assertThat(transactions.sumSuccessfulByCard(card.id())).isEqualTo(card.balance());
    }

    @Test
    void replayReturnsTheCardAsCreatedEvenAfterItChanged() {
        Card created = service.createCard(command("100.00"), key);
        cards.creditIfAllowed(created.id(), BigDecimal.TEN, created.createdAt());

        assertThat(service.createCard(command("100"), key)).isEqualTo(created);

        assertThat(cardCount()).isEqualTo(1);
    }

    @Test
    void replayStillWorksForACardStoredBeforeCardsHadAnExpiryDate() {
        UUID id = UUID.randomUUID();
        idempotency.insert(new IdempotencyRecord(
                key,
                IdempotentOperation.CREATE_CARD,
                RequestHash.of(IdempotentOperation.CREATE_CARD, name, "100.00"),
                201,
                """
                {"id":"%s","cardholderName":"%s","balance":100.00,"status":"ACTIVE",\
                "createdAt":"2026-01-01T10:00:00Z","updatedAt":"2026-01-01T10:00:00Z"}"""
                        .formatted(id, name),
                id,
                Instant.parse("2026-01-01T10:00:00Z")));

        Card replayed = service.createCard(command("100.00"), key);

        assertThat(replayed.id()).isEqualTo(id);
        assertThat(replayed.expiresAt()).isNull();
    }

    @Test
    void sameKeyWithDifferentRequestConflicts() {
        service.createCard(command("100.00"), key);

        assertThatExceptionOfType(IdempotencyConflictException.class)
                .isThrownBy(() -> service.createCard(command("200.00"), key));

        assertThat(cardCount()).isEqualTo(1);
    }

    @Test
    void differentKeysCreateDifferentCards() {
        Card first = service.createCard(command("100.00"), key);
        Card second = service.createCard(command("100.00"), UUID.randomUUID().toString());

        assertThat(second.id()).isNotEqualTo(first.id());
        assertThat(cardCount()).isEqualTo(2);
    }

    @Test
    void concurrentRequestsWithTheSameKeyCreateOneCard() throws Exception {
        int threads = 20;
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Card>> futures = new ArrayList<>();
        try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                futures.add(executor.submit(() -> {
                    start.await();
                    return service.createCard(command("100.00"), key);
                }));
            }
            start.countDown();

            List<Card> results = new ArrayList<>();
            for (Future<Card> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            assertThat(results).hasSize(threads).containsOnly(results.getFirst());
            assertThat(service.listTransactions(results.getFirst().id(), 0, 10)).hasSize(1);
        }
        assertThat(cardCount()).isEqualTo(1);
    }

    @Test
    void failureAfterTheCardIsInsertedRollsEverythingBack() {
        // Too long for the key column, so the last insert of the transaction fails
        String tooLong = "k".repeat(256);

        assertThatExceptionOfType(DataIntegrityViolationException.class)
                .isThrownBy(() -> service.createCard(command("100.00"), tooLong));

        assertThat(cardCount()).isZero();
    }

    @Test
    void listsTransactionsInPagesNewestFirst() {
        Card card = service.createCard(command("100.00"), key);
        Transaction topUp = new Transaction(
                UUID.randomUUID(),
                card.id(),
                TransactionType.TOP_UP,
                BigDecimal.ONE,
                TransactionStatus.SUCCESSFUL,
                null,
                card.createdAt().plusSeconds(1));
        transactions.insert(topUp);

        assertThat(service.listTransactions(card.id(), 0, 1)).containsExactly(topUp);
        assertThat(service.listTransactions(card.id(), 1, 1))
                .extracting(Transaction::type)
                .containsExactly(TransactionType.INITIAL_LOAD);
        assertThat(service.listTransactions(card.id(), 2, 1)).isEmpty();
    }

    @Test
    void unknownCardIsNotFound() {
        UUID id = UUID.randomUUID();

        assertThatExceptionOfType(CardNotFoundException.class).isThrownBy(() -> service.getCard(id));
        assertThatExceptionOfType(CardNotFoundException.class)
                .isThrownBy(() -> service.listTransactions(id, 0, 10));
    }

    private CreateCardCommand command(String balance) {
        return new CreateCardCommand(name, new BigDecimal(balance));
    }

    private int cardCount() {
        return dsl.fetchCount(CARD, CARD.CARDHOLDER_NAME.eq(name));
    }
}
