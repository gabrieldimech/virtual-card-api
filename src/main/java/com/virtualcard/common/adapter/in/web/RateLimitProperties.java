package com.virtualcard.common.adapter.in.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param perClient limit for one client: its API key, or its IP address if it sends none
 * @param perIp limit for all API keys used from one IP address. Nothing checks API keys, so without it a client
 *     could avoid its limit by sending a new key each time.
 * @param maxTracked how many clients and addresses are remembered, which bounds the memory used
 */
@Validated
@ConfigurationProperties("virtual-card.rate-limit")
public record RateLimitProperties(
        @NotNull @Valid Limit perClient, @NotNull @Valid Limit perIp, @Positive long maxTracked) {

    /**
     * @param burst how many requests are accepted at once
     * @param requests how many are accepted per period after that
     */
    public record Limit(@Positive long burst, @Positive long requests, @NotNull Duration period) {

        /** After this long without requests, a client is back at its full burst and can be forgotten. */
        Duration timeToRefill() {
            return period.multipliedBy(burst).dividedBy(requests);
        }
    }
}
