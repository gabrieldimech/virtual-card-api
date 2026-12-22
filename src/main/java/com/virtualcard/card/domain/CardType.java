package com.virtualcard.card.domain;

import com.virtualcard.common.domain.Money;
import java.util.List;
import java.util.Optional;

/**
 * The product a card is issued as: a name for a set of {@link CardRule}s. Payment code asks the type what its
 * rules allow and never checks for a specific type.
 *
 * <p>To add a type made of existing rules: add a constant listing them, and allow its name in the
 * {@code ck_card_type} constraint in a new migration. A new rule is a new {@link CardRule}, usable by any type.
 */
public enum CardType {

    /** Any number of spends and top-ups until it expires or is closed. */
    STANDARD(),

    /**
     * Funded once when it is created, for example for one online purchase. Cannot be topped up, and closes with its
     * first approved spend. Whatever that spend leaves stays on the closed card.
     */
    SINGLE_USE(new CardRule.NoTopUps(), new CardRule.ClosesAfterSpend());

    private final List<CardRule> rules;

    CardType(CardRule... rules) {
        this.rules = List.of(rules);
    }

    public List<CardRule> rules() {
        return rules;
    }

    /** @return the first reason one of the type's rules declines this spend, or empty if they all allow it */
    public Optional<DeclineReason> declinesSpend(Money amount) {
        return rules.stream().flatMap(rule -> rule.declinesSpend(amount).stream()).findFirst();
    }

    /** @return the first reason one of the type's rules declines this top-up, or empty if they all allow it */
    public Optional<DeclineReason> declinesTopUp(Money amount) {
        return rules.stream().flatMap(rule -> rule.declinesTopUp(amount).stream()).findFirst();
    }

    /** @return the status a card in the given status has after an approved spend, applying each rule in turn */
    public CardStatus statusAfterSpend(CardStatus current) {
        CardStatus status = current;
        for (CardRule rule : rules) {
            status = rule.statusAfterSpend(status);
        }
        return status;
    }

    public boolean requiresInitialBalance() {
        return rules.stream().anyMatch(CardRule::requiresInitialBalance);
    }
}
