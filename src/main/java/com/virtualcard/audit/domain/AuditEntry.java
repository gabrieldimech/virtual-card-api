package com.virtualcard.audit.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * One event in the audit log.
 *
 * @param payload the event's data as JSON
 * @param occurredAt when the change happened
 * @param recordedAt when the event reached the audit log
 */
public record AuditEntry(
        UUID eventId,
        String eventType,
        String aggregateType,
        UUID aggregateId,
        String payload,
        Instant occurredAt,
        Instant recordedAt) {}
