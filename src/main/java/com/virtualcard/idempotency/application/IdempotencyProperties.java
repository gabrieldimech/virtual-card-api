package com.virtualcard.idempotency.application;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param retention how long a key is remembered, at least an hour; a request repeated after that is processed as a
 *     new one
 * @param cleanupCron when older keys are deleted, or "-" for never
 * @param cleanupBatchSize how many keys are deleted per transaction
 */
@Validated
@ConfigurationProperties("virtual-card.idempotency")
public record IdempotencyProperties(
        @NotNull Duration retention, @NotBlank String cleanupCron, @Positive int cleanupBatchSize) {

    private static final Duration MIN_RETENTION = Duration.ofHours(1);

    /** The minimum also catches a missing unit: Spring reads a plain 24 as 24 milliseconds. */
    public IdempotencyProperties {
        if (retention != null && retention.compareTo(MIN_RETENTION) < 0) {
            throw new IllegalArgumentException("retention must be at least " + MIN_RETENTION + " but is " + retention);
        }
    }
}
