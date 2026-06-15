package com.eventledger.gateway.controller;

import com.eventledger.gateway.dto.EventRequest;
import com.eventledger.gateway.dto.EventResponse;
import com.eventledger.gateway.service.EventService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@Tag(name = "Events", description = "Submit and query financial ledger events")
@SecurityRequirement(name = "bearerAuth")
@RestController
@RequestMapping("/events")
public class EventController {

    private static final Logger log = LoggerFactory.getLogger(EventController.class);

    private final EventService service;

    public EventController(EventService service) {
        this.service = service;
    }

    @Operation(summary = "Submit a ledger event",
            description = "Accepts a CREDIT or DEBIT event. Idempotent: re-submitting the same `eventId` " +
                          "returns `200` with the original data rather than applying the event twice.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Event accepted and forwarded to Account Service"),
            @ApiResponse(responseCode = "200", description = "Duplicate eventId — original event returned"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT"),
            @ApiResponse(responseCode = "422", description = "Validation failed (blank eventId, negative amount, invalid type)"),
            @ApiResponse(responseCode = "503", description = "Account Service unreachable or circuit open")
    })
    @PostMapping
    public ResponseEntity<EventResponse> submitEvent(
            @Valid @RequestBody EventRequest request,
            @Parameter(hidden = true) @RequestHeader(value = "traceparent", defaultValue = "") String traceId) {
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

    @Operation(summary = "Get a single event by ID")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Event found"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT"),
            @ApiResponse(responseCode = "404", description = "Event not found")
    })
    @GetMapping("/{eventId}")
    public EventResponse getEvent(
            @PathVariable String eventId,
            @Parameter(hidden = true) @RequestHeader(value = "traceparent", defaultValue = "") String traceId) {
        return service.getEvent(eventId, traceId);
    }

    @Operation(summary = "List events for an account",
            description = "Returns events ordered by event timestamp ascending. Supports pagination via `page` and `size`.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Paginated list of events"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT")
    })
    @GetMapping
    public Page<EventResponse> listEvents(
            @Parameter(description = "Account ID to filter by", required = true) @RequestParam String account,
            @Parameter(description = "Zero-based page number") @RequestParam(defaultValue = "0") int page,
            @Parameter(description = "Page size (max records per response)") @RequestParam(defaultValue = "20") int size,
            @Parameter(hidden = true) @RequestHeader(value = "traceparent", defaultValue = "") String traceId) {
        return service.listEvents(account, page, size, traceId);
    }
}
