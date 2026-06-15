package com.eventledger.account.repository;

import com.eventledger.account.entity.Transaction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

public interface TransactionRepository extends JpaRepository<Transaction, Long> {

    Optional<Transaction> findByEventId(String eventId);

    // Single-row query used only for currency lookup — avoids loading all transactions
    Optional<Transaction> findFirstByAccountIdOrderByEventTsAsc(String accountId);

    @Query("""
        SELECT COALESCE(SUM(CASE WHEN t.type = 'CREDIT' THEN t.amount ELSE -t.amount END), 0)
        FROM Transaction t WHERE t.accountId = :accountId
        """)
    BigDecimal computeBalance(@Param("accountId") String accountId);

    long countByAccountId(String accountId);

    List<Transaction> findTop10ByAccountIdOrderByEventTsDesc(String accountId);
}
