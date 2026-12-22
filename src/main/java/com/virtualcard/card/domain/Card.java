package com.virtualcard.card.domain;

import com.virtualcard.common.domain.CurrencyCode;
import com.virtualcard.common.domain.Money;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * @param expiresAt the card cannot be used from this moment on. Null only for a replayed creation result that was
 *     stored before cards had an expiry date; every card in the database has one.
 */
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
        Objects.requireNonNull(cardholderName, "cardholderName must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");
        if (cardholderName.isBlank()) {
            throw new IllegalArgumentException("cardholderName must not be blank");
        }
        Objects.requireNonNull(balance, "balance must not be null");
        // A card stored before cards had a type, for example in an idempotency record, is a standard one
        type = type == null ? CardType.STANDARD : type;
        if (balance.isNegative()) {
            throw new IllegalArgumentException("balance must not be negative");
        }
    }

    /** The status the card has after an approved spend, as its type's rules decide: CLOSED for a single-use card. */
    public CardStatus statusAfterSpend() {
        return type.statusAfterSpend(status);
    }

    /** The card holds money in one currency, set when it is created. */
    public CurrencyCode currency() {
        return balance.currency();
    }

    public boolean isExpired(Instant now) {
        return expiresAt != null && !now.isBefore(expiresAt);
    }

    /**
     * Evaluates taking an amount from the card. An expired or inactive card is declined first, then a payment in
     * another currency, then anything the card type's rules decline, and only then are funds checked. Expiry comes
     * first, so the reason is the same before and after the expiry job closes the card.
     *
     * @throws IllegalArgumentException if the amount is not positive
     */
    public BalanceChange debit(Money amount, Instant now) {
        Money debit = amount.requirePositive();
        DeclineReason refused = refusal(debit, now);
        if (refused != null) {
            return new BalanceChange.Declined(refused);
        }
        Optional<DeclineReason> byType = type.declinesSpend(debit);
        if (byType.isPresent()) {
            return new BalanceChange.Declined(byType.get());
        }
        if (balance.isLessThan(debit)) {
            return new BalanceChange.Declined(DeclineReason.INSUFFICIENT_FUNDS);
        }
        return new BalanceChange.Approved(balance.minus(debit));
    }

    /**
     * Evaluates adding an amount to the card, declining it for the same reasons as a debit except funds, then for
     * anything the card type's rules decline, such as a top-up on a single-use card.
     *
     * @throws IllegalArgumentException if the amount is not positive
     */
    public BalanceChange credit(Money amount, Instant now) {
        Money credit = amount.requirePositive();
        DeclineReason refused = refusal(credit, now);
        if (refused != null) {
            return new BalanceChange.Declined(refused);
        }
        Optional<DeclineReason> byType = type.declinesTopUp(credit);
        if (byType.isPresent()) {
            return new BalanceChange.Declined(byType.get());
        }
        return new BalanceChange.Approved(balance.plus(credit));
    }

    /** @return why any payment of this amount is refused now, or null if it may go ahead */
    private DeclineReason refusal(Money amount, Instant now) {
        if (isExpired(now)) {
            return DeclineReason.CARD_EXPIRED;
        }
        if (status != CardStatus.ACTIVE) {
            return DeclineReason.CARD_NOT_ACTIVE;
        }
        if (!amount.isIn(currency())) {
            return DeclineReason.CURRENCY_MISMATCH;
        }
        return null;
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
        return new Card(id, cardholderName, type, balance, target, createdAt, now, expiresAt);
    }
}
