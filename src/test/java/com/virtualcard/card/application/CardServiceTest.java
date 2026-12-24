package com.virtualcard.card.application;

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

import com.virtualcard.card.application.port.out.CardLedger;
import com.virtualcard.card.application.port.out.CardStore;
import com.virtualcard.card.domain.Card;
import com.virtualcard.card.domain.CardCreatedEvent;
import com.virtualcard.card.domain.CardExpiredException;
import com.virtualcard.card.domain.CardNotFoundException;
import com.virtualcard.card.domain.CardStatus;
import com.virtualcard.card.domain.CardType;
import com.virtualcard.card.domain.InvalidStatusTransitionException;
import com.virtualcard.idempotency.application.IdempotencyService;
import com.virtualcard.idempotency.application.IdempotentOutcome;
import com.virtualcard.idempotency.domain.IdempotentOperation;
import java.time.Clock;
import java.time.Instant;
import java.time.Period;
import java.time.ZoneOffset;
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
    private CardStore cards;

    @Mock
    private CardLedger ledger;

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
        service = new CardService(cards, ledger, idempotency, events, EXPIRY, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void createCardInsertsActiveCardAndAnnouncesIt() {
        IdempotentOutcome<Card> outcome = runCreateAction(command("Test Cardholder", "100"));

        Card card = outcome.result();
        assertThat(card)
                .isEqualTo(new Card(
                        card.id(), "Test Cardholder", CardType.STANDARD, eur("100.00"), CardStatus.ACTIVE, NOW, NOW, EXPIRES));
        assertThat(outcome.responseStatus()).isEqualTo(201);
        assertThat(outcome.resourceId()).isEqualTo(card.id());
        verify(cards).insert(card);
        verify(ledger).recordInitialLoad(card);
        verify(events).publishEvent(new CardCreatedEvent(card.id(), CardType.STANDARD, eur("100.00"), NOW));
    }

    @Test
    void createCardRejectsNegativeBalanceBeforeWriting() {
        assertThatIllegalArgumentException().isThrownBy(() -> runCreateAction(command("Test Cardholder", "-0.01")));

        verifyNoInteractions(cards, ledger, events);
    }

    @Test
    void createCardWritesNothingItselfAndReturnsTheIdempotentResult() {
        Card stored = card();
        when(idempotency.execute(eq(KEY), eq(IdempotentOperation.CREATE_CARD), any(), eq(Card.class), any()))
                .thenReturn(stored);

        assertThat(service.createCard(command("Test Cardholder", "100.00"), KEY)).isSameAs(stored);

        verifyNoInteractions(cards, events);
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
    void changeStatusSavesAndReturnsTheChangedCard() {
        Card card = card();
        when(cards.findByIdForUpdate(card.id())).thenReturn(Optional.of(card));

        Card blocked = service.changeStatus(card.id(), CardStatus.BLOCKED);

        assertThat(blocked).isEqualTo(card.changeStatus(CardStatus.BLOCKED, NOW));
        verify(cards).update(blocked);
    }

    @Test
    void changeToTheCurrentStatusSavesNothing() {
        Card card = card();
        when(cards.findByIdForUpdate(card.id())).thenReturn(Optional.of(card));

        assertThat(service.changeStatus(card.id(), CardStatus.ACTIVE)).isSameAs(card);
        verify(cards, never()).update(any());
    }

    @Test
    void changeStatusThrowsWhenTransitionIsNotAllowed() {
        Card closed = new Card(UUID.randomUUID(), "Test Cardholder", CardType.STANDARD, eur("10"), CardStatus.CLOSED, NOW, NOW, EXPIRES);
        when(cards.findByIdForUpdate(closed.id())).thenReturn(Optional.of(closed));

        assertThatExceptionOfType(InvalidStatusTransitionException.class)
                .isThrownBy(() -> service.changeStatus(closed.id(), CardStatus.ACTIVE))
                .withMessage("Card status cannot change from CLOSED to ACTIVE");
        verify(cards, never()).update(any());
    }

    @Test
    void changeStatusSavesNothingWhenUnblockingAnExpiredCard() {
        Card expired = new Card(UUID.randomUUID(), "Test Cardholder", CardType.STANDARD, eur("10"), CardStatus.BLOCKED, NOW, NOW, NOW);
        when(cards.findByIdForUpdate(expired.id())).thenReturn(Optional.of(expired));

        assertThatExceptionOfType(CardExpiredException.class)
                .isThrownBy(() -> service.changeStatus(expired.id(), CardStatus.ACTIVE));
        verify(cards, never()).update(any());
    }

    @Test
    void changeStatusThrowsWhenCardMissing() {
        UUID id = UUID.randomUUID();
        when(cards.findByIdForUpdate(id)).thenReturn(Optional.empty());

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

    @Test
    void singleUseCardMustBeFundedWhenCreated() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new CreateCardCommand("Test Cardholder", CardType.SINGLE_USE, eur("0")))
                .withMessage("a SINGLE_USE card needs an initial balance");
        assertThat(new CreateCardCommand("Test Cardholder", CardType.STANDARD, eur("0")).type())
                .isEqualTo(CardType.STANDARD);
    }

    private static CreateCardCommand command(String name, String balance) {
        return new CreateCardCommand(name, CardType.STANDARD, eur(balance));
    }

    private static Card card() {
        return new Card(UUID.randomUUID(), "Test Cardholder", CardType.STANDARD, eur("10"), CardStatus.ACTIVE, NOW, NOW, EXPIRES);
    }
}
