package com.virtualcard.audit.application;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("audit")
public record AuditProperties(@NotNull @Valid Outbox outbox, @NotNull @Valid Kafka kafka) {

    /**
     * @param retention how long published events are kept
     * @param cleanupCron when older ones are deleted
     */
    public record Outbox(@NotNull Duration retention, @NotBlank String cleanupCron) {}

    /**
     * @param enabled whether events are published and consumed; if not, they stay in the outbox
     * @param deadLetterTopic receives messages the audit consumer cannot process
     * @param partitions used if the topics have to be created
     * @param initialBackoff wait after the publisher's first failed attempt, doubled after each further one
     * @param consumerRetry how the audit consumer retries a message before moving it to the dead-letter topic
     */
    public record Kafka(
            boolean enabled,
            @NotBlank String topic,
            @NotBlank String deadLetterTopic,
            @Positive int partitions,
            @NotNull Duration pollInterval,
            @Positive int batchSize,
            @NotNull Duration initialBackoff,
            @NotNull Duration maxBackoff,
            @NotNull @Valid ConsumerRetry consumerRetry) {}

    /**
     * @param initialBackoff wait after the first failed attempt, doubled after each further one
     * @param maxBackoff longest wait between attempts
     * @param maxAttempts attempts before the message is moved to the dead-letter topic
     */
    public record ConsumerRetry(@NotNull Duration initialBackoff, @NotNull Duration maxBackoff, @Positive int maxAttempts) {}
}
