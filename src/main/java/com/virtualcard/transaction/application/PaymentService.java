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
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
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
        Money debit = amount.requirePositive();
        return execute(
                idempotencyKey,
                IdempotentOperation.SPEND,
                cardId,
                debit,
                () -> apply(cardId, TransactionType.SPEND, debit, card -> card.debit(debit, clock.instant())));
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
        Money credit = amount.requirePositive();
        return execute(
                idempotencyKey,
                IdempotentOperation.TOP_UP,
                cardId,
                credit,
                () -> apply(cardId, TransactionType.TOP_UP, credit, card -> card.credit(credit, clock.instant())));
    }

    /** The timer covers the whole call, including the commit, for every outcome: replays and failures too. */
    private PaymentResult execute(
            String key,
            IdempotentOperation operation,
            UUID cardId,
            Money amount,
            Supplier<IdempotentOutcome<PaymentResult>> action) {
        String requestHash = RequestHash.of(operation, cardId, amount);
        return Timer.builder("card.transaction.duration")
                .description("Time to process a spend or top-up, including the commit")
                .tag("type", operation.name())
                .register(meters)
                .record(() -> idempotency.execute(key, operation, requestHash, PaymentResult.class, action));
    }

    /** Locks the card, lets it decide, then saves the card if approved and the ledger row either way. */
    private IdempotentOutcome<PaymentResult> apply(
            UUID cardId, TransactionType type, Money amount, Function<Card, BalanceChange> change) {
        Card card = cards.findByIdForUpdate(cardId).orElseThrow(() -> new CardNotFoundException(cardId));
        return switch (change.apply(card)) {
            case BalanceChange.Approved approved -> {
                cards.update(approved.card());
                Transaction successful = record(cardId, type, amount, TransactionStatus.SUCCESSFUL, null);
                yield new IdempotentOutcome<>(
                        new PaymentResult.Approved(successful, approved.card().balance()), CREATED, successful.id());
            }
            case BalanceChange.Declined declined -> {
                Transaction row = record(cardId, type, amount, TransactionStatus.DECLINED, declined.reason());
                yield new IdempotentOutcome<>(
                        new PaymentResult.Declined(declined.reason(), row.id()), UNPROCESSABLE_CONTENT, row.id());
            }
        };
    }

    private Transaction record(
            UUID cardId, TransactionType type, Money amount, TransactionStatus status, DeclineReason reason) {
        Transaction transaction =
                new Transaction(UUID.randomUUID(), cardId, type, amount, status, reason, clock.instant());
        transactions.insert(transaction);
        events.publishEvent(new PaymentRecordedEvent(transaction));
        return transaction;
    }
}
