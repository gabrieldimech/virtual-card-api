package com.virtualcard.card.domain;

import com.virtualcard.common.domain.NotFoundException;
import java.util.UUID;

public class CardNotFoundException extends NotFoundException {

    public CardNotFoundException(UUID cardId) {
        super("card-not-found", "Card not found", "Card " + cardId + " not found");
    }
}
