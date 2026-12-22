package com.virtualcard.card.application.port.out;

import com.virtualcard.card.domain.Card;
import com.virtualcard.card.domain.CardStatus;
import com.virtualcard.common.domain.Money;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Where cards are kept. The {@code ...IfAllowed} methods are the concurrency guarantee of the service: each must
 * check its conditions and make its change as one atomic step, so that concurrent payments on one card cannot both
 * pass a check that only one of them should. An implementation that reads and then writes separately is wrong.
 */
public interface CardStore {

    void insert(Card card);

    Optional<Card> findById(UUID id);

    /**
     * Atomically takes the amount from the card if it is ACTIVE, not expired at {@code now}, in the amount's currency,
     * not refused by its type's rules and has enough funds. In the same step, sets the status its type's rules give
     * after a spend, so a single-use card is closed by its own spend.
     *
     * @return the new balance, or empty if the card is missing or any condition fails; nothing is changed then
     */
    Optional<Money> debitIfAllowed(UUID id, Money amount, Instant now);

    /**
     * Atomically adds the amount to the card if it is ACTIVE, not expired at {@code now}, in the amount's currency and
     * not refused by its type's rules.
     *
     * @return the new balance, or empty if the card is missing or any condition fails; nothing is changed then
     */
    Optional<Money> creditIfAllowed(UUID id, Money amount, Instant now);

    /**
     * Atomically moves the card to the target status if {@link CardStatus#canTransitionTo} allows it from its current
     * status. A card already in the target status is returned unchanged.
     *
     * @return the card as it is now, or empty if it is missing or the transition is not allowed
     */
    Optional<Card> changeStatusIfAllowed(UUID id, CardStatus target);

    /**
     * Closes up to {@code limit} cards that expired by {@code now} and are not CLOSED yet, skipping any that another
     * transaction holds, rather than waiting for them. Call it in a transaction.
     *
     * @return how many cards were closed
     */
    int closeExpired(Instant now, int limit);
}
