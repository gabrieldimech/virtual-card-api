package com.virtualcard.audit.application;

import com.virtualcard.audit.application.port.out.AuditLogStore;
import com.virtualcard.audit.domain.AuditEntry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Records an event in the audit log once, however many times it is delivered. */
@Service
public class AuditRecorder {

    private static final Logger log = LoggerFactory.getLogger(AuditRecorder.class);

    private final AuditLogStore auditLog;

    public AuditRecorder(AuditLogStore auditLog) {
        this.auditLog = auditLog;
    }

    public void record(AuditEntry entry) {
        if (!auditLog.insertIfAbsent(entry)) {
            log.info("Duplicate event ignored: eventId={}", entry.eventId());
        }
    }
}
