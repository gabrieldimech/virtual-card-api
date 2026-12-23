package com.virtualcard.card.domain;

import com.virtualcard.common.domain.Money;
import java.util.Optional;

/**
 * One rule a card type adds to the checks every card has: active, not expired, same currency and, for a spend,
 * enough funds. A type is a list of rules, so a rule is written once and any type can use it.
 *
 * <p>Each rule overrides only the hooks it needs. The hooks see the card as it is read with its lock held, so a rule
 * can depend on anything stored on the card. A rule that needs new data per card, such as a merchant lock, adds a
 * field to {@link Card} and a column; a rule that needs history, such as a monthly limit, reads it through a port.
 */
public sealed interface CardRule permits CardRule.NoTopUps, CardRule.ClosesAfterSpend {

    /** @return why this rule declines this spend, or empty if it allows it */
    default Optional<DeclineReason> declinesSpend(Card card, Money amount) {
        return Optional.empty();
    }

    /** @return why this rule declines this top-up, or empty if it allows it */
    default Optional<DeclineReason> declinesTopUp(Card card, Money amount) {
        return Optional.empty();
    }

    /** @return the status an active card has after an approved spend */
    default CardStatus statusAfterSpend(CardStatus current) {
        return current;
    }

    /** Whether a card under this rule must be created with funds, because it could otherwise never be used. */
    default boolean requiresInitialBalance() {
        return false;
    }

    /** Top-ups are declined with {@link DeclineReason#TOP_UP_NOT_ALLOWED}, so the card is funded when created. */
    record NoTopUps() implements CardRule {

        @Override
        public Optional<DeclineReason> declinesTopUp(Card card, Money amount) {
            return Optional.of(DeclineReason.TOP_UP_NOT_ALLOWED);
        }

        @Override
        public boolean requiresInitialBalance() {
            return true;
        }
    }

    /** An approved spend also closes the card. */
    record ClosesAfterSpend() implements CardRule {

        @Override
        public CardStatus statusAfterSpend(CardStatus current) {
            return CardStatus.CLOSED;
        }
    }
}
