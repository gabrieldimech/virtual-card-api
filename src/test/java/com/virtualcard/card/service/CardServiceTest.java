package com.virtualcard.card.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.virtualcard.card.domain.Card;
import com.virtualcard.card.domain.CardCreatedEvent;
import com.virtualcard.card.domain.CardNotFoundException;
import com.virtualcard.card.domain.CardStatus;
import com.virtualcard.card.domain.InvalidStatusTransitionException;
import com.virtualcard.card.persistence.CardRepository;
import com.virtualcard.idempotency.domain.IdempotentOperation;
import com.virtualcard.idempotency.service.IdempotencyService;
import com.virtualcard.idempotency.service.IdempotentOutcome;
import com.virtualcard.transaction.domain.Transaction;
import com.virtualcard.transaction.domain.TransactionStatus;
import com.virtualcard.transaction.domain.TransactionType;
import com.virtualcard.transaction.persistence.TransactionRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.Period;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

@ExtendWith(MockitoExtension.class)
class CardServiceTest {

    private static final Instant NOW = Instant.parse("2026-01-01T10:00:00Z");
    private static final Instant EXPIRES = Instant.parse("2028-07-01T10:00:00Z");
    private static final CardExpiryProperties EXPIRY = new CardExpiryProperties(Period.ofMonths(30), "-", 10);
    private static final String KEY = "key-1";

    @Mock
    private CardRepository cards;

    @Mock
    private TransactionRepository transactions;

    @Mock
    private IdempotencyService idempotency;

    @Mock
    private ApplicationEventPublisher events;

    @Captor
    private ArgumentCaptor<Supplier<IdempotentOutcome<Card>>> action;

    @Captor
    private ArgumentCaptor<String> requestHash;

    private CardService service;

    @BeforeEach
    void setUp() {
        service = new CardService(cards, transactions, idempotency, events, EXPIRY, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void createCardInsertsActiveCardAndInitialLoad() {
        IdempotentOutcome<Card> outcome = runCreateAction(command("Test Cardholder", "100"));

        Card card = outcome.result();
        assertThat(card)
                .isEqualTo(new Card(
                        card.id(), "Test Cardholder", new BigDecimal("100.00"), CardStatus.ACTIVE, NOW, NOW, EXPIRES));
        assertThat(outcome.responseStatus()).isEqualTo(201);
        assertThat(outcome.resourceId()).isEqualTo(card.id());
        verify(cards).insert(card);
        verify(events).publishEvent(new CardCreatedEvent(card.id(), new BigDecimal("100.00")));

        ArgumentCaptor<Transaction> load = ArgumentCaptor.forClass(Transaction.class);
        verify(transactions).insert(load.capture());
        assertThat(load.getValue())
                .isEqualTo(new Transaction(
                        load.getValue().id(),
                        card.id(),
                        TransactionType.INITIAL_LOAD,
                        new BigDecimal("100.00"),
                        TransactionStatus.SUCCESSFUL,
                        null,
                        NOW));
    }

    @Test
    void createCardWithZeroBalanceWritesNoLedgerRow() {
        Card card = runCreateAction(command("Test Cardholder", "0")).result();

        verify(cards).insert(card);
        verifyNoInteractions(transactions);
    }

    @Test
    void createCardRejectsNegativeBalanceBeforeWriting() {
        assertThatIllegalArgumentException().isThrownBy(() -> runCreateAction(command("Test Cardholder", "-0.01")));

        verifyNoInteractions(cards, transactions, events);
    }

    @Test
    void createCardWritesNothingItselfAndReturnsTheIdempotentResult() {
        Card stored = card();
        when(idempotency.execute(eq(KEY), eq(IdempotentOperation.CREATE_CARD), any(), eq(Card.class), any()))
                .thenReturn(stored);

        assertThat(service.createCard(command("Test Cardholder", "100.00"), KEY)).isSameAs(stored);

        verifyNoInteractions(cards, transactions);
    }

    @Test
    void requestHashDependsOnNameAndAmountButNotScale() {
        String original = hashOf(command("Test Cardholder", "100"));

        assertThat(hashOf(command("Test Cardholder", "100.00"))).isEqualTo(original);
        assertThat(hashOf(command("Test Cardholder", "100.01"))).isNotEqualTo(original);
        assertThat(hashOf(command("Someone Else", "100"))).isNotEqualTo(original);
    }

    @Test
    void getCardReturnsCard() {
        Card card = card();
        when(cards.findById(card.id())).thenReturn(Optional.of(card));

        assertThat(service.getCard(card.id())).isEqualTo(card);
    }

    @Test
    void getCardThrowsWhenMissing() {
        UUID id = UUID.randomUUID();
        when(cards.findById(id)).thenReturn(Optional.empty());

        assertThatExceptionOfType(CardNotFoundException.class)
                .isThrownBy(() -> service.getCard(id))
                .withMessageContaining(id.toString());
    }

    @Test
    void listTransactionsReturnsRequestedPage() {
        Card card = card();
        Transaction transaction = new Transaction(
                UUID.randomUUID(),
                card.id(),
                TransactionType.TOP_UP,
                BigDecimal.ONE,
                TransactionStatus.SUCCESSFUL,
                null,
                NOW);
        when(cards.findById(card.id())).thenReturn(Optional.of(card));
        when(transactions.findByCardId(card.id(), 2, 25)).thenReturn(List.of(transaction));

        assertThat(service.listTransactions(card.id(), 2, 25)).containsExactly(transaction);
    }

    @Test
    void listTransactionsThrowsWhenCardMissing() {
        UUID id = UUID.randomUUID();
        when(cards.findById(id)).thenReturn(Optional.empty());

        assertThatExceptionOfType(CardNotFoundException.class)
                .isThrownBy(() -> service.listTransactions(id, 0, 10));

        verifyNoInteractions(transactions);
    }

    @Test
    void changeStatusReturnsTheChangedCard() {
        Card card = card();
        when(cards.changeStatusIfAllowed(card.id(), CardStatus.ACTIVE)).thenReturn(Optional.of(card));

        assertThat(service.changeStatus(card.id(), CardStatus.ACTIVE)).isEqualTo(card);
    }

    @Test
    void changeStatusThrowsWhenTransitionIsNotAllowed() {
        Card closed = new Card(UUID.randomUUID(), "Test Cardholder", BigDecimal.TEN, CardStatus.CLOSED, NOW, NOW, EXPIRES);
        when(cards.changeStatusIfAllowed(closed.id(), CardStatus.ACTIVE)).thenReturn(Optional.empty());
        when(cards.findById(closed.id())).thenReturn(Optional.of(closed));

        assertThatExceptionOfType(InvalidStatusTransitionException.class)
                .isThrownBy(() -> service.changeStatus(closed.id(), CardStatus.ACTIVE))
                .withMessage("Card status cannot change from CLOSED to ACTIVE");
    }

    @Test
    void changeStatusThrowsWhenCardMissing() {
        UUID id = UUID.randomUUID();
        when(cards.changeStatusIfAllowed(id, CardStatus.BLOCKED)).thenReturn(Optional.empty());
        when(cards.findById(id)).thenReturn(Optional.empty());

        assertThatExceptionOfType(CardNotFoundException.class)
                .isThrownBy(() -> service.changeStatus(id, CardStatus.BLOCKED));
    }

    private IdempotentOutcome<Card> runCreateAction(CreateCardCommand command) {
        service.createCard(command, KEY);
        verify(idempotency)
                .execute(eq(KEY), eq(IdempotentOperation.CREATE_CARD), any(), eq(Card.class), action.capture());
        return action.getValue().get();
    }

    private String hashOf(CreateCardCommand command) {
        String key = UUID.randomUUID().toString();
        service.createCard(command, key);
        verify(idempotency)
                .execute(
                        eq(key),
                        eq(IdempotentOperation.CREATE_CARD),
                        requestHash.capture(),
                        eq(Card.class),
                        any());
        return requestHash.getValue();
    }

    private static CreateCardCommand command(String name, String balance) {
        return new CreateCardCommand(name, new BigDecimal(balance));
    }

    private static Card card() {
        return new Card(UUID.randomUUID(), "Test Cardholder", BigDecimal.TEN, CardStatus.ACTIVE, NOW, NOW, EXPIRES);
    }
}
