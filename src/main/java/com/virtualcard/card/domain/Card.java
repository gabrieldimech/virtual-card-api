package com.virtualcard.card.domain;

import com.virtualcard.common.domain.CurrencyCode;
import com.virtualcard.common.domain.Money;
import java.time.Instant;
import java.time.Period;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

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

    /** Creates a new ACTIVE card that expires once the validity period, counted in UTC, has passed. */
    public static Card issue(
            String cardholderName, CardType type, Money initialBalance, Period validity, Instant now) {
        Instant expiresAt = now.atOffset(ZoneOffset.UTC).plus(validity).toInstant();
        return new Card(
                UUID.randomUUID(), cardholderName, type, initialBalance, CardStatus.ACTIVE, now, now, expiresAt);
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
        amount.requirePositive();
        Optional<DeclineReason> refusal = refusal(amount, now).or(() -> type.declinesSpend(this, amount));
        if (refusal.isPresent()) {
            return new BalanceChange.Declined(refusal.get());
        }
        if (balance.isLessThan(amount)) {
            return new BalanceChange.Declined(DeclineReason.INSUFFICIENT_FUNDS);
        }
        return new BalanceChange.Approved(changed(balance.minus(amount), type.statusAfterSpend(status), now));
    }

    /**
     * Evaluates adding an amount to the card, declining it for the same reasons as a debit except funds, then for
     * anything the card type's rules decline, such as a top-up on a single-use card.
     *
     * @throws IllegalArgumentException if the amount is not positive
     */
    public BalanceChange credit(Money amount, Instant now) {
        amount.requirePositive();
        Optional<DeclineReason> refusal = refusal(amount, now).or(() -> type.declinesTopUp(this, amount));
        if (refusal.isPresent()) {
            return new BalanceChange.Declined(refusal.get());
        }
        return new BalanceChange.Approved(changed(balance.plus(amount), status, now));
    }

    /**
     * Returns the card in the target status. Asking for the current status changes nothing.
     *
     * @throws InvalidStatusTransitionException if the transition is not allowed
     * @throws CardExpiredException if an expired card would become ACTIVE
     */
    public Card changeStatus(CardStatus target, Instant now) {
        Objects.requireNonNull(target, "target must not be null");
        if (target == status) {
            return this;
        }
        if (!status.canTransitionTo(target)) {
            throw new InvalidStatusTransitionException(status, target);
        }
        if (target == CardStatus.ACTIVE && isExpired(now)) {
            throw new CardExpiredException();
        }
        return changed(balance, target, now);
    }

    /** Leaves out the cardholder's name, so logging a card never exposes it. */
    @Override
    public String toString() {
        return "Card[id=" + id + ", type=" + type + ", balance=" + balance + ", status=" + status + ", createdAt="
                + createdAt + ", updatedAt=" + updatedAt + ", expiresAt=" + expiresAt + "]";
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
