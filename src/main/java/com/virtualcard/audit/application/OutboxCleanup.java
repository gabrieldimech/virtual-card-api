package com.virtualcard.audit.application;

import com.virtualcard.audit.application.port.out.OutboxStore;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Deletes events that were published long enough ago. Unpublished events are kept, however old. */
@Service
public class OutboxCleanup {

    private static final Logger log = LoggerFactory.getLogger(OutboxCleanup.class);

    private final OutboxStore outbox;
    private final AuditProperties properties;
    private final Clock clock;

    public OutboxCleanup(OutboxStore outbox, AuditProperties properties, Clock clock) {
        this.outbox = outbox;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(cron = "${audit.outbox.cleanup-cron}")
    public void deleteOldEvents() {
        int deleted = outbox.deletePublishedBefore(
                clock.instant().minus(properties.outbox().retention()));
        log.info("Outbox cleanup: deleted={}", deleted);
    }
}
