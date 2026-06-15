package com.eventledger.account.service;

import com.eventledger.account.dto.*;
import com.eventledger.account.entity.Transaction;
import com.eventledger.account.repository.TransactionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

@Service
public class AccountService {

    private static final Logger log = LoggerFactory.getLogger(AccountService.class);

    private final TransactionRepository repo;

    public AccountService(TransactionRepository repo) {
        this.repo = repo;
    }

    @Transactional
    public TransactionResponse applyTransaction(String accountId, TransactionRequest req, String traceId) {
        // Idempotency: return existing record if event_id already processed
        return repo.findByEventId(req.eventId())
                .map(existing -> {
                    log.info("Duplicate event ignored eventId={} accountId={} traceId={}", req.eventId(), accountId, traceId);
                    return toResponse(existing);
                })
                .orElseGet(() -> {
                    Transaction t = new Transaction();
                    t.setEventId(req.eventId());
                    t.setAccountId(accountId);
                    t.setType(req.type());
                    t.setAmount(req.amount());
                    t.setCurrency(req.currency());
                    t.setEventTs(Instant.parse(req.eventTimestamp()));
                    t.setReceivedAt(Instant.now());
                    Transaction saved = repo.save(t);
                    log.info("Transaction applied eventId={} accountId={} type={} amount={} traceId={}",
                            req.eventId(), accountId, req.type(), req.amount(), traceId);
                    return toResponse(saved);
                });
    }

    @Transactional(readOnly = true)
    public BalanceResponse getBalance(String accountId, String traceId) {
        BigDecimal balance = repo.computeBalance(accountId);
        log.info("Balance fetched accountId={} balance={} traceId={}", accountId, balance, traceId);
        // Use USD as fallback currency when the account has no transactions
        List<Transaction> txns = repo.findByAccountIdOrderByEventTsAsc(accountId);
        String currency = txns.isEmpty() ? "USD" : txns.get(0).getCurrency();
        return new BalanceResponse(accountId, balance.setScale(2), currency);
    }

    @Transactional(readOnly = true)
    public AccountResponse getAccount(String accountId) {
        BigDecimal balance = repo.computeBalance(accountId);
        long count = repo.countByAccountId(accountId);
        List<Transaction> recent = repo.findTop10ByAccountIdOrderByEventTsDesc(accountId);
        String currency = recent.isEmpty() ? "USD" : recent.get(0).getCurrency();
        return new AccountResponse(
                accountId,
                balance.setScale(2),
                currency,
                count,
                recent.stream().map(this::toResponse).toList()
        );
    }

    private TransactionResponse toResponse(Transaction t) {
        return new TransactionResponse(
                t.getEventId(), t.getAccountId(), t.getType(),
                t.getAmount(), t.getCurrency(), t.getEventTs(), t.getReceivedAt()
        );
    }
}
