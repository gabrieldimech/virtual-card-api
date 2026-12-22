package com.virtualcard.audit.application.port.out;

import com.virtualcard.audit.domain.AuditEntry;

/** The audit log, with one entry per event. */
public interface AuditLogStore {

    /**
     * Adds the entry unless its event is already in the log, so an event delivered twice is stored once.
     *
     * @return whether it was added
     */
    boolean insertIfAbsent(AuditEntry entry);
}
