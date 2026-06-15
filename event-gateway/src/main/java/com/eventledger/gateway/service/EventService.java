package com.eventledger.gateway.service;

import com.eventledger.gateway.dto.EventRequest;
import com.eventledger.gateway.dto.EventResponse;
import com.eventledger.gateway.entity.Event;
import com.eventledger.gateway.kafka.TransactionEvent;
import com.eventledger.gateway.kafka.TransactionEventPublisher;
import com.eventledger.gateway.repository.EventRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

@Service
public class EventService {

    private static final Logger log = LoggerFactory.getLogger(EventService.class);
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final EventRepository repo;
    private final ObjectMapper mapper;
    private final com.eventledger.gateway.client.AccountServiceClient accountClient;
    private final TransactionEventPublisher eventPublisher;
    private final Counter newEventCounter;
    private final Counter duplicateEventCounter;

    public EventService(EventRepository repo, ObjectMapper mapper,
                        com.eventledger.gateway.client.AccountServiceClient accountClient,
                        TransactionEventPublisher eventPublisher,
                        MeterRegistry meterRegistry) {
        this.repo = repo;
        this.mapper = mapper;
        this.accountClient = accountClient;
        this.eventPublisher = eventPublisher;
        this.newEventCounter = Counter.builder("events.submitted")
                .tag("outcome", "new")
                .description("Number of new (non-duplicate) events accepted")
                .register(meterRegistry);
        this.duplicateEventCounter = Counter.builder("events.submitted")
                .tag("outcome", "duplicate")
                .description("Number of duplicate events received (idempotent re-submissions)")
                .register(meterRegistry);
    }

    /**
     * Returns (savedEvent, isDuplicate). Callers use isDuplicate to decide HTTP status.
     */
    @Transactional
    public Map.Entry<EventResponse, Boolean> submitEvent(EventRequest req, String traceId) {
        Optional<Event> existing = repo.findByEventId(req.eventId());
        if (existing.isPresent()) {
            duplicateEventCounter.increment();
            log.info("Duplicate event eventId={} traceId={}", req.eventId(), traceId);
            return Map.entry(toResponse(existing.get()), true);
        }

        Event e = new Event();
        e.setEventId(req.eventId());
        e.setAccountId(req.accountId());
        e.setType(req.type());
        e.setAmount(req.amount());
        e.setCurrency(req.currency());
        e.setEventTs(Instant.parse(req.eventTimestamp()));
        e.setReceivedAt(Instant.now());
        if (req.metadata() != null) {
            try {
                e.setMetadata(mapper.writeValueAsString(req.metadata()));
            } catch (JsonProcessingException ex) {
                log.warn("Could not serialize metadata eventId={}", req.eventId());
            }
        }

        Event saved = repo.save(e);
        newEventCounter.increment();
        log.info("Event stored eventId={} accountId={} type={} amount={} traceId={}",
                req.eventId(), req.accountId(), req.type(), req.amount(), traceId);

        // Publish to Kafka audit bus (fire-and-forget, never blocks the HTTP response)
        eventPublisher.publish(new TransactionEvent(
                req.eventId(), req.accountId(), req.type(),
                req.amount(), req.currency(), req.eventTimestamp(), traceId));

        // Forward to Account Service — throws ResponseStatusException on failure
        accountClient.applyTransaction(req, traceId);

        return Map.entry(toResponse(saved), false);
    }

    @Transactional(readOnly = true)
    public EventResponse getEvent(String eventId, String traceId) {
        return repo.findByEventId(eventId)
                .map(this::toResponse)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Event not found: " + eventId));
    }

    @Transactional(readOnly = true)
    public Page<EventResponse> listEvents(String accountId, int page, int size, String traceId) {
        Page<EventResponse> result = repo
                .findByAccountIdOrderByEventTsAsc(accountId, PageRequest.of(page, size))
                .map(this::toResponse);
        log.info("Events listed accountId={} page={} size={} total={} traceId={}",
                accountId, page, size, result.getTotalElements(), traceId);
        return result;
    }

    private EventResponse toResponse(Event e) {
        Map<String, Object> meta = null;
        if (e.getMetadata() != null) {
            try {
                meta = mapper.readValue(e.getMetadata(), MAP_TYPE);
            } catch (JsonProcessingException ex) {
                log.warn("Could not deserialize metadata eventId={}", e.getEventId());
            }
        }
        return new EventResponse(
                e.getEventId(), e.getAccountId(), e.getType(),
                e.getAmount(), e.getCurrency(), e.getEventTs(),
                meta, e.getReceivedAt(), e.getStatus()
        );
    }
}
