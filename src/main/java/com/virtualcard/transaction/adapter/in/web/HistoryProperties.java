package com.virtualcard.transaction.adapter.in.web;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Paging of a card's transaction history.
 *
 * @param defaultPageSize used when the request names no size
 * @param maxPageSize the largest size a request may ask for
 */
@Validated
@ConfigurationProperties("virtual-card.history")
public record HistoryProperties(@Positive int defaultPageSize, @Positive int maxPageSize) {}
