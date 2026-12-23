package com.virtualcard.card.application.port.out;

import com.virtualcard.card.domain.Card;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Where cards are kept. To change a card, read it with {@link #findByIdForUpdate}, let the domain decide, then
 * {@link #update} it in the same transaction. The lock is the concurrency guarantee of the service: a change decided
 * on a card read with {@link #findById} could be based on a state another transaction has already changed.
 */
public interface CardStore {

    void insert(Card card);

    Optional<Card> findById(UUID id);

    /**
     * Reads the card and locks it until the transaction ends. Another transaction that locks the same card waits, then
     * reads it as this one left it. Call it in a transaction.
     */
    Optional<Card> findByIdForUpdate(UUID id);

    /** Saves the card's balance, status and update time. Call it in the transaction that locked the card. */
    void update(Card card);

    /**
     * Closes up to {@code limit} cards that expired by {@code now} and are not CLOSED yet, skipping any that another
     * transaction holds, rather than waiting for them. Call it in a transaction.
     *
     * @return how many cards were closed
     */
    int closeExpired(Instant now, int limit);
}
