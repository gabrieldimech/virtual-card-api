package com.virtualcard.card.adapter.in.web;

import com.virtualcard.card.domain.Card;
import com.virtualcard.card.domain.CardStatus;
import com.virtualcard.card.domain.CardType;
import com.virtualcard.common.domain.CurrencyCode;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

record CardResponse(
        UUID id,
        String cardholderName,
        CardType type,
        BigDecimal balance,
        CurrencyCode currency,
        CardStatus status,
        Instant createdAt,
        Instant expiresAt) {

    static CardResponse from(Card card) {
        return new CardResponse(
                card.id(),
                card.cardholderName(),
                card.type(),
                card.balance().amount(),
                card.currency(),
                card.status(),
                card.createdAt(),
                card.expiresAt());
    }
}
