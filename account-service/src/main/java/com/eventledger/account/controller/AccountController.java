package com.eventledger.account.controller;

import com.eventledger.account.dto.*;
import com.eventledger.account.service.AccountService;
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
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@Tag(name = "Accounts", description = "Internal account balance management — requires X-Internal-Api-Key")
@SecurityRequirement(name = "apiKey")
@RestController
@RequestMapping("/accounts")
public class AccountController {

    private static final Logger log = LoggerFactory.getLogger(AccountController.class);

    private final AccountService service;

    public AccountController(AccountService service) {
        this.service = service;
    }

    @Operation(summary = "Apply a transaction to an account",
            description = "Idempotent: re-submitting the same `eventId` returns the original transaction " +
                          "without modifying the balance. Called exclusively by the Event Gateway.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Transaction applied"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid X-Internal-Api-Key"),
            @ApiResponse(responseCode = "422", description = "Validation failed")
    })
    @PostMapping("/{accountId}/transactions")
    @ResponseStatus(HttpStatus.CREATED)
    public TransactionResponse applyTransaction(
            @Parameter(description = "Account ID") @PathVariable String accountId,
            @Valid @RequestBody TransactionRequest request,
            @Parameter(hidden = true) @RequestHeader(value = "traceparent", defaultValue = "") String traceId) {
        try {
            return service.applyTransaction(accountId, request, traceId);
        } catch (DataIntegrityViolationException ex) {
            // Two concurrent requests raced with the same event_id. The DB unique
            // constraint let exactly one through; the transaction for this thread
            // has already rolled back. Re-invoke: findByEventId now finds the
            // winner's record and returns it as a normal duplicate (idempotent).
            log.info("Concurrent duplicate resolved eventId={} accountId={} traceId={}",
                    request.eventId(), accountId, traceId);
            return service.applyTransaction(accountId, request, traceId);
        }
    }

    @Operation(summary = "Get current balance for an account")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Balance returned (0.00 if account has no transactions)"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid X-Internal-Api-Key")
    })
    @GetMapping("/{accountId}/balance")
    public BalanceResponse getBalance(
            @Parameter(description = "Account ID") @PathVariable String accountId,
            @Parameter(hidden = true) @RequestHeader(value = "traceparent", defaultValue = "") String traceId) {
        return service.getBalance(accountId, traceId);
    }

    @Operation(summary = "Get account summary",
            description = "Returns balance, total transaction count, and the 10 most recent transactions.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Account summary returned"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid X-Internal-Api-Key")
    })
    @GetMapping("/{accountId}")
    public AccountResponse getAccount(
            @Parameter(description = "Account ID") @PathVariable String accountId) {
        return service.getAccount(accountId);
    }
}
