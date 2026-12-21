package com.virtualcard.card.domain;

import com.virtualcard.common.domain.ConflictException;

public class InvalidStatusTransitionException extends ConflictException {

    public InvalidStatusTransitionException(CardStatus from, CardStatus to) {
        super(
                "invalid-status-transition",
                "Invalid status transition",
                "Card status cannot change from " + from + " to " + to);
    }
}
