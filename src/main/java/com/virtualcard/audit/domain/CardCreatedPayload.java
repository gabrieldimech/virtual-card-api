package com.virtualcard.audit.domain;

import java.math.BigDecimal;
import java.util.UUID;

/** Data of a {@code CardCreated} event. Other systems read it, so only add fields; never rename or remove them. */
public record CardCreatedPayload(UUID cardId, BigDecimal initialBalance, String currency, String cardType) {}
