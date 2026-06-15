package com.eventledger.gateway.controller;

import com.eventledger.gateway.dto.EventRequest;
import com.eventledger.gateway.dto.EventResponse;
import com.eventledger.gateway.service.EventService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/events")
public class EventController {

    private final EventService service;

    public EventController(EventService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<EventResponse> submitEvent(
            @Valid @RequestBody EventRequest request,
            @RequestHeader(value = "traceparent", defaultValue = "") String traceId) {

        Map.Entry<EventResponse, Boolean> result = service.submitEvent(request, traceId);
        HttpStatus status = result.getValue() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(result.getKey());
    }

    @GetMapping("/{eventId}")
    public EventResponse getEvent(
            @PathVariable String eventId,
            @RequestHeader(value = "traceparent", defaultValue = "") String traceId) {
        return service.getEvent(eventId, traceId);
    }

    @GetMapping
    public List<EventResponse> listEvents(
            @RequestParam String account,
            @RequestHeader(value = "traceparent", defaultValue = "") String traceId) {
        return service.listEvents(account, traceId);
    }
}
