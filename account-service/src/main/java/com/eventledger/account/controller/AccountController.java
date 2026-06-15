package com.eventledger.account.controller;

import com.eventledger.account.dto.*;
import com.eventledger.account.service.AccountService;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/accounts")
public class AccountController {

    private static final Logger log = LoggerFactory.getLogger(AccountController.class);

    private final AccountService service;

    public AccountController(AccountService service) {
        this.service = service;
    }

    @PostMapping("/{accountId}/transactions")
    @ResponseStatus(HttpStatus.CREATED)
    public TransactionResponse applyTransaction(
            @PathVariable String accountId,
            @Valid @RequestBody TransactionRequest request,
            @RequestHeader(value = "traceparent", defaultValue = "") String traceId) {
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

    @GetMapping("/{accountId}/balance")
    public BalanceResponse getBalance(
            @PathVariable String accountId,
            @RequestHeader(value = "traceparent", defaultValue = "") String traceId) {
        return service.getBalance(accountId, traceId);
    }

    @GetMapping("/{accountId}")
    public AccountResponse getAccount(@PathVariable String accountId) {
        return service.getAccount(accountId);
    }
}
