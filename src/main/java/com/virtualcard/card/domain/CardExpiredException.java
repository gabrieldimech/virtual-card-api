package com.virtualcard.card.domain;

import com.virtualcard.common.domain.ConflictException;

public class CardExpiredException extends ConflictException {

    public CardExpiredException() {
        super("card-expired", "Card expired", "An expired card cannot be made active");
    }
}
