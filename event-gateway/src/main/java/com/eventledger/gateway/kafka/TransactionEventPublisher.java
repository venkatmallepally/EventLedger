package com.eventledger.gateway.kafka;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/**
 * Fire-and-forget publisher that writes a {@link TransactionEvent} to the
 * {@value KafkaConfig#TOPIC} Kafka topic, keyed by {@code accountId} so that
 * all events for the same account land on the same partition (ordering preserved).
 *
 * Failures are logged but never propagate to the caller — Kafka is an audit
 * bus, not in the critical path for the HTTP response.
 */
@Component
public class TransactionEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(TransactionEventPublisher.class);

    private final KafkaTemplate<String, TransactionEvent> kafkaTemplate;

    public TransactionEventPublisher(KafkaTemplate<String, TransactionEvent> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    public void publish(TransactionEvent event) {
        kafkaTemplate.send(KafkaConfig.TOPIC, event.accountId(), event)
                .whenComplete((result, ex) -> {
                    if (ex != null) {
                        log.error("Kafka publish failed eventId={} error={}", event.eventId(), ex.getMessage());
                    } else {
                        log.info("Kafka published eventId={} partition={} offset={}",
                                event.eventId(),
                                result.getRecordMetadata().partition(),
                                result.getRecordMetadata().offset());
                    }
                });
    }
}
