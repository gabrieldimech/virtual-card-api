package com.virtualcard.card.domain;

import com.virtualcard.common.domain.CurrencyCode;
import com.virtualcard.common.domain.Money;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** @param expiresAt the card cannot be used from this moment on */
public record Card(
        UUID id,
        String cardholderName,
        CardType type,
        Money balance,
        CardStatus status,
        Instant createdAt,
        Instant updatedAt,
        Instant expiresAt) {

    public Card {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(type, "type must not be null");
        Objects.requireNonNull(cardholderName, "cardholderName must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");
        Objects.requireNonNull(expiresAt, "expiresAt must not be null");
        if (cardholderName.isBlank()) {
            throw new IllegalArgumentException("cardholderName must not be blank");
        }
        Objects.requireNonNull(balance, "balance must not be null");
        if (balance.isNegative()) {
            throw new IllegalArgumentException("balance must not be negative");
        }
    }

    /** The card holds money in one currency, set when it is created. */
    public CurrencyCode currency() {
        return balance.currency();
    }

    public boolean isExpired(Instant now) {
        return !now.isBefore(expiresAt);
    }

    /**
     * Evaluates taking an amount from the card. An expired or inactive card is declined first, then a payment in
     * another currency, then anything the card type's rules decline, and only then are funds checked. Expiry comes
     * first, so the reason is the same before and after the expiry job closes the card.
     *
     * <p>Call it on a card read with its lock held, so the result is still true when it is saved.
     *
     * @throws IllegalArgumentException if the amount is not positive
     */
    public BalanceChange debit(Money amount, Instant now) {
        Money debit = amount.requirePositive();
        return decide(
                refusal(debit, now)
                        .or(() -> type.declinesSpend(this, debit))
                        .or(() -> balance.isLessThan(debit)
                                ? Optional.of(DeclineReason.INSUFFICIENT_FUNDS)
                                : Optional.empty()),
                () -> changed(balance.minus(debit), type.statusAfterSpend(status), now));
    }

    /**
     * Evaluates adding an amount to the card, declining it for the same reasons as a debit except funds, then for
     * anything the card type's rules decline, such as a top-up on a single-use card.
     *
     * @throws IllegalArgumentException if the amount is not positive
     */
    public BalanceChange credit(Money amount, Instant now) {
        Money credit = amount.requirePositive();
        return decide(
                refusal(credit, now).or(() -> type.declinesTopUp(this, credit)),
                () -> changed(balance.plus(credit), status, now));
    }

    /**
     * Returns the card in the target status. Asking for the current status changes nothing.
     *
     * @throws InvalidStatusTransitionException if the transition is not allowed
     */
    public Card changeStatus(CardStatus target, Instant now) {
        Objects.requireNonNull(target, "target must not be null");
        if (target == status) {
            return this;
        }
        if (!status.canTransitionTo(target)) {
            throw new InvalidStatusTransitionException(status, target);
        }
        return changed(balance, target, now);
    }

    private static BalanceChange decide(Optional<DeclineReason> declined, Supplier<Card> approved) {
        return declined.<BalanceChange>map(BalanceChange.Declined::new)
                .orElseGet(() -> new BalanceChange.Approved(approved.get()));
    }

    /** Why any payment of this amount is refused now, whatever the card's type. */
    private Optional<DeclineReason> refusal(Money amount, Instant now) {
        if (isExpired(now)) {
            return Optional.of(DeclineReason.CARD_EXPIRED);
        }
        if (status != CardStatus.ACTIVE) {
            return Optional.of(DeclineReason.CARD_NOT_ACTIVE);
        }
        if (!amount.isIn(currency())) {
            return Optional.of(DeclineReason.CURRENCY_MISMATCH);
        }
        return Optional.empty();
    }

    private Card changed(Money newBalance, CardStatus newStatus, Instant now) {
        return new Card(id, cardholderName, type, newBalance, newStatus, createdAt, now, expiresAt);
    }
}
