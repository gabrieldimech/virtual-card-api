package com.virtualcard.audit.adapter.out.kafka;

import com.fasterxml.jackson.annotation.JsonRawValue;
import com.virtualcard.audit.domain.OutboxEvent;
import java.time.Instant;
import java.util.UUID;

/**
 * The message sent to Kafka. Other systems read it, so only add fields; never rename or remove them.
 *
 * @param eventId stays the same if the event is sent twice, so consumers can ignore the duplicate
 * @param payload written as it is stored, so amounts keep their two decimals
 */
public record EventMessage(
        UUID eventId,
        String eventType,
        String aggregateType,
        UUID aggregateId,
        Instant occurredAt,
        @JsonRawValue String payload) {

    public static EventMessage of(OutboxEvent event) {
        return new EventMessage(
                event.id(),
                event.eventType(),
                event.aggregateType(),
                event.aggregateId(),
                event.createdAt(),
                event.payload());
    }
}
