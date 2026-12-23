package com.virtualcard.audit.adapter.in.kafka;

import com.virtualcard.audit.application.AuditRecorder;
import com.virtualcard.audit.domain.AuditEntry;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Inbound adapter: reads card events from Kafka and hands them to {@link AuditRecorder}. Kafka may deliver an event
 * more than once, and the recorder keeps one entry per event id. {@link KafkaConsumerConfiguration} decides what
 * happens to a message that fails.
 */
@Service
@ConditionalOnBooleanProperty("audit.kafka.enabled")
public class AuditConsumer {

    /**
     * What this consumer needs from an {@link com.virtualcard.audit.adapter.out.kafka.EventMessage}. Separate from that class,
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

    private final AuditRecorder auditRecorder;
    private final ObjectReader messageReader;
    private final Clock clock;

    public AuditConsumer(AuditRecorder auditRecorder, JsonMapper jsonMapper, Clock clock) {
        this.auditRecorder = auditRecorder;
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
        auditRecorder.record(new AuditEntry(
                message.eventId(),
                message.eventType(),
                message.aggregateType(),
                message.aggregateId(),
                message.payload().toString(),
                message.occurredAt(),
                clock.instant()));
    }
}
