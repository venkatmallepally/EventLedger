package com.eventledger.gateway.controller;

import com.eventledger.gateway.dto.EventRequest;
import com.eventledger.gateway.dto.EventResponse;
import com.eventledger.gateway.service.EventService;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

import org.springframework.data.domain.Page;

@RestController
@RequestMapping("/events")
public class EventController {

    private static final Logger log = LoggerFactory.getLogger(EventController.class);

    private final EventService service;

    public EventController(EventService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<EventResponse> submitEvent(
            @Valid @RequestBody EventRequest request,
            @RequestHeader(value = "traceparent", defaultValue = "") String traceId) {
        try {
            Map.Entry<EventResponse, Boolean> result = service.submitEvent(request, traceId);
            HttpStatus status = result.getValue() ? HttpStatus.OK : HttpStatus.CREATED;
            return ResponseEntity.status(status).body(result.getKey());
        } catch (DataIntegrityViolationException ex) {
            // Two concurrent requests raced with the same event_id. The DB unique
            // constraint let exactly one through; this thread's transaction rolled back.
            // Fetch the winner's record and return it as a 200 duplicate — no Kafka
            // publish and no Account Service call (the winning thread already did both).
            log.info("Concurrent duplicate resolved eventId={} traceId={}", request.eventId(), traceId);
            EventResponse existing = service.getEvent(request.eventId(), traceId);
            return ResponseEntity.ok(existing);
        }
    }

    @GetMapping("/{eventId}")
    public EventResponse getEvent(
            @PathVariable String eventId,
            @RequestHeader(value = "traceparent", defaultValue = "") String traceId) {
        return service.getEvent(eventId, traceId);
    }

    @GetMapping
    public Page<EventResponse> listEvents(
            @RequestParam String account,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestHeader(value = "traceparent", defaultValue = "") String traceId) {
        return service.listEvents(account, page, size, traceId);
    }
}
