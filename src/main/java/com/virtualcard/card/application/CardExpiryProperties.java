package com.virtualcard.card.application;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Period;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param validity how long a new card can be used; changing it does not affect existing cards
 * @param cron when the job that closes expired cards runs, or "-" for never
 * @param batchSize how many cards the job closes per transaction
 */
@Validated
@ConfigurationProperties("virtual-card.expiry")
public record CardExpiryProperties(@NotNull Period validity, @NotBlank String cron, @Positive int batchSize) {

    public CardExpiryProperties {
        if (validity != null && (validity.isNegative() || validity.isZero())) {
            throw new IllegalArgumentException("validity must be positive");
        }
    }
}
