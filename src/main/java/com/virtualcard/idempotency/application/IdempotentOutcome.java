package com.virtualcard.idempotency.application;

import java.util.UUID;

/**
 * What an idempotent action produced.
 *
 * @param result returned to the caller, and again on every replay
 * @param responseStatus the HTTP status that represents the result
 * @param resourceId the card or transaction the action created
 */
public record IdempotentOutcome<T>(T result, int responseStatus, UUID resourceId) {}
