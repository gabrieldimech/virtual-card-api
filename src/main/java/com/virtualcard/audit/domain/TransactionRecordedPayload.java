package com.virtualcard.audit.domain;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Data of a {@code TransactionRecorded} event. Other systems read it, so only add fields; never rename or remove
 * them.
 *
 * @param declineReason null unless the status is DECLINED
 */
public record TransactionRecordedPayload(
        UUID transactionId,
        UUID cardId,
        String type,
        BigDecimal amount,
        String status,
        String declineReason,
        String currency) {}
