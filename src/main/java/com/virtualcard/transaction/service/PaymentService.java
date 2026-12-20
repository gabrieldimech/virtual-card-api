package com.virtualcard.transaction.service;

import com.virtualcard.card.domain.BalanceChange;
import com.virtualcard.card.domain.Card;
import com.virtualcard.card.domain.CardNotFoundException;
import com.virtualcard.card.persistence.CardRepository;
import com.virtualcard.common.domain.MoneyUtil;
import com.virtualcard.idempotency.domain.IdempotentOperation;
import com.virtualcard.idempotency.domain.RequestHash;
import com.virtualcard.idempotency.service.IdempotencyService;
import com.virtualcard.idempotency.service.IdempotentOutcome;
import com.virtualcard.transaction.domain.DeclineReason;
import com.virtualcard.transaction.domain.PaymentRecordedEvent;
import com.virtualcard.transaction.domain.Transaction;
import com.virtualcard.transaction.domain.TransactionStatus;
import com.virtualcard.transaction.domain.TransactionType;
import com.virtualcard.transaction.persistence.TransactionRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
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

    private final CardRepository cards;
    private final TransactionRepository transactions;
    private final IdempotencyService idempotency;
    private final ApplicationEventPublisher events;
    private final MeterRegistry meters;
    private final Clock clock;

    public PaymentService(
            CardRepository cards,
            TransactionRepository transactions,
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
     * Takes the amount from the card, or declines if the card has expired, is not ACTIVE or is short of funds.
     *
     * @throws IllegalArgumentException if the amount is not a valid positive amount
     * @throws CardNotFoundException if the card does not exist
     * @throws com.virtualcard.idempotency.domain.IdempotencyConflictException if the key was used for a different
     *     request
     */
    public PaymentResult spend(UUID cardId, BigDecimal amount, String idempotencyKey) {
        BigDecimal debit = MoneyUtil.requirePositive(amount);
        return execute(
                idempotencyKey,
                IdempotentOperation.SPEND,
                cardId,
                debit,
                () -> {
                    Instant now = clock.instant();
                    return apply(
                            cardId,
                            TransactionType.SPEND,
                            debit,
                            cards.debitIfAllowed(cardId, debit, now),
                            card -> reasonFrom(card.debit(debit, now), DeclineReason.INSUFFICIENT_FUNDS));
                });
    }

    /**
     * Adds the amount to the card, or declines if the card has expired or is not ACTIVE.
     *
     * @throws IllegalArgumentException if the amount is not a valid positive amount
     * @throws CardNotFoundException if the card does not exist
     * @throws com.virtualcard.idempotency.domain.IdempotencyConflictException if the key was used for a different
     *     request
     */
    public PaymentResult topUp(UUID cardId, BigDecimal amount, String idempotencyKey) {
        BigDecimal credit = MoneyUtil.requirePositive(amount);
        return execute(
                idempotencyKey,
                IdempotentOperation.TOP_UP,
                cardId,
                credit,
                () -> {
                    Instant now = clock.instant();
                    return apply(
                            cardId,
                            TransactionType.TOP_UP,
                            credit,
                            cards.creditIfAllowed(cardId, credit, now),
                            card -> reasonFrom(card.credit(credit, now), DeclineReason.CARD_NOT_ACTIVE));
                });
    }

    /** The timer covers the whole call, including the commit, for every outcome: replays and failures too. */
    private PaymentResult execute(
            String key,
            IdempotentOperation operation,
            UUID cardId,
            BigDecimal amount,
            Supplier<IdempotentOutcome<PaymentResult>> action) {
        String requestHash = RequestHash.of(operation, cardId.toString(), amount.toPlainString());
        return Timer.builder("card.transaction.duration")
                .description("Time to process a spend or top-up, including the commit")
                .tag("type", operation.name())
                .register(meters)
                .record(() -> idempotency.execute(key, operation, requestHash, PaymentResult.class, action));
    }

    /** Records the outcome of a conditional update that has already run: empty means it was refused. */
    private IdempotentOutcome<PaymentResult> apply(
            UUID cardId,
            TransactionType type,
            BigDecimal amount,
            Optional<BigDecimal> newBalance,
            Function<Card, DeclineReason> declineReason) {
        if (newBalance.isPresent()) {
            Transaction successful = record(cardId, type, amount, TransactionStatus.SUCCESSFUL, null);
            return new IdempotentOutcome<>(
                    new PaymentResult.Approved(successful, newBalance.get()), CREATED, successful.id());
        }
        Card card = cards.findById(cardId).orElseThrow(() -> new CardNotFoundException(cardId));
        DeclineReason reason = declineReason.apply(card);
        Transaction declined = record(cardId, type, amount, TransactionStatus.DECLINED, reason);
        return new IdempotentOutcome<>(
                new PaymentResult.Declined(reason, declined.id()), UNPROCESSABLE_CONTENT, declined.id());
    }

    private Transaction record(
            UUID cardId, TransactionType type, BigDecimal amount, TransactionStatus status, DeclineReason reason) {
        Transaction transaction =
                new Transaction(UUID.randomUUID(), cardId, type, amount, status, reason, clock.instant());
        transactions.insert(transaction);
        events.publishEvent(new PaymentRecordedEvent(transaction));
        return transaction;
    }

    /**
     * The update has already been refused, so this only names the reason. The card is read after the update and may
     * have changed in between (a top-up, or an unblock); if it would now be approved, the fallback applies.
     */
    private static DeclineReason reasonFrom(BalanceChange change, DeclineReason fallback) {
        return switch (change) {
            case BalanceChange.Declined declined -> declined.reason();
            case BalanceChange.Approved approved -> fallback;
        };
    }
}
