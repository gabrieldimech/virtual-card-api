package com.virtualcard.audit.adapter.out.kafka;

import com.virtualcard.audit.application.AuditProperties;
import com.virtualcard.audit.application.port.out.OutboxStore;
import com.virtualcard.audit.domain.EventMessage;
import com.virtualcard.audit.domain.OutboxEvent;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.errors.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdminOperations;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends outbox events to Kafka, keyed by card id, and marks each as published once Kafka has acknowledged it.
 *
 * <p>Delivery is at least once: a crash after the acknowledgement but before the commit sends the event again.
 * Nothing here runs on a request thread, so while Kafka is down events only wait in the outbox.
 */
@Service
@ConditionalOnBooleanProperty("audit.kafka.enabled")
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

    /** @param failure why the last unpublished event of the batch failed, or null if all were published */
    private record Batch(int size, int published, Throwable failure) {}

    private final OutboxStore outbox;
    private final KafkaTemplate<String, String> kafka;
    private final KafkaAdminOperations admin;
    private final TransactionTemplate transaction;
    private final JsonMapper jsonMapper;
    private final AuditProperties.Kafka properties;
    private final Clock clock;

    // Only used by the scheduler, which never runs two polls at once
    private boolean topicsReady;
    private Duration backoff = Duration.ZERO;
    private Instant retryAt = Instant.MIN;

    public OutboxPublisher(
            OutboxStore outbox,
            KafkaTemplate<String, String> kafka,
            KafkaAdminOperations admin,
            TransactionTemplate transaction,
            JsonMapper jsonMapper,
            AuditProperties properties,
            Clock clock) {
        this.outbox = outbox;
        this.kafka = kafka;
        this.admin = admin;
        this.transaction = transaction;
        this.jsonMapper = jsonMapper;
        this.properties = properties.kafka();
        this.clock = clock;
    }

    /** Publishes until the outbox is empty. After a failure, does nothing until the backoff has passed. */
    @Scheduled(fixedDelayString = "${audit.kafka.poll-interval}")
    public void publishPending() {
        if (clock.instant().isBefore(retryAt)) {
            return;
        }
        try {
            createTopicsIfNeeded();
            Batch batch;
            do {
                batch = transaction.execute(status -> publishBatch());
            } while (batch.size() > 0 && batch.failure() == null);

            if (batch.failure() != null && batch.published() == 0) {
                backOff(batch.failure());
                return;
            }
            if (batch.failure() != null) {
                // Kafka works, so do not make the other events wait for the ones it refuses
                log.warn(
                        "Outbox events not published: count={} cause={}",
                        batch.size() - batch.published(),
                        describe(batch.failure()));
            }
            reportRecovery();
        } catch (RuntimeException e) {
            backOff(e);
        }
    }

    /**
     * Done here rather than at startup, so the application starts without Kafka. It also detects an outage before a
     * database transaction is opened.
     */
    private void createTopicsIfNeeded() {
        if (!topicsReady) {
            admin.createOrModifyTopics(topic(properties.topic()), topic(properties.deadLetterTopic()));
            topicsReady = true;
        }
    }

    private NewTopic topic(String name) {
        return TopicBuilder.name(name).partitions(properties.partitions()).build();
    }

    /** The rows stay locked until the commit, so no other instance sends them at the same time. */
    private Batch publishBatch() {
        List<OutboxEvent> events = outbox.lockNextBatch(properties.batchSize());
        Map<UUID, CompletableFuture<?>> sends = new LinkedHashMap<>();
        Throwable failure = null;
        for (OutboxEvent event : events) {
            try {
                sends.put(event.id(), send(event));
            } catch (RuntimeException e) {
                failure = e;
                if (NestedExceptionUtils.getMostSpecificCause(e) instanceof TimeoutException) {
                    // Kafka is unreachable. Each further send would block for max.block.ms too.
                    break;
                }
            }
        }

        List<UUID> acknowledged = new ArrayList<>();
        for (Map.Entry<UUID, CompletableFuture<?>> send : sends.entrySet()) {
            try {
                // Bounded by the producer's delivery.timeout.ms
                send.getValue().join();
                acknowledged.add(send.getKey());
            } catch (CompletionException e) {
                failure = e;
            }
        }
        outbox.markPublished(acknowledged, clock.instant());
        return new Batch(events.size(), acknowledged.size(), failure);
    }

    private CompletableFuture<?> send(OutboxEvent event) {
        String message = jsonMapper.writeValueAsString(EventMessage.of(event));
        return kafka.send(properties.topic(), event.aggregateId().toString(), message);
    }

    private void backOff(Throwable failure) {
        backoff = backoff.isZero() ? properties.initialBackoff() : backoff.multipliedBy(2);
        if (backoff.compareTo(properties.maxBackoff()) > 0) {
            backoff = properties.maxBackoff();
        }
        retryAt = clock.instant().plus(backoff);
        topicsReady = false;
        log.warn("Outbox publishing failed: retryIn={} cause={}", backoff, describe(failure));
    }

    private void reportRecovery() {
        if (!backoff.isZero()) {
            backoff = Duration.ZERO;
            log.info("Outbox publishing resumed");
        }
    }

    private static String describe(Throwable failure) {
        return NestedExceptionUtils.getMostSpecificCause(failure).toString();
    }
}
