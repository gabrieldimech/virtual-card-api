package com.virtualcard.card.domain;

import com.virtualcard.common.domain.MoneyUtil;
import com.virtualcard.transaction.domain.DeclineReason;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * @param expiresAt the card cannot be used from this moment on. Null only for a replayed creation result that was
 *     stored before cards had an expiry date; every card in the database has one.
 */
public record Card(
        UUID id,
        String cardholderName,
        BigDecimal balance,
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
        balance = MoneyUtil.normalise(balance);
        if (balance.signum() < 0) {
            throw new IllegalArgumentException("balance must not be negative");
        }
    }

    public boolean isExpired(Instant now) {
        return expiresAt != null && !now.isBefore(expiresAt);
    }

    /**
     * Evaluates taking an amount from the card. An expired or inactive card is declined before funds are checked.
     * Expiry comes first, so the reason is the same before and after the expiry job closes the card.
     *
     * @throws IllegalArgumentException if the amount is not a valid positive amount
     */
    public BalanceChange debit(BigDecimal amount, Instant now) {
        BigDecimal debit = MoneyUtil.requirePositive(amount);
        if (isExpired(now)) {
            return new BalanceChange.Declined(DeclineReason.CARD_EXPIRED);
        }
        if (status != CardStatus.ACTIVE) {
            return new BalanceChange.Declined(DeclineReason.CARD_NOT_ACTIVE);
        }
        if (balance.compareTo(debit) < 0) {
            return new BalanceChange.Declined(DeclineReason.INSUFFICIENT_FUNDS);
        }
        return new BalanceChange.Approved(balance.subtract(debit));
    }

    /**
     * Evaluates adding an amount to the card.
     *
     * @throws IllegalArgumentException if the amount is not a valid positive amount
     */
    public BalanceChange credit(BigDecimal amount, Instant now) {
        BigDecimal credit = MoneyUtil.requirePositive(amount);
        if (isExpired(now)) {
            return new BalanceChange.Declined(DeclineReason.CARD_EXPIRED);
        }
        if (status != CardStatus.ACTIVE) {
            return new BalanceChange.Declined(DeclineReason.CARD_NOT_ACTIVE);
        }
        return new BalanceChange.Approved(balance.add(credit));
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
        return new Card(id, cardholderName, balance, target, createdAt, now, expiresAt);
    }
}
