package com.eventledger.gateway.kafka;

import java.math.BigDecimal;

/**
 * Immutable event published to the {@value KafkaConfig#TOPIC} Kafka topic
 * after the gateway has durably stored a new event. Used as an audit log and
 * as the source of truth for downstream consumers (analytics, notifications).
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
