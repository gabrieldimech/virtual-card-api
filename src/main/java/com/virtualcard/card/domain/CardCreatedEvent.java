package com.virtualcard.card.domain;

import com.virtualcard.common.domain.Money;
import java.time.Instant;
import java.util.UUID;

/**
 * Published inside the transaction that creates the card. The ledger records the initial balance from it, and the
 * audit outbox and metrics react to it. Leaves out the cardholder name, because listeners write it to the log.
 */
public record CardCreatedEvent(UUID cardId, CardType type, Money initialBalance, Instant createdAt) {}
