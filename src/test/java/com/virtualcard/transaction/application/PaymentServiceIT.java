package com.virtualcard.transaction.application;

import static com.virtualcard.common.domain.MoneyFixtures.eur;
import static com.virtualcard.common.domain.MoneyFixtures.usd;
import static com.virtualcard.jooq.Tables.CARD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.tuple;

import com.virtualcard.PostgresTestConfiguration;
import com.virtualcard.card.application.CardService;
import com.virtualcard.card.application.CreateCardCommand;
import com.virtualcard.card.application.port.out.CardStore;
import com.virtualcard.card.domain.Card;
import com.virtualcard.card.domain.CardNotFoundException;
import com.virtualcard.card.domain.CardStatus;
import com.virtualcard.card.domain.CardType;
import com.virtualcard.card.domain.DeclineReason;
import com.virtualcard.common.domain.Money;
import com.virtualcard.idempotency.application.port.out.IdempotencyStore;
import com.virtualcard.idempotency.domain.IdempotencyConflictException;
import com.virtualcard.idempotency.domain.IdempotencyRecord;
import com.virtualcard.idempotency.domain.IdempotentOperation;
import com.virtualcard.transaction.application.PaymentResult.Approved;
import com.virtualcard.transaction.application.PaymentResult.Declined;
import com.virtualcard.transaction.domain.Transaction;
import com.virtualcard.transaction.domain.TransactionStatus;
import com.virtualcard.transaction.domain.TransactionType;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.jooq.DSLContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;

/** Not transactional, so commits, rollbacks and races are real. Each test uses its own cards and keys. */
@SpringBootTest
@Import(PostgresTestConfiguration.class)
class PaymentServiceIT {

    @Autowired
    private PaymentService payments;

    @Autowired
    private TransactionHistoryService history;

    @Autowired
    private CardService cardService;

    @Autowired
    private LedgerReconciler reconciler;

    @Autowired
    private CardStore cards;

    @Autowired
    private IdempotencyStore idempotency;

    @Autowired
    private DSLContext dsl;

    private final String key = newKey();

    @Test
    void spendAndTopUpChangeBalanceAndLedger() {
        UUID cardId = createCard("100.00");

        Approved spend = (Approved) payments.spend(cardId, eur("30.25"), newKey());
        Approved topUp = (Approved) payments.topUp(cardId, eur("10.00"), newKey());

        assertThat(spend.newBalance()).isEqualTo(eur("69.75"));
        assertThat(topUp.newBalance()).isEqualTo(eur("79.75"));
        assertThat(balance(cardId)).isEqualTo(new BigDecimal("79.75"));
        assertThat(ledger(cardId)).contains(spend.transaction(), topUp.transaction());
        assertReconciled(cardId);
    }

    @ParameterizedTest
    @EnumSource(value = CardStatus.class, names = "ACTIVE", mode = EnumSource.Mode.EXCLUDE)
    void spendAndTopUpAreDeclinedOnInactiveCard(CardStatus status) {
        UUID cardId = UUID.randomUUID();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Instant expires = now.plus(1, ChronoUnit.DAYS);
        cards.insert(new Card(cardId, "Test Cardholder", CardType.STANDARD, eur("100.00"), status, now, now, expires));

        Declined spend = (Declined) payments.spend(cardId, eur("1"), newKey());
        Declined topUp = (Declined) payments.topUp(cardId, eur("1"), newKey());

        assertThat(spend.reason()).isEqualTo(DeclineReason.CARD_NOT_ACTIVE);
        assertThat(topUp.reason()).isEqualTo(DeclineReason.CARD_NOT_ACTIVE);
        assertThat(balance(cardId)).isEqualTo(new BigDecimal("100.00"));
        assertThat(ledger(cardId))
                .extracting(Transaction::id)
                .containsExactlyInAnyOrder(spend.transactionId(), topUp.transactionId());
    }

    @Test
    void unknownCardIsNotFoundAndTheKeyStaysUnused() {
        UUID unknown = UUID.randomUUID();

        assertThatExceptionOfType(CardNotFoundException.class)
                .isThrownBy(() -> payments.spend(unknown, eur("1"), key));

        assertThat(idempotency.find(key, IdempotentOperation.SPEND)).isEmpty();
    }

    @Test
    void failureAfterTheBalanceChangedRollsEverythingBack() {
        UUID cardId = createCard("100.00");
        // Too long for the key column, so the last insert of the transaction fails
        String tooLong = "k".repeat(256);

        assertThatExceptionOfType(DataIntegrityViolationException.class)
                .isThrownBy(() -> payments.spend(cardId, eur("10"), tooLong));

        assertThat(balance(cardId)).isEqualTo(new BigDecimal("100.00"));
        assertThat(ledger(cardId)).hasSize(1);
        assertReconciled(cardId);
    }

    // Concurrency

    @Test
    void hundredConcurrentSpendsWithFundsForFiftyNeverOverdraw() throws Exception {
        UUID cardId = createCard("500.00");

        List<PaymentResult> results = runConcurrently(
                Collections.nCopies(100, () -> payments.spend(cardId, eur("10"), newKey())));

        // Each approval saw a different balance: 490, 480, ... 0
        List<Money> expectedBalances = IntStream.range(0, 50)
                .mapToObj(i -> eur(String.valueOf(i * 10)))
                .toList();
        assertThat(approved(results))
                .extracting(Approved::newBalance)
                .containsExactlyInAnyOrderElementsOf(expectedBalances);
        assertThat(declined(results))
                .hasSize(50)
                .extracting(Declined::reason)
                .containsOnly(DeclineReason.INSUFFICIENT_FUNDS);

        assertThat(balance(cardId)).isEqualTo(new BigDecimal("0.00"));
        assertThat(spends(cardId, TransactionStatus.SUCCESSFUL)).hasSize(50);
        assertThat(spends(cardId, TransactionStatus.DECLINED)).hasSize(50);
        assertReconciled(cardId);
    }

    @Test
    void concurrentSpendsAndTopUpsAddUp() throws Exception {
        BigDecimal initial = new BigDecimal("20.00");
        BigDecimal spend = new BigDecimal("3.00");
        BigDecimal topUp = new BigDecimal("2.00");
        Money spendAmount = eur("3.00");
        Money topUpAmount = eur("2.00");
        UUID cardId = createCard("20.00");
        List<Callable<PaymentResult>> calls = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            calls.add(() -> payments.spend(cardId, spendAmount, newKey()));
            calls.add(() -> payments.topUp(cardId, topUpAmount, newKey()));
        }

        List<PaymentResult> results = runConcurrently(calls);

        List<Approved> approved = approved(results);
        long topUps = approved.stream()
                .filter(result -> result.transaction().type() == TransactionType.TOP_UP)
                .count();
        long successfulSpends = approved.size() - topUps;
        assertThat(topUps).isEqualTo(50);
        assertThat(approved).allSatisfy(result -> assertThat(result.newBalance().isNegative()).isFalse());
        assertThat(balance(cardId))
                .isEqualTo(initial.add(topUp.multiply(BigDecimal.valueOf(topUps)))
                        .subtract(spend.multiply(BigDecimal.valueOf(successfulSpends))));
        assertThat(ledger(cardId)).hasSize(101);
        assertReconciled(cardId);
    }

    // Idempotency

    @Test
    void concurrentReplaysOfTheSameKeySpendOnce() throws Exception {
        UUID cardId = createCard("100.00");

        List<PaymentResult> results =
                runConcurrently(Collections.nCopies(20, () -> payments.spend(cardId, eur("10"), key)));

        assertThat(results).hasSize(20).containsOnly(results.getFirst());
        assertThat(approved(results)).hasSize(20);
        assertThat(balance(cardId)).isEqualTo(new BigDecimal("90.00"));
        assertThat(spends(cardId, TransactionStatus.SUCCESSFUL)).hasSize(1);
        assertReconciled(cardId);
    }

    @Test
    void sameKeyWithDifferentBodyConflicts() {
        UUID cardId = createCard("100.00");
        payments.spend(cardId, eur("10"), key);

        assertThatExceptionOfType(IdempotencyConflictException.class)
                .isThrownBy(() -> payments.spend(cardId, eur("1"), key));

        assertThat(balance(cardId)).isEqualTo(new BigDecimal("90.00"));
    }

    @Test
    void sameKeyWithDifferentCurrencyConflicts() {
        UUID cardId = createCard("100.00");
        payments.spend(cardId, eur("10"), key);

        assertThatExceptionOfType(IdempotencyConflictException.class)
                .isThrownBy(() -> payments.spend(cardId, usd("10"), key));
    }

    @Test
    void paymentInAnotherCurrencyIsDeclinedAndRecorded() {
        UUID cardId = createCard("100.00");

        Declined spend = (Declined) payments.spend(cardId, usd("1.00"), newKey());
        Declined topUp = (Declined) payments.topUp(cardId, usd("1.00"), newKey());

        assertThat(spend.reason()).isEqualTo(DeclineReason.CURRENCY_MISMATCH);
        assertThat(topUp.reason()).isEqualTo(DeclineReason.CURRENCY_MISMATCH);
        assertThat(balance(cardId)).isEqualTo(new BigDecimal("100.00"));
        assertThat(ledger(cardId))
                .filteredOn(row -> row.status() == TransactionStatus.DECLINED)
                .extracting(Transaction::id, Transaction::amount, Transaction::declineReason)
                .containsExactlyInAnyOrder(
                        tuple(spend.transactionId(), usd("1.00"), DeclineReason.CURRENCY_MISMATCH),
                        tuple(topUp.transactionId(), usd("1.00"), DeclineReason.CURRENCY_MISMATCH));
        assertReconciled(cardId);
    }

    @Test
    void dollarCardSpendsAndTopsUpInDollars() {
        UUID cardId = cardService
                .createCard(new CreateCardCommand("Test Cardholder", CardType.STANDARD, usd("50.00")), newKey())
                .id();

        Approved spend = (Approved) payments.spend(cardId, usd("20.00"), newKey());
        Approved topUp = (Approved) payments.topUp(cardId, usd("5.00"), newKey());

        assertThat(spend.newBalance()).isEqualTo(usd("30.00"));
        assertThat(topUp.newBalance()).isEqualTo(usd("35.00"));
        assertThat(cardService.getCard(cardId).balance()).isEqualTo(usd("35.00"));
        assertThat(reconciler.reconcile(cardId).ledgerBalance()).isEqualTo(usd("35.00"));
        assertThat(payments.spend(cardId, eur("1.00"), newKey()))
                .isInstanceOfSatisfying(
                        Declined.class, declined -> assertThat(declined.reason()).isEqualTo(DeclineReason.CURRENCY_MISMATCH));
    }

    @Test
    void singleUseCardApprovesExactlyOneOfManySimultaneousSpends() throws Exception {
        UUID cardId = cardService
                .createCard(new CreateCardCommand("Test Cardholder", CardType.SINGLE_USE, eur("100.00")), newKey())
                .id();

        List<PaymentResult> results =
                runConcurrently(Collections.nCopies(20, () -> payments.spend(cardId, eur("10"), newKey())));

        assertThat(approved(results)).singleElement().satisfies(spend -> assertThat(spend.newBalance())
                .isEqualTo(eur("90.00")));
        assertThat(declined(results))
                .hasSize(19)
                .allSatisfy(decline -> assertThat(decline.reason()).isEqualTo(DeclineReason.CARD_NOT_ACTIVE));
        Card card = cardService.getCard(cardId);
        assertThat(card.status()).isEqualTo(CardStatus.CLOSED);
        assertThat(card.balance()).isEqualTo(eur("90.00"));
        assertReconciled(cardId);
    }

    @Test
    void singleUseCardTopUpIsDeclinedAndRecorded() {
        UUID cardId = cardService
                .createCard(new CreateCardCommand("Test Cardholder", CardType.SINGLE_USE, eur("20.00")), newKey())
                .id();

        Declined topUp = (Declined) payments.topUp(cardId, eur("5.00"), newKey());

        assertThat(topUp.reason()).isEqualTo(DeclineReason.TOP_UP_NOT_ALLOWED);
        assertThat(ledger(cardId))
                .filteredOn(row -> row.status() == TransactionStatus.DECLINED)
                .extracting(Transaction::id, Transaction::declineReason)
                .containsExactly(tuple(topUp.transactionId(), DeclineReason.TOP_UP_NOT_ALLOWED));
        assertThat(balance(cardId)).isEqualTo(new BigDecimal("20.00"));
        assertThat(cardService.getCard(cardId).status()).isEqualTo(CardStatus.ACTIVE);
    }

    @Test
    void sameKeyForAnotherCardTypeConflicts() {
        cardService.createCard(new CreateCardCommand("Test Cardholder", CardType.STANDARD, eur("10.00")), key);

        assertThatExceptionOfType(IdempotencyConflictException.class)
                .isThrownBy(() -> cardService.createCard(
                        new CreateCardCommand("Test Cardholder", CardType.SINGLE_USE, eur("10.00")), key));
    }

    @Test
    void sameKeyOnDifferentCardConflicts() {
        UUID first = createCard("100.00");
        UUID second = createCard("100.00");
        payments.spend(first, eur("10"), key);

        assertThatExceptionOfType(IdempotencyConflictException.class)
                .isThrownBy(() -> payments.spend(second, eur("10"), key));

        assertThat(balance(second)).isEqualTo(new BigDecimal("100.00"));
        assertThat(ledger(second)).hasSize(1);
    }

    @Test
    void declineSurvivesCommitAndReplaysAsTheSame422() {
        UUID cardId = createCard("5.00");

        Declined declined = (Declined) payments.spend(cardId, eur("10"), key);

        assertThat(declined.reason()).isEqualTo(DeclineReason.INSUFFICIENT_FUNDS);
        assertThat(spends(cardId, TransactionStatus.DECLINED))
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.id()).isEqualTo(declined.transactionId());
                    assertThat(row.declineReason()).isEqualTo(DeclineReason.INSUFFICIENT_FUNDS);
                });
        IdempotencyRecord stored =
                idempotency.find(key, IdempotentOperation.SPEND).orElseThrow();
        assertThat(stored.responseStatus()).isEqualTo(422);
        assertThat(stored.resourceId()).isEqualTo(declined.transactionId());

        // The replay must not be approved just because the card has funds now
        payments.topUp(cardId, eur("100.00"), newKey());
        assertThat(payments.spend(cardId, eur("10"), key)).isEqualTo(declined);

        assertThat(idempotency.find(key, IdempotentOperation.SPEND)).contains(stored);
        assertThat(spends(cardId, TransactionStatus.DECLINED)).hasSize(1);
        assertThat(balance(cardId)).isEqualTo(new BigDecimal("105.00"));
        assertReconciled(cardId);
    }

    // Reconciliation

    @Test
    void reconcilerReportsBalanceThatDoesNotMatchTheLedger() {
        UUID cardId = createCard("100.00");
        dsl.update(CARD)
                .set(CARD.BALANCE, new BigDecimal("99.00"))
                .where(CARD.ID.eq(cardId))
                .execute();

        Reconciliation reconciliation = reconciler.reconcile(cardId);

        assertThat(reconciliation.isBalanced()).isFalse();
        assertThat(reconciliation.cardBalance()).isEqualTo(eur("99.00"));
        assertThat(reconciliation.ledgerBalance()).isEqualTo(eur("100.00"));
    }

    @Test
    void reconcilerRejectsUnknownCard() {
        assertThatExceptionOfType(CardNotFoundException.class)
                .isThrownBy(() -> reconciler.reconcile(UUID.randomUUID()));
    }

    private void assertReconciled(UUID cardId) {
        assertThat(reconciler.reconcile(cardId)).matches(Reconciliation::isBalanced, "balance equals ledger");
    }

    /** Runs each call on its own thread, released together, and returns all results. Fails if any call throws. */
    private static List<PaymentResult> runConcurrently(List<Callable<PaymentResult>> calls) throws Exception {
        CountDownLatch ready = new CountDownLatch(calls.size());
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newFixedThreadPool(calls.size())) {
            List<Future<PaymentResult>> futures = new ArrayList<>();
            for (Callable<PaymentResult> call : calls) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return call.call();
                }));
            }
            ready.await();
            start.countDown();

            List<PaymentResult> results = new ArrayList<>();
            for (Future<PaymentResult> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        }
    }

    private UUID createCard(String balance) {
        return cardService
                .createCard(new CreateCardCommand("Test Cardholder", CardType.STANDARD, eur(balance)), newKey())
                .id();
    }

    private BigDecimal balance(UUID cardId) {
        return cardService.getCard(cardId).balance().amount();
    }

    private List<Transaction> ledger(UUID cardId) {
        return history.list(cardId, 0, 1000);
    }

    private List<Transaction> spends(UUID cardId, TransactionStatus status) {
        return ledger(cardId).stream()
                .filter(row -> row.type() == TransactionType.SPEND && row.status() == status)
                .toList();
    }

    private static List<Approved> approved(List<PaymentResult> results) {
        return results.stream()
                .filter(Approved.class::isInstance)
                .map(Approved.class::cast)
                .toList();
    }

    private static List<Declined> declined(List<PaymentResult> results) {
        return results.stream()
                .filter(Declined.class::isInstance)
                .map(Declined.class::cast)
                .toList();
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }
}
