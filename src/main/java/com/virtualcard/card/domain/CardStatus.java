package com.virtualcard.card.domain;

public enum CardStatus {
    ACTIVE,
    BLOCKED,
    CLOSED;

    /** Whether a card may move from this status to a different one. CLOSED is final. */
    public boolean canTransitionTo(CardStatus target) {
        return switch (this) {
            case ACTIVE -> target == BLOCKED || target == CLOSED;
            case BLOCKED -> target == ACTIVE || target == CLOSED;
            case CLOSED -> false;
        };
    }
}
