package com.virtualcard.card.application;

import com.virtualcard.card.application.port.out.CardStore;
import com.virtualcard.card.domain.Card;
import com.virtualcard.card.domain.CardCreatedEvent;
import com.virtualcard.card.domain.CardNotFoundException;
import com.virtualcard.card.domain.CardStatus;
import com.virtualcard.card.domain.InvalidStatusTransitionException;
import com.virtualcard.idempotency.application.IdempotencyService;
import com.virtualcard.idempotency.application.IdempotentOutcome;
import com.virtualcard.idempotency.domain.IdempotentOperation;
import com.virtualcard.idempotency.domain.RequestHash;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

@Service
public class CardService {

    private static final Logger log = LoggerFactory.getLogger(CardService.class);

    private static final int CREATED = 201;

    private final CardStore cards;
    private final IdempotencyService idempotency;
    private final ApplicationEventPublisher events;
    private final CardExpiryProperties expiry;
    private final Clock clock;

    public CardService(
            CardStore cards,
            IdempotencyService idempotency,
            ApplicationEventPublisher events,
            CardExpiryProperties expiry,
            Clock clock) {
        this.cards = cards;
        this.idempotency = idempotency;
        this.events = events;
        this.expiry = expiry;
        this.clock = clock;
    }

    /**
     * Creates an ACTIVE card. Listeners to {@link CardCreatedEvent} record its initial balance in the ledger, in the
     * same transaction. Replaying the key returns the card as it was created, even if it has changed since.
     *
     * @throws com.virtualcard.idempotency.domain.IdempotencyConflictException if the key was used for a different
     *     request
     */
    public Card createCard(CreateCardCommand command, String idempotencyKey) {
        String requestHash = RequestHash.of(
                IdempotentOperation.CREATE_CARD, command.cardholderName(), command.type(), command.initialBalance());
        return idempotency.execute(
                idempotencyKey, IdempotentOperation.CREATE_CARD, requestHash, Card.class, () -> insertCard(command));
    }

    /** @throws CardNotFoundException if the card does not exist */
    public Card getCard(UUID cardId) {
        return cards.findById(cardId).orElseThrow(() -> new CardNotFoundException(cardId));
    }

    /**
     * Blocks, unblocks or closes the card. Setting the current status again changes nothing, so this is safe to
     * repeat without an idempotency key.
     *
     * @throws CardNotFoundException if the card does not exist
     * @throws InvalidStatusTransitionException if the transition is not allowed
     */
    public Card changeStatus(UUID cardId, CardStatus target) {
        return cards.changeStatusIfAllowed(cardId, target).orElseThrow(() -> refusedTransition(cardId, target));
    }

    private InvalidStatusTransitionException refusedTransition(UUID cardId, CardStatus target) {
        CardStatus current = getCard(cardId).status();
        log.warn("Status change refused: cardId={} from={} to={}", cardId, current, target);
        return new InvalidStatusTransitionException(current, target);
    }

    private IdempotentOutcome<Card> insertCard(CreateCardCommand command) {
        Instant now = clock.instant();
        Instant expiresAt =
                now.atOffset(ZoneOffset.UTC).plus(expiry.validity()).toInstant();
        Card card = new Card(
                UUID.randomUUID(),
                command.cardholderName(),
                command.type(),
                command.initialBalance(),
                CardStatus.ACTIVE,
                now,
                now,
                expiresAt);
        cards.insert(card);
        events.publishEvent(new CardCreatedEvent(card.id(), card.type(), card.balance(), now));
        return new IdempotentOutcome<>(card, CREATED, card.id());
    }
}
