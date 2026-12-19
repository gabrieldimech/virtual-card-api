package com.virtualcard.card.domain;

public class InvalidStatusTransitionException extends RuntimeException {

    public InvalidStatusTransitionException(CardStatus from, CardStatus to) {
        super("Card status cannot change from " + from + " to " + to);
    }
}
