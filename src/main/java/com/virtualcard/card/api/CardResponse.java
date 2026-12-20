package com.virtualcard.card.api;

import com.virtualcard.card.domain.Card;
import com.virtualcard.card.domain.CardStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

record CardResponse(
        UUID id,
        String cardholderName,
        BigDecimal balance,
        CardStatus status,
        Instant createdAt,
        Instant expiresAt) {

    static CardResponse from(Card card) {
        return new CardResponse(
                card.id(), card.cardholderName(), card.balance(), card.status(), card.createdAt(), card.expiresAt());
    }
}
