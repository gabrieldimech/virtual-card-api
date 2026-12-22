package com.virtualcard.audit.application.port.out;

import com.virtualcard.audit.domain.OutboxEvent;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Events waiting to be published, written in the same transaction as the change they describe. */
public interface OutboxStore {

    /** Adds the event as unpublished, in the current transaction. */
    void insert(OutboxEvent event);

    /**
     * Locks the next events to publish until the surrounding transaction ends, skipping those another instance has
     * locked. Returns at most one event per aggregate, its oldest unpublished one, so a later event is never sent
     * before an earlier one.
     */
    List<OutboxEvent> lockNextBatch(int limit);

    void markPublished(Collection<UUID> ids, Instant publishedAt);

    /** @return how many published events were deleted */
    int deletePublishedBefore(Instant cutoff);
}
