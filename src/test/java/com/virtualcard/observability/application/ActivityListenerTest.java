package com.virtualcard.observability.application;

import static com.virtualcard.common.domain.MoneyFixtures.eur;
import static org.assertj.core.api.Assertions.assertThat;

import com.virtualcard.card.domain.CardCreatedEvent;
import com.virtualcard.card.domain.CardType;
import com.virtualcard.card.domain.DeclineReason;
import com.virtualcard.transaction.domain.PaymentRecordedEvent;
import com.virtualcard.transaction.domain.Transaction;
import com.virtualcard.transaction.domain.TransactionStatus;
import com.virtualcard.transaction.domain.TransactionType;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ActivityListenerTest {

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final ActivityListener listener = new ActivityListener(meters);

    @Test
    void countsCreatedCards() {
        assertThat(meters.get("cards.created").counter().count()).isZero();

        listener.on(new CardCreatedEvent(UUID.randomUUID(), CardType.STANDARD, eur("10"), Instant.EPOCH));

        assertThat(meters.get("cards.created").counter().count()).isEqualTo(1);
    }

    @Test
    void countsSuccessesAndDeclinesSeparately() {
        listener.on(payment(TransactionType.SPEND, null));
        listener.on(payment(TransactionType.SPEND, null));
        listener.on(payment(TransactionType.SPEND, DeclineReason.INSUFFICIENT_FUNDS));
        listener.on(payment(TransactionType.SPEND, DeclineReason.CARD_NOT_ACTIVE));
        listener.on(payment(TransactionType.TOP_UP, null));

        assertThat(count("SPEND", "SUCCESSFUL", "NONE")).isEqualTo(2);
        assertThat(count("SPEND", "DECLINED", "INSUFFICIENT_FUNDS")).isEqualTo(1);
        assertThat(count("SPEND", "DECLINED", "CARD_NOT_ACTIVE")).isEqualTo(1);
        assertThat(count("TOP_UP", "SUCCESSFUL", "NONE")).isEqualTo(1);
        assertThat(meters.get("card.transactions").counters()).hasSize(4);
    }

    private double count(String type, String status, String reason) {
        Counter counter = meters.get("card.transactions")
                .tags("type", type, "status", status, "reason", reason)
                .counter();
        return counter.count();
    }

    private static PaymentRecordedEvent payment(TransactionType type, DeclineReason reason) {
        TransactionStatus status = reason == null ? TransactionStatus.SUCCESSFUL : TransactionStatus.DECLINED;
        return new PaymentRecordedEvent(new Transaction(
                UUID.randomUUID(), UUID.randomUUID(), type, eur("1"), status, reason, Instant.EPOCH));
    }
}
