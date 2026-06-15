package com.eventledger.account;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AccountControllerTest {

    @Autowired
    MockMvc mvc;

    static final String API_KEY = "internal-secret-key";
    static final String API_KEY_HEADER = "X-Internal-Api-Key";

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private String txnBody(String eventId, String type, String amount, String ts) {
        return """
                {"eventId":"%s","type":"%s","amount":%s,"currency":"USD","eventTimestamp":"%s"}
                """.formatted(eventId, type, amount, ts);
    }

    private void postTxn(String accountId, String eventId, String type, String amount, String ts)
            throws Exception {
        mvc.perform(post("/accounts/{id}/transactions", accountId)
                        .header(API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(txnBody(eventId, type, amount, ts)))
                .andExpect(status().isCreated());
    }

    // -----------------------------------------------------------------------
    // Happy-path: POST transaction
    // -----------------------------------------------------------------------

    @Test
    void applyTransaction_valid_returns201() throws Exception {
        mvc.perform(post("/accounts/acc-valid/transactions")
                        .header(API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(txnBody("evt-valid-1", "CREDIT", "100.00", "2024-01-15T10:00:00Z")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.eventId").value("evt-valid-1"))
                .andExpect(jsonPath("$.accountId").value("acc-valid"))
                .andExpect(jsonPath("$.type").value("CREDIT"))
                .andExpect(jsonPath("$.amount").value(100.0));
    }

    // -----------------------------------------------------------------------
    // Idempotency: same event_id submitted twice
    // -----------------------------------------------------------------------

    @Test
    void applyTransaction_duplicate_returnsOriginalRecord() throws Exception {
        // First submission
        mvc.perform(post("/accounts/acc-idem/transactions")
                        .header(API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(txnBody("evt-idem-1", "CREDIT", "50.00", "2024-01-15T10:00:00Z")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.amount").value(50.0));

        // Second submission — same eventId, different amount and type; original record returned
        mvc.perform(post("/accounts/acc-idem/transactions")
                        .header(API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(txnBody("evt-idem-1", "DEBIT", "999.00", "2024-01-15T10:00:00Z")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.eventId").value("evt-idem-1"))
                .andExpect(jsonPath("$.type").value("CREDIT"))   // original type, not overwritten
                .andExpect(jsonPath("$.amount").value(50.0));     // original amount, not overwritten
    }

    // -----------------------------------------------------------------------
    // Balance computation
    // -----------------------------------------------------------------------

    @Test
    void getBalance_afterCreditAndDebit_returnsCorrectNet() throws Exception {
        postTxn("acc-bal", "evt-bal-1", "CREDIT", "100.00", "2024-01-15T10:00:00Z");
        postTxn("acc-bal", "evt-bal-2", "DEBIT",  "30.00",  "2024-01-15T11:00:00Z");

        mvc.perform(get("/accounts/acc-bal/balance").header(API_KEY_HEADER, API_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountId").value("acc-bal"))
                .andExpect(jsonPath("$.balance").value(70.00));
    }

    @Test
    void getBalance_multipleCreditsSumCorrectly() throws Exception {
        postTxn("acc-mc", "evt-mc-1", "CREDIT", "200.00", "2024-01-15T10:00:00Z");
        postTxn("acc-mc", "evt-mc-2", "CREDIT", "150.00", "2024-01-15T11:00:00Z");
        postTxn("acc-mc", "evt-mc-3", "DEBIT",  "75.00",  "2024-01-15T12:00:00Z");

        mvc.perform(get("/accounts/acc-mc/balance").header(API_KEY_HEADER, API_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance").value(275.00));
    }

    // -----------------------------------------------------------------------
    // Out-of-order tolerance: arrival order must not affect balance
    // -----------------------------------------------------------------------

    @Test
    void getBalance_outOfOrderEvents_balanceIsCorrect() throws Exception {
        // DEBIT arrives first but has a later event timestamp
        mvc.perform(post("/accounts/acc-ooo/transactions")
                        .header(API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(txnBody("evt-ooo-debit", "DEBIT", "30.00", "2024-01-15T11:00:00Z")))
                .andExpect(status().isCreated());

        // CREDIT arrives second but has an earlier event timestamp
        mvc.perform(post("/accounts/acc-ooo/transactions")
                        .header(API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(txnBody("evt-ooo-credit", "CREDIT", "100.00", "2024-01-15T09:00:00Z")))
                .andExpect(status().isCreated());

        // Balance must be CREDIT - DEBIT = 70, regardless of arrival or timestamp order
        mvc.perform(get("/accounts/acc-ooo/balance").header(API_KEY_HEADER, API_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance").value(70.00));
    }

    // -----------------------------------------------------------------------
    // Account summary
    // -----------------------------------------------------------------------

    @Test
    void getAccount_returnsAggregatedInfo() throws Exception {
        postTxn("acc-agg", "evt-agg-1", "CREDIT", "500.00", "2024-01-15T10:00:00Z");
        postTxn("acc-agg", "evt-agg-2", "DEBIT",  "100.00", "2024-01-15T11:00:00Z");

        mvc.perform(get("/accounts/acc-agg").header(API_KEY_HEADER, API_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountId").value("acc-agg"))
                .andExpect(jsonPath("$.balance").value(400.00))
                .andExpect(jsonPath("$.transactionCount").value(2))
                .andExpect(jsonPath("$.recentTransactions").isArray())
                .andExpect(jsonPath("$.recentTransactions.length()").value(2));
    }

    // -----------------------------------------------------------------------
    // API key guard
    // -----------------------------------------------------------------------

    @Test
    void applyTransaction_missingApiKey_returns401() throws Exception {
        mvc.perform(post("/accounts/acc-nokey/transactions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(txnBody("evt-nokey", "CREDIT", "10.00", "2024-01-15T10:00:00Z")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void applyTransaction_wrongApiKey_returns401() throws Exception {
        mvc.perform(post("/accounts/acc-badkey/transactions")
                        .header(API_KEY_HEADER, "wrong-secret")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(txnBody("evt-badkey", "CREDIT", "10.00", "2024-01-15T10:00:00Z")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void actuatorHealth_accessible_withoutApiKey() throws Exception {
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk());
    }

    // -----------------------------------------------------------------------
    // Input validation
    // -----------------------------------------------------------------------

    @Test
    void applyTransaction_blankEventId_returns422() throws Exception {
        mvc.perform(post("/accounts/acc-val/transactions")
                        .header(API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"eventId":"","type":"CREDIT","amount":10.00,
                                 "currency":"USD","eventTimestamp":"2024-01-15T10:00:00Z"}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.title").value("Validation failed"));
    }

    @Test
    void applyTransaction_negativeAmount_returns422() throws Exception {
        mvc.perform(post("/accounts/acc-val/transactions")
                        .header(API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"eventId":"evt-neg","type":"CREDIT","amount":-10.00,
                                 "currency":"USD","eventTimestamp":"2024-01-15T10:00:00Z"}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.title").value("Validation failed"));
    }

    @Test
    void applyTransaction_invalidType_returns422() throws Exception {
        mvc.perform(post("/accounts/acc-val/transactions")
                        .header(API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"eventId":"evt-inv","type":"TRANSFER","amount":10.00,
                                 "currency":"USD","eventTimestamp":"2024-01-15T10:00:00Z"}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.title").value("Validation failed"));
    }
}
