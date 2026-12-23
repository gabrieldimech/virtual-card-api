package com.virtualcard.observability.application;

import com.virtualcard.card.domain.CardCreatedEvent;
import com.virtualcard.card.domain.DeclineReason;
import com.virtualcard.transaction.domain.PaymentRecordedEvent;
import com.virtualcard.transaction.domain.Transaction;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Logs and counts new cards and payments. Runs after commit, so work that was rolled back, such as the loser of an
 * idempotency race, is never reported. Replays publish no event, so they are not counted twice.
 */
@Component
class ActivityListener {

    private static final Logger log = LoggerFactory.getLogger(ActivityListener.class);

    /** Prometheus needs the same tags on every series, so successful payments have a reason too. */
    private static final String NO_REASON = "NONE";

    private final MeterRegistry meters;
    private final Counter cardsCreated;

    ActivityListener(MeterRegistry meters) {
        this.meters = meters;
        this.cardsCreated = Counter.builder("cards.created")
                .description("Cards created")
                .register(meters);
    }

    @TransactionalEventListener
    void on(CardCreatedEvent event) {
        cardsCreated.increment();
        log.info(
                "Card created: cardId={} type={} initialBalance={} currency={}",
                event.cardId(),
                event.type(),
                event.initialBalance().amount(),
                event.initialBalance().currency());
    }

    @TransactionalEventListener
    void on(PaymentRecordedEvent event) {
        Transaction payment = event.transaction();
        String reason = reasonOf(payment.declineReason());
        Counter.builder("card.transactions")
                .description("Spends and top-ups, by outcome")
                .tag("type", payment.type().name())
                .tag("status", payment.status().name())
                .tag("reason", reason)
                .register(meters)
                .increment();
        log.info(
                "Payment recorded: cardId={} transactionId={} type={} amount={} currency={} status={} reason={}",
                payment.cardId(),
                payment.id(),
                payment.type(),
                payment.amount().amount(),
                payment.amount().currency(),
                payment.status(),
                reason);
    }

    private static String reasonOf(DeclineReason reason) {
        return reason == null ? NO_REASON : reason.name();
    }
}
