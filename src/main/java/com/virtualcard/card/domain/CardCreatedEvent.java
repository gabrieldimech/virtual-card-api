package com.virtualcard.card.domain;

import java.math.BigDecimal;
import java.util.UUID;

/** Published when a card is created. Leaves out the cardholder name, because listeners write it to the log. */
public record CardCreatedEvent(UUID cardId, BigDecimal initialBalance) {}
