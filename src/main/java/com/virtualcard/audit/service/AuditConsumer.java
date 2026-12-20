package com.virtualcard.audit.service;

import com.virtualcard.audit.domain.AuditEntry;
import com.virtualcard.audit.persistence.AuditLogRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes card events from Kafka to the audit log. Kafka may deliver an event more than once, and the log keeps one
 * row per event id. {@link AuditConfiguration} decides what happens to a message that fails.
 */
@Service
@ConditionalOnBooleanProperty("audit.kafka.enabled")
public class AuditConsumer {

    private static final Logger log = LoggerFactory.getLogger(AuditConsumer.class);

    /**
     * What this consumer needs from an {@link com.virtualcard.audit.domain.EventMessage}. Separate from that class,
     * as it would be in another service.
     */
    private record Message(
            UUID eventId,
            String eventType,
            String aggregateType,
            UUID aggregateId,
            Instant occurredAt,
            JsonNode payload) {

        Message {
            Objects.requireNonNull(eventId, "eventId");
            Objects.requireNonNull(eventType, "eventType");
            Objects.requireNonNull(aggregateType, "aggregateType");
            Objects.requireNonNull(aggregateId, "aggregateId");
            Objects.requireNonNull(occurredAt, "occurredAt");
            if (payload == null || !payload.isObject()) {
                throw new IllegalArgumentException("payload must be an object");
            }
        }
    }

    private final AuditLogRepository auditLog;
    private final ObjectReader messageReader;
    private final Clock clock;

    public AuditConsumer(AuditLogRepository auditLog, JsonMapper jsonMapper, Clock clock) {
        this.auditLog = auditLog;
        // Keeps amounts exact: 100.50 must not become 100.5
        this.messageReader = jsonMapper
                .readerFor(Message.class)
                .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .without(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES);
        this.clock = clock;
    }

    @KafkaListener(topics = "${audit.kafka.topic}")
    public void record(String value) {
        Message message = messageReader.readValue(value);
        boolean added = auditLog.insertIfAbsent(new AuditEntry(
                message.eventId(),
                message.eventType(),
                message.aggregateType(),
                message.aggregateId(),
                message.payload().toString(),
                message.occurredAt(),
                clock.instant()));
        if (!added) {
            log.info("Duplicate event ignored: eventId={}", message.eventId());
        }
    }
}
