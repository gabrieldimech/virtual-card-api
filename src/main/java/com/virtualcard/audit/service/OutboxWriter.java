package com.virtualcard.audit.service;

import com.virtualcard.audit.domain.CardCreatedPayload;
import com.virtualcard.audit.domain.OutboxEvent;
import com.virtualcard.audit.domain.TransactionRecordedPayload;
import com.virtualcard.audit.persistence.OutboxRepository;
import com.virtualcard.card.domain.CardCreatedEvent;
import com.virtualcard.transaction.domain.PaymentRecordedEvent;
import com.virtualcard.transaction.domain.Transaction;
import java.time.Clock;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes new cards and payments to the outbox, in the transaction that records them, so both commit or neither does.
 *
 * <p>These listeners run inside the service's {@code publishEvent} call. A failure here therefore rolls the business
 * change back. Do not make them asynchronous or move them after the commit. MANDATORY rejects an event that is
 * published outside a transaction.
 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class OutboxWriter {

    private static final String CARD = "CARD";

    private final OutboxRepository outbox;
    private final JsonMapper jsonMapper;
    private final Clock clock;

    public OutboxWriter(OutboxRepository outbox, JsonMapper jsonMapper, Clock clock) {
        this.outbox = outbox;
        this.jsonMapper = jsonMapper;
        this.clock = clock;
    }

    @EventListener
    public void on(CardCreatedEvent event) {
        write("CardCreated", event.cardId(), new CardCreatedPayload(
                        event.cardId(),
                        event.initialBalance().amount(),
                        event.initialBalance().currency().name(),
                        event.type().name()));
    }

    @EventListener
    public void on(PaymentRecordedEvent event) {
        Transaction transaction = event.transaction();
        write(
                "TransactionRecorded",
                transaction.cardId(),
                new TransactionRecordedPayload(
                        transaction.id(),
                        transaction.cardId(),
                        transaction.type().name(),
                        transaction.amount().amount(),
                        transaction.status().name(),
                        transaction.declineReason() == null
                                ? null
                                : transaction.declineReason().name(),
                        transaction.amount().currency().name()));
    }

    private void write(String eventType, UUID cardId, Object payload) {
        outbox.insert(new OutboxEvent(
                UUID.randomUUID(), CARD, cardId, eventType, jsonMapper.writeValueAsString(payload), clock.instant()));
    }
}
