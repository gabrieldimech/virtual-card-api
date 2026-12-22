package com.virtualcard.card.domain;

import com.virtualcard.common.domain.Money;
import java.util.Optional;

/**
 * One rule a card type adds to the checks every card has: active, not expired, same currency and, for a spend,
 * enough funds. A type is a list of rules, so a rule is written once and any type can use it.
 *
 * <p>Each rule overrides only the hooks it needs. A hook sees the payment, never the card, so the card store adapter
 * can work out in advance which types a payment is refused for, and put that into its conditional UPDATE. The
 * check and the balance change stay one statement, and the SQL cannot drift from the Java.
 *
 * <p>A rule that needs data stored for each card, such as a merchant lock, does not fit this interface: it needs a
 * column, and its own condition in the UPDATE.
 */
public sealed interface CardRule permits CardRule.NoTopUps, CardRule.ClosesAfterSpend {

    /** @return why this rule declines a spend of this amount, or empty if it allows it */
    default Optional<DeclineReason> declinesSpend(Money amount) {
        return Optional.empty();
    }

    /** @return why this rule declines a top-up of this amount, or empty if it allows it */
    default Optional<DeclineReason> declinesTopUp(Money amount) {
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
        public Optional<DeclineReason> declinesTopUp(Money amount) {
            return Optional.of(DeclineReason.TOP_UP_NOT_ALLOWED);
        }

        @Override
        public boolean requiresInitialBalance() {
            return true;
        }
    }

    /** An approved spend also closes the card, in the same statement as the balance change. */
    record ClosesAfterSpend() implements CardRule {

        @Override
        public CardStatus statusAfterSpend(CardStatus current) {
            return CardStatus.CLOSED;
        }
    }
}
