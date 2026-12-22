package com.virtualcard.card.application;

import static com.virtualcard.common.domain.MoneyFixtures.eur;
import static org.assertj.core.api.Assertions.assertThat;

import com.virtualcard.PostgresTestConfiguration;
import com.virtualcard.card.application.port.out.CardStore;
import com.virtualcard.card.domain.Card;
import com.virtualcard.card.domain.CardStatus;
import com.virtualcard.card.domain.CardType;
import com.virtualcard.card.domain.DeclineReason;
import com.virtualcard.transaction.application.LedgerReconciler;
import com.virtualcard.transaction.application.PaymentResult;
import com.virtualcard.transaction.application.PaymentService;
import com.virtualcard.transaction.application.Reconciliation;
import com.virtualcard.transaction.application.TransactionHistoryService;
import com.virtualcard.transaction.domain.Transaction;
import com.virtualcard.transaction.domain.TransactionStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.transaction.support.TransactionTemplate;

/** Moves the application's clock instead of waiting. The job only runs when a test calls it. */
@SpringBootTest(
        properties = {
            "virtual-card.expiry.validity=3y",
            "virtual-card.expiry.cron=-",
            "virtual-card.expiry.batch-size=2"
        })
@Import(PostgresTestConfiguration.class)
class CardExpiryIT {

    private static final Instant CREATED = Instant.parse("2026-01-01T10:00:00Z");
    private static final Instant EXPIRES = Instant.parse("2029-01-01T10:00:00Z");

    static class AdjustableClock extends Clock {

        private volatile Instant now = CREATED;

        void set(Instant instant) {
            now = instant;
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            throw new UnsupportedOperationException();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ClockConfiguration {

        @Bean
        @Primary
        AdjustableClock adjustableClock() {
            return new AdjustableClock();
        }
    }

    @Autowired
    private AdjustableClock clock;

    @Autowired
    private TransactionHistoryService history;

    @Autowired
    private CardExpiryJob job;

    @Autowired
    private CardService cardService;

    @Autowired
    private CardStore cards;

    @Autowired
    private PaymentService payments;

    @Autowired
    private LedgerReconciler reconciler;

    @Autowired
    private TransactionTemplate transaction;

    @BeforeEach
    void resetClock() {
        clock.set(CREATED);
    }

    @Test
    void cardWorksUntilItExpiresAndIsDeclinedBeforeTheJobHasRun() {
        UUID cardId = createCard();
        assertThat(cardService.getCard(cardId).expiresAt()).isEqualTo(EXPIRES);

        clock.set(EXPIRES.minusMillis(1));
        assertThat(spend(cardId)).isInstanceOf(PaymentResult.Approved.class);
        assertThat(topUp(cardId)).isInstanceOf(PaymentResult.Approved.class);

        clock.set(EXPIRES);
        assertExpired(spend(cardId));
        assertExpired(topUp(cardId));

        Card card = cardService.getCard(cardId);
        assertThat(card.status()).isEqualTo(CardStatus.ACTIVE);
        assertThat(card.balance()).isEqualTo(eur("100.00"));
        assertThat(history.list(cardId, 0, 10))
                .filteredOn(row -> row.status() == TransactionStatus.DECLINED)
                .hasSize(2)
                .extracting(Transaction::declineReason)
                .containsOnly(DeclineReason.CARD_EXPIRED);
        assertThat(reconciler.reconcile(cardId)).matches(Reconciliation::isBalanced, "balance equals ledger");
    }

    @Test
    void declineReasonStaysTheSameAfterTheJobHasClosedTheCard() {
        UUID cardId = createCard();
        clock.set(EXPIRES);

        job.closeExpiredCards();

        Card card = cardService.getCard(cardId);
        assertThat(card.status()).isEqualTo(CardStatus.CLOSED);
        assertThat(card.balance()).isEqualTo(eur("100.00"));
        assertExpired(spend(cardId));
    }

    @Test
    void jobClosesAllExpiredOpenCardsInBatchesAndNothingElse() {
        // Five cards with a batch size of two
        List<UUID> expired = Stream.of(
                        CardStatus.ACTIVE, CardStatus.BLOCKED, CardStatus.ACTIVE, CardStatus.BLOCKED, CardStatus.ACTIVE)
                .map(status -> insertCard(status, EXPIRES))
                .toList();
        Card alreadyClosed = cardService.getCard(insertCard(CardStatus.CLOSED, EXPIRES));
        Card stillValid = cardService.getCard(insertCard(CardStatus.ACTIVE, EXPIRES.plusMillis(1)));
        clock.set(EXPIRES);

        job.closeExpiredCards();

        assertThat(expired)
                .extracting(id -> cardService.getCard(id).status())
                .containsOnly(CardStatus.CLOSED);
        assertThat(cardService.getCard(alreadyClosed.id())).isEqualTo(alreadyClosed);
        assertThat(cardService.getCard(stillValid.id())).isEqualTo(stillValid);
    }

    @Test
    void jobSkipsACardThatIsInUseAndClosesItNextTime() {
        UUID busy = insertCard(CardStatus.ACTIVE, EXPIRES);
        UUID idle = insertCard(CardStatus.ACTIVE, EXPIRES);

        transaction.executeWithoutResult(status -> {
            // A payment that has changed the card but not committed yet
            assertThat(cards.debitIfAllowed(busy, eur("1"), CREATED)).isPresent();
            clock.set(EXPIRES);
            assertThat(CompletableFuture.runAsync(job::closeExpiredCards)).succeedsWithin(Duration.ofSeconds(10));
        });

        assertThat(cardService.getCard(busy).status()).isEqualTo(CardStatus.ACTIVE);
        assertThat(cardService.getCard(idle).status()).isEqualTo(CardStatus.CLOSED);

        job.closeExpiredCards();
        assertThat(cardService.getCard(busy).status()).isEqualTo(CardStatus.CLOSED);
    }

    private static void assertExpired(PaymentResult result) {
        assertThat(result).isInstanceOfSatisfying(PaymentResult.Declined.class, declined -> assertThat(declined.reason())
                .isEqualTo(DeclineReason.CARD_EXPIRED));
    }

    private PaymentResult spend(UUID cardId) {
        return payments.spend(cardId, eur("10"), newKey());
    }

    private PaymentResult topUp(UUID cardId) {
        return payments.topUp(cardId, eur("10"), newKey());
    }

    private UUID createCard() {
        return cardService
                .createCard(new CreateCardCommand("Test Cardholder", CardType.STANDARD, eur("100.00")), newKey())
                .id();
    }

    private UUID insertCard(CardStatus status, Instant expiresAt) {
        UUID id = UUID.randomUUID();
        cards.insert(new Card(id, "Test Cardholder", CardType.STANDARD, eur("10"), status, CREATED, CREATED, expiresAt));
        return id;
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }
}
