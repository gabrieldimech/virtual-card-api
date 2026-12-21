package com.virtualcard.common.domain;

/**
 * The currencies a card can hold, as ISO 4217 codes. All have two decimal places, which the amount columns and
 * {@link Money} assume; a currency with zero or three, such as JPY or BHD, would need both changed first.
 *
 * <p>Adding one here also needs it in the CHECK constraints of the {@code card} and {@code card_transaction}
 * tables.
 */
public enum CurrencyCode {
    EUR,
    USD,
    GBP
}
