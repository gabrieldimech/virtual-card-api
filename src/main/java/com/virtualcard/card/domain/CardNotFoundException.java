package com.virtualcard.card.domain;

import java.util.UUID;

public class CardNotFoundException extends RuntimeException {

    public CardNotFoundException(UUID cardId) {
        super("Card " + cardId + " not found");
    }
}
