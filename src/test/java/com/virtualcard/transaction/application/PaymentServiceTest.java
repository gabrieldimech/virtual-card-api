package com.virtualcard.transaction.application;

import static com.virtualcard.card.domain.CardStatus.ACTIVE;
import static com.virtualcard.card.domain.CardStatus.BLOCKED;
import static com.virtualcard.common.domain.MoneyFixtures.eur;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.virtualcard.card.application.port.out.CardStore;
import com.virtualcard.card.domain.Card;
import com.virtualcard.card.domain.CardNotFoundException;
import com.virtualcard.card.domain.CardStatus;
import com.virtualcard.card.domain.CardType;
import com.virtualcard.card.domain.DeclineReason;
import com.virtualcard.common.domain.Money;
import com.virtualcard.idempotency.application.IdempotencyService;
import com.virtualcard.idempotency.application.IdempotentOutcome;
import com.virtualcard.idempotency.domain.IdempotentOperation;
import com.virtualcard.transaction.application.port.out.TransactionStore;
import com.virtualcard.transaction.domain.PaymentRecordedEvent;
import com.virtualcard.transaction.domain.Transaction;
import com.virtualcard.transaction.domain.TransactionStatus;
import com.virtualcard.transaction.domain.TransactionType;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

@ExtendWith(MockitoExtension.class)
class PaymentServiceTest {

    private static final Instant NOW = Instant.parse("2026-01-01T10:00:00Z");
    private static final UUID CARD_ID = UUID.randomUUID();
    private static final Money AMOUNT = eur("30.00");
    private static final String KEY = "key-1";

    @Mock
    private CardStore cards;

    @Mock
    private TransactionStore transactions;

    @Mock
    private IdempotencyService idempotency;

    @Mock
    private ApplicationEventPublisher events;

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    @Captor
    private ArgumentCaptor<Supplier<IdempotentOutcome<PaymentResult>>> action;

    @Captor
    private ArgumentCaptor<Transaction> ledgerRow;

    private PaymentService service;

    @BeforeEach
    void setUp() {
        service = new PaymentService(
                cards, transactions, idempotency, events, meters, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void approvedSpendRecordsSuccessfulRow() {
        when(cards.debitIfAllowed(CARD_ID, AMOUNT, NOW)).thenReturn(Optional.of(eur("70.00")));

        assertApproved(runSpend(), TransactionType.SPEND, "70.00");
    }

    @Test
    void approvedTopUpRecordsSuccessfulRow() {
        when(cards.creditIfAllowed(CARD_ID, AMOUNT, NOW)).thenReturn(Optional.of(eur("130.00")));

        assertApproved(runTopUp(), TransactionType.TOP_UP, "130.00");
    }

    @Test
    void spendWithoutFundsIsDeclined() {
        refuseUpdateThenRead(card("29.99", ACTIVE));

        assertDeclined(runSpend(), TransactionType.SPEND, DeclineReason.INSUFFICIENT_FUNDS);
    }

    @ParameterizedTest
    @EnumSource(value = CardStatus.class, names = "ACTIVE", mode = EnumSource.Mode.EXCLUDE)
    void spendOnInactiveCardIsDeclinedEvenWithoutFunds(CardStatus status) {
        refuseUpdateThenRead(card("0.00", status));

        assertDeclined(runSpend(), TransactionType.SPEND, DeclineReason.CARD_NOT_ACTIVE);
    }

    @Test
    void topUpOnInactiveCardIsDeclined() {
        refuseUpdateThenRead(card("100.00", BLOCKED));

        assertDeclined(runTopUp(), TransactionType.TOP_UP, DeclineReason.CARD_NOT_ACTIVE);
    }

    @Test
    void refusedPaymentStaysDeclinedIfTheCardChangedBeforeItWasRead() {
        refuseUpdateThenRead(card("1000.00", ACTIVE));

        assertThat(runSpend().result())
                .isInstanceOfSatisfying(PaymentResult.Declined.class, declined -> assertThat(declined.reason())
                        .isEqualTo(DeclineReason.INSUFFICIENT_FUNDS));
        assertThat(runTopUp().result())
                .isInstanceOfSatisfying(PaymentResult.Declined.class, declined -> assertThat(declined.reason())
                        .isEqualTo(DeclineReason.CARD_NOT_ACTIVE));
    }

    @Test
    void unknownCardThrowsAndRecordsNothing() {
        when(cards.findById(CARD_ID)).thenReturn(Optional.empty());

        assertThatExceptionOfType(CardNotFoundException.class).isThrownBy(this::runSpend);
        assertThatExceptionOfType(CardNotFoundException.class).isThrownBy(this::runTopUp);

        verify(transactions, never()).insert(any());
        verifyNoInteractions(events);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1.00", "1.001"})
    void invalidAmountIsRejectedBeforeAnythingRuns(String amount) {
        assertThatIllegalArgumentException().isThrownBy(() -> service.spend(CARD_ID, eur(amount), KEY));
        assertThatIllegalArgumentException().isThrownBy(() -> service.topUp(CARD_ID, eur(amount), KEY));

        verifyNoInteractions(idempotency, cards, transactions);
    }

    @Test
    void replayReturnsTheStoredResultWithoutTouchingTheCard() {
        PaymentResult stored = new PaymentResult.Declined(DeclineReason.INSUFFICIENT_FUNDS, UUID.randomUUID());
        when(idempotency.execute(eq(KEY), eq(IdempotentOperation.SPEND), any(), eq(PaymentResult.class), any()))
                .thenReturn(stored);

        assertThat(service.spend(CARD_ID, AMOUNT, KEY)).isSameAs(stored);

        verifyNoInteractions(cards, transactions, events);
    }

    @Test
    void everyPaymentIsTimedByType() {
        service.spend(CARD_ID, AMOUNT, "key-1");
        service.spend(CARD_ID, AMOUNT, "key-2");
        service.topUp(CARD_ID, AMOUNT, "key-3");

        assertThat(meters.get("card.transaction.duration").tag("type", "SPEND").timer().count())
                .isEqualTo(2);
        assertThat(meters.get("card.transaction.duration").tag("type", "TOP_UP").timer().count())
                .isEqualTo(1);
    }

    @Test
    void requestHashCoversOperationCardAndAmountButNotScale() {
        String original = spendHash(CARD_ID, "30");

        assertThat(spendHash(CARD_ID, "30.00")).isEqualTo(original);
        assertThat(spendHash(CARD_ID, "30.01")).isNotEqualTo(original);
        assertThat(spendHash(UUID.randomUUID(), "30")).isNotEqualTo(original);

        service.topUp(CARD_ID, AMOUNT, KEY);
        assertThat(capturedHash(KEY, IdempotentOperation.TOP_UP)).isNotEqualTo(original);
    }

    private void refuseUpdateThenRead(Card card) {
        // Unstubbed conditional updates return Optional.empty()
        when(cards.findById(CARD_ID)).thenReturn(Optional.of(card));
    }

    private void assertApproved(IdempotentOutcome<PaymentResult> outcome, TransactionType type, String newBalance) {
        verify(transactions).insert(ledgerRow.capture());
        Transaction row = ledgerRow.getValue();
        verify(events).publishEvent(new PaymentRecordedEvent(row));
        assertThat(row)
                .isEqualTo(new Transaction(
                        row.id(), CARD_ID, type, AMOUNT, TransactionStatus.SUCCESSFUL, null, NOW));
        assertThat(outcome)
                .isEqualTo(new IdempotentOutcome<>(
                        new PaymentResult.Approved(row, eur(newBalance)), 201, row.id()));
    }

    private void assertDeclined(
            IdempotentOutcome<PaymentResult> outcome, TransactionType type, DeclineReason reason) {
        verify(transactions).insert(ledgerRow.capture());
        Transaction row = ledgerRow.getValue();
        verify(events).publishEvent(new PaymentRecordedEvent(row));
        assertThat(row)
                .isEqualTo(new Transaction(
                        row.id(), CARD_ID, type, AMOUNT, TransactionStatus.DECLINED, reason, NOW));
        assertThat(outcome)
                .isEqualTo(new IdempotentOutcome<>(new PaymentResult.Declined(reason, row.id()), 422, row.id()));
    }

    private IdempotentOutcome<PaymentResult> runSpend() {
        service.spend(CARD_ID, AMOUNT, KEY);
        return runAction(IdempotentOperation.SPEND);
    }

    private IdempotentOutcome<PaymentResult> runTopUp() {
        service.topUp(CARD_ID, AMOUNT, KEY);
        return runAction(IdempotentOperation.TOP_UP);
    }

    private IdempotentOutcome<PaymentResult> runAction(IdempotentOperation operation) {
        verify(idempotency).execute(eq(KEY), eq(operation), any(), eq(PaymentResult.class), action.capture());
        return action.getValue().get();
    }

    private String spendHash(UUID cardId, String amount) {
        String key = UUID.randomUUID().toString();
        service.spend(cardId, eur(amount), key);
        return capturedHash(key, IdempotentOperation.SPEND);
    }

    private String capturedHash(String key, IdempotentOperation operation) {
        ArgumentCaptor<String> hash = ArgumentCaptor.forClass(String.class);
        verify(idempotency).execute(eq(key), eq(operation), hash.capture(), eq(PaymentResult.class), any());
        return hash.getValue();
    }

    private static Card card(String balance, CardStatus status) {
        return new Card(CARD_ID, "Test Cardholder", CardType.STANDARD, eur(balance), status, NOW, NOW, NOW.plusSeconds(1));
    }
}
