package com.virtualcard.card.service;

import com.virtualcard.card.domain.Card;
import com.virtualcard.card.domain.CardCreatedEvent;
import com.virtualcard.card.domain.CardNotFoundException;
import com.virtualcard.card.domain.CardStatus;
import com.virtualcard.card.domain.InvalidStatusTransitionException;
import com.virtualcard.card.persistence.CardRepository;
import com.virtualcard.idempotency.domain.IdempotentOperation;
import com.virtualcard.idempotency.domain.RequestHash;
import com.virtualcard.idempotency.service.IdempotencyService;
import com.virtualcard.idempotency.service.IdempotentOutcome;
import com.virtualcard.transaction.domain.Transaction;
import com.virtualcard.transaction.domain.TransactionStatus;
import com.virtualcard.transaction.domain.TransactionType;
import com.virtualcard.transaction.persistence.TransactionRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

@Service
public class CardService {

    private static final Logger log = LoggerFactory.getLogger(CardService.class);

    private static final int CREATED = 201;

    private final CardRepository cards;
    private final TransactionRepository transactions;
    private final IdempotencyService idempotency;
    private final ApplicationEventPublisher events;
    private final CardExpiryProperties expiry;
    private final Clock clock;

    public CardService(
            CardRepository cards,
            TransactionRepository transactions,
            IdempotencyService idempotency,
            ApplicationEventPublisher events,
            CardExpiryProperties expiry,
            Clock clock) {
        this.cards = cards;
        this.transactions = transactions;
        this.idempotency = idempotency;
        this.events = events;
        this.expiry = expiry;
        this.clock = clock;
    }

    /**
     * Creates an ACTIVE card and records its initial balance in the ledger. Replaying the key returns the card as it
     * was created, even if it has changed since.
     *
     * @throws com.virtualcard.idempotency.domain.IdempotencyConflictException if the key was used for a different
     *     request
     */
    public Card createCard(CreateCardCommand command, String idempotencyKey) {
        String requestHash = RequestHash.of(
                IdempotentOperation.CREATE_CARD,
                command.cardholderName(),
                command.initialBalance().toPlainString());
        return idempotency.execute(
                idempotencyKey, IdempotentOperation.CREATE_CARD, requestHash, Card.class, () -> insertCard(command));
    }

    /** @throws CardNotFoundException if the card does not exist */
    public Card getCard(UUID cardId) {
        return cards.findById(cardId).orElseThrow(() -> new CardNotFoundException(cardId));
    }

    /**
     * Returns one page of the card's transactions, newest first.
     *
     * @param page zero-based page number
     * @throws CardNotFoundException if the card does not exist
     */
    public List<Transaction> listTransactions(UUID cardId, int page, int size) {
        getCard(cardId);
        return transactions.findByCardId(cardId, page, size);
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
                command.initialBalance(),
                CardStatus.ACTIVE,
                now,
                now,
                expiresAt);
        cards.insert(card);
        // Ledger amounts must be positive. Without a row, the ledger still sums to the zero balance.
        if (card.balance().signum() > 0) {
            transactions.insert(new Transaction(
                    UUID.randomUUID(),
                    card.id(),
                    TransactionType.INITIAL_LOAD,
                    card.balance(),
                    TransactionStatus.SUCCESSFUL,
                    null,
                    now));
        }
        events.publishEvent(new CardCreatedEvent(card.id(), card.balance()));
        return new IdempotentOutcome<>(card, CREATED, card.id());
    }
}
