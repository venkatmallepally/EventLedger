package com.eventledger.account.kafka;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Consumes every event published by the Event Gateway as a durable audit log.
 *
 * Current behaviour: structured log entry per event (visible in JSON log stream
 * and any log aggregation pipeline). Extend this class to drive downstream
 * workflows — notifications, analytics, replay into a read-model, etc.
 */
@Component
public class TransactionEventConsumer {

    private static final Logger log = LoggerFactory.getLogger(TransactionEventConsumer.class);

    @KafkaListener(topics = "transaction-events", groupId = "account-service-audit")
    public void consume(ConsumerRecord<String, TransactionEvent> record) {
        TransactionEvent event = record.value();
        log.info("Kafka audit eventId={} accountId={} type={} amount={} currency={} partition={} offset={} traceId={}",
                event.eventId(), event.accountId(), event.type(), event.amount(),
                event.currency(), record.partition(), record.offset(), event.traceId());
    }
}
