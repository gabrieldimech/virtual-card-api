package com.virtualcard.card.service;

import com.virtualcard.card.persistence.CardRepository;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Closes expired cards. Payments check the expiry date themselves, so an expired card is already unusable before
 * this runs.
 *
 * <p>Safe to run on several instances at once: they skip each other's cards.
 */
@Service
public class CardExpiryJob {

    private static final Logger log = LoggerFactory.getLogger(CardExpiryJob.class);

    private final CardRepository cards;
    private final TransactionTemplate transaction;
    private final CardExpiryProperties properties;
    private final Clock clock;

    public CardExpiryJob(
            CardRepository cards, TransactionTemplate transaction, CardExpiryProperties properties, Clock clock) {
        this.cards = cards;
        this.transaction = transaction;
        this.properties = properties;
        this.clock = clock;
    }

    /** Each batch has its own transaction, so locks are short and a failure keeps the batches already done. */
    @Scheduled(cron = "${virtual-card.expiry.cron}")
    public void closeExpiredCards() {
        Instant now = clock.instant();
        int total = 0;
        int closed;
        do {
            closed = transaction.execute(status -> cards.closeExpired(now, properties.batchSize()));
            total += closed;
        } while (closed == properties.batchSize());

        if (total > 0) {
            log.info("Expired cards closed: count={}", total);
        }
    }
}
