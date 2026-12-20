package com.virtualcard.audit.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * An event to be published.
 *
 * @param aggregateId what the event is about; events with the same id are published in order
 * @param payload the event's data as JSON
 */
public record OutboxEvent(
        UUID id, String aggregateType, UUID aggregateId, String eventType, String payload, Instant createdAt) {}
