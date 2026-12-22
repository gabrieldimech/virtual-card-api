package com.virtualcard.common.adapter.in.web;

import org.springframework.core.Ordered;

/** The order in which this application's servlet filters run, first to last. */
public final class FilterOrder {

    /** First, so every log line and response has a request id. */
    public static final int REQUEST_ID = Ordered.HIGHEST_PRECEDENCE;

    // Spring Boot's HTTP metrics filter runs at HIGHEST_PRECEDENCE + 1, so refused requests are counted too

    public static final int RATE_LIMIT = Ordered.HIGHEST_PRECEDENCE + 10;

    public static final int REQUEST_SIZE = RATE_LIMIT + 1;

    private FilterOrder() {}
}
