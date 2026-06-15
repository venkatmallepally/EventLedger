package com.eventledger.account.kafka;

import java.math.BigDecimal;

/**
 * Mirror of the gateway's TransactionEvent — same fields, own package.
 * Jackson deserializes the Kafka JSON payload into this record.
 * No shared-library coupling between services.
 */
public record TransactionEvent(
        String eventId,
        String accountId,
        String type,
        BigDecimal amount,
        String currency,
        String eventTimestamp,
        String traceId
) {}
