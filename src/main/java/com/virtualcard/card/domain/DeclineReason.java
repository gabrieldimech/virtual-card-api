package com.virtualcard.card.domain;

/** Why a payment was declined. The card's own rules decide this, so it belongs to the card. */
public enum DeclineReason {
    INSUFFICIENT_FUNDS,
    CARD_NOT_ACTIVE,
    CARD_EXPIRED,
    /** The payment is in another currency than the card. There are no exchange rates. */
    CURRENCY_MISMATCH
}
