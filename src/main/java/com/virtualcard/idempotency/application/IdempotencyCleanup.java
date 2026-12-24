package com.virtualcard.idempotency.application;

import com.virtualcard.idempotency.application.port.out.IdempotencyStore;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Deletes idempotency keys once clients can no longer be expected to retry with them.
 *
 * <p>Safe to run on several instances at once: they skip each other's keys.
 */
@Service
public class IdempotencyCleanup {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyCleanup.class);

    private final IdempotencyStore store;
    private final TransactionTemplate transaction;
    private final IdempotencyProperties properties;
    private final Clock clock;

    public IdempotencyCleanup(
            IdempotencyStore store, TransactionTemplate transaction, IdempotencyProperties properties, Clock clock) {
        this.store = store;
        this.transaction = transaction;
        this.properties = properties;
        this.clock = clock;
    }

    /** Each batch has its own transaction, so locks are short and a failure keeps the batches already done. */
    @Scheduled(cron = "${virtual-card.idempotency.cleanup-cron}")
    public void deleteOldKeys() {
        Instant cutoff = clock.instant().minus(properties.retention());
        int total = 0;
        int deleted;
        do {
            deleted = transaction.execute(status -> store.deleteCreatedBefore(cutoff, properties.cleanupBatchSize()));
            total += deleted;
        } while (deleted == properties.cleanupBatchSize());

        if (total > 0) {
            log.info("Idempotency cleanup: deleted={}", total);
        }
    }
}
