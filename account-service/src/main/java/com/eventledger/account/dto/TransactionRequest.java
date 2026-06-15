package com.eventledger.account.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;

public record TransactionRequest(
        @NotBlank String eventId,
        @Pattern(regexp = "CREDIT|DEBIT", message = "type must be CREDIT or DEBIT") String type,
        @Positive(message = "amount must be greater than 0") BigDecimal amount,
        @NotBlank String currency,
        @NotBlank String eventTimestamp
) {}
