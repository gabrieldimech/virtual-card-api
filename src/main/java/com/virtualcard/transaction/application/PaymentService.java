package com.virtualcard.transaction.application;

import com.virtualcard.card.application.port.out.CardStore;
import com.virtualcard.card.domain.BalanceChange;
import com.virtualcard.card.domain.Card;
import com.virtualcard.card.domain.CardNotFoundException;
import com.virtualcard.card.domain.DeclineReason;
import com.virtualcard.common.domain.Money;
import com.virtualcard.idempotency.application.IdempotencyService;
import com.virtualcard.idempotency.application.IdempotentOutcome;
import com.virtualcard.idempotency.domain.IdempotentOperation;
import com.virtualcard.idempotency.domain.RequestHash;
import com.virtualcard.transaction.application.port.out.TransactionStore;
import com.virtualcard.transaction.domain.PaymentRecordedEvent;
import com.virtualcard.transaction.domain.Transaction;
import com.virtualcard.transaction.domain.TransactionStatus;
import com.virtualcard.transaction.domain.TransactionType;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

/**
 * Moves money on and off cards. The balance change, the ledger row and the idempotency record are written in one
 * transaction, which {@link IdempotencyService} manages.
 */
@Service
public class PaymentService {

    private static final int CREATED = 201;
    private static final int UNPROCESSABLE_CONTENT = 422;

    private final CardStore cards;
    private final TransactionStore transactions;
    private final IdempotencyService idempotency;
    private final ApplicationEventPublisher events;
    private final MeterRegistry meters;
    private final Clock clock;

    public PaymentService(
            CardStore cards,
            TransactionStore transactions,
            IdempotencyService idempotency,
            ApplicationEventPublisher events,
            MeterRegistry meters,
            Clock clock) {
        this.cards = cards;
        this.transactions = transactions;
        this.idempotency = idempotency;
        this.events = events;
        this.meters = meters;
        this.clock = clock;
    }

    /**
     * Takes the amount from the card, or declines if the card has expired, is not ACTIVE, is in another currency, is
     * refused by its type's rules or is short of funds.
     *
     * @throws IllegalArgumentException if the amount is not positive
     * @throws CardNotFoundException if the card does not exist
     * @throws com.virtualcard.idempotency.domain.IdempotencyConflictException if the key was used for a different
     *     request
     */
    public PaymentResult spend(UUID cardId, Money amount, String idempotencyKey) {
        return pay(cardId, amount, idempotencyKey, IdempotentOperation.SPEND, TransactionType.SPEND, Card::debit);
    }

    /**
     * Adds the amount to the card, or declines if the card has expired, is not ACTIVE, is in another currency or is
     * refused by its type's rules.
     *
     * @throws IllegalArgumentException if the amount is not positive
     * @throws CardNotFoundException if the card does not exist
     * @throws com.virtualcard.idempotency.domain.IdempotencyConflictException if the key was used for a different
     *     request
     */
    public PaymentResult topUp(UUID cardId, Money amount, String idempotencyKey) {
        return pay(cardId, amount, idempotencyKey, IdempotentOperation.TOP_UP, TransactionType.TOP_UP, Card::credit);
    }

    /**
     * Processes the payment once per key, in one transaction. The timer covers the whole call, including the commit,
     * for every outcome: replays and failures too.
     */
    private PaymentResult pay(
            UUID cardId,
            Money amount,
            String key,
            IdempotentOperation operation,
            TransactionType type,
            CardDecision decision) {
        amount.requirePositive();
        String requestHash = RequestHash.of(operation, cardId, amount);
        return timer(operation)
                .record(() -> idempotency.execute(
                        key,
                        operation,
                        requestHash,
                        PaymentResult.class,
                        () -> process(cardId, amount, type, decision)));
    }

    /** Locks the card, lets it decide, then records the outcome. The lock is held until the transaction ends. */
    private IdempotentOutcome<PaymentResult> process(
            UUID cardId, Money amount, TransactionType type, CardDecision decision) {
        Card card = cards.findByIdForUpdate(cardId).orElseThrow(() -> new CardNotFoundException(cardId));
        return switch (decision.decide(card, amount, clock.instant())) {
            case BalanceChange.Approved(Card updated) -> approve(updated, amount, type);
            case BalanceChange.Declined(DeclineReason reason) -> decline(cardId, amount, type, reason);
        };
    }

    private IdempotentOutcome<PaymentResult> approve(Card updated, Money amount, TransactionType type) {
        cards.update(updated);
        Transaction transaction = record(updated.id(), amount, type, TransactionStatus.SUCCESSFUL, null);
        return new IdempotentOutcome<>(
                new PaymentResult.Approved(transaction, updated.balance()), CREATED, transaction.id());
    }

    /** The card is unchanged, but the decline still goes in the ledger. */
    private IdempotentOutcome<PaymentResult> decline(
            UUID cardId, Money amount, TransactionType type, DeclineReason reason) {
        Transaction transaction = record(cardId, amount, type, TransactionStatus.DECLINED, reason);
        return new IdempotentOutcome<>(
                new PaymentResult.Declined(reason, transaction.id()), UNPROCESSABLE_CONTENT, transaction.id());
    }

    /** Adds the ledger row and announces it. */
    private Transaction record(
            UUID cardId, Money amount, TransactionType type, TransactionStatus status, DeclineReason reason) {
        Transaction transaction =
                new Transaction(UUID.randomUUID(), cardId, type, amount, status, reason, clock.instant());
        transactions.insert(transaction);
        events.publishEvent(new PaymentRecordedEvent(transaction));
        return transaction;
    }

    private Timer timer(IdempotentOperation operation) {
        return Timer.builder("card.transaction.duration")
                .description("Time to process a spend or top-up, including the commit")
                .tag("type", operation.name())
                .register(meters);
    }

    /** How the card answers a payment: {@link Card#debit} or {@link Card#credit}. */
    @FunctionalInterface
    private interface CardDecision {
        BalanceChange decide(Card card, Money amount, Instant now);
    }
}
