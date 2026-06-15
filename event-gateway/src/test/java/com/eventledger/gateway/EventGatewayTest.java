package com.eventledger.gateway;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.eventledger.gateway.config.RateLimitFilter;
import com.eventledger.gateway.kafka.TransactionEventPublisher;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.urlMatching;
import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class EventGatewayTest {

    // -----------------------------------------------------------------------
    // WireMock — started before Spring context so @DynamicPropertySource can
    // inject the URL into app.account-service.url before beans are created.
    // -----------------------------------------------------------------------

    static WireMockServer wireMock;

    @DynamicPropertySource
    static void configureAccountServiceUrl(DynamicPropertyRegistry registry) {
        wireMock = new WireMockServer(WireMockConfiguration.wireMockConfig().dynamicPort());
        wireMock.start();
        registry.add("app.account-service.url", wireMock::baseUrl);
    }

    @AfterAll
    static void stopWireMock() {
        wireMock.stop();
    }

    @BeforeEach
    void setUp() {
        wireMock.resetAll();
        // Stub a default 201 response for any POST to account-service transactions
        wireMock.stubFor(WireMock.post(urlMatching("/accounts/.*/transactions"))
                .willReturn(aResponse().withStatus(201)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{}")));

        rateLimitFilter.clearBuckets();

        circuitBreakerRegistry.circuitBreaker("accountService").reset();
    }

    @Autowired MockMvc mvc;
    @Autowired RateLimitFilter rateLimitFilter;
    @Autowired CircuitBreakerRegistry circuitBreakerRegistry;
    // Kafka publisher is mocked so tests never attempt a real broker connection
    @MockBean TransactionEventPublisher transactionEventPublisher;

    static final String ADMIN_USER = "admin";
    static final String ADMIN_PASS = "admin123";

    // -----------------------------------------------------------------------
    // Helper: obtain a JWT token for the admin user
    // -----------------------------------------------------------------------

    private String obtainToken() throws Exception {
        MvcResult result = mvc.perform(post("/auth/token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","password":"%s"}
                                """.formatted(ADMIN_USER, ADMIN_PASS)))
                .andExpect(status().isOk())
                .andReturn();
        String body = result.getResponse().getContentAsString();
        // body is {"token":"...","type":"Bearer"}
        int start = body.indexOf("\"token\":\"") + 9;
        int end = body.indexOf("\"", start);
        return body.substring(start, end);
    }

    private String eventBody(String eventId, String accountId) {
        return """
                {"eventId":"%s","accountId":"%s","type":"CREDIT","amount":100.00,
                 "currency":"USD","eventTimestamp":"2024-01-15T10:00:00Z"}
                """.formatted(eventId, accountId);
    }

    // -----------------------------------------------------------------------
    // Authentication — /auth/token
    // -----------------------------------------------------------------------

    @Test
    void getToken_validCredentials_returnsToken() throws Exception {
        mvc.perform(post("/auth/token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"admin","password":"admin123"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andExpect(jsonPath("$.type").value("Bearer"));
    }

    @Test
    void getToken_invalidCredentials_returns401() throws Exception {
        mvc.perform(post("/auth/token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"admin","password":"wrong"}
                                """))
                .andExpect(status().isUnauthorized());
    }

    // -----------------------------------------------------------------------
    // JWT guard on protected endpoints
    // -----------------------------------------------------------------------

    @Test
    void submitEvent_withoutJwt_returns401() throws Exception {
        mvc.perform(post("/events")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(eventBody("evt-nojwt", "acc-nojwt")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void submitEvent_withInvalidJwt_returns401() throws Exception {
        mvc.perform(post("/events")
                        .header("Authorization", "Bearer totally.invalid.token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(eventBody("evt-badjwt", "acc-badjwt")))
                .andExpect(status().isUnauthorized());
    }

    // -----------------------------------------------------------------------
    // Event submission — 201 new / 200 duplicate
    // -----------------------------------------------------------------------

    @Test
    void submitEvent_newEvent_returns201() throws Exception {
        String token = obtainToken();

        mvc.perform(post("/events")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(eventBody("evt-new-1", "acc-new")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.eventId").value("evt-new-1"))
                .andExpect(jsonPath("$.status").value("ACCEPTED"));
    }

    @Test
    void submitEvent_duplicateEventId_returns200WithSameData() throws Exception {
        String token = obtainToken();

        // First submission
        mvc.perform(post("/events")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(eventBody("evt-dup-1", "acc-dup")))
                .andExpect(status().isCreated());

        // Second submission with same eventId — duplicate returns 200
        mvc.perform(post("/events")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"eventId":"evt-dup-1","accountId":"acc-dup","type":"DEBIT",
                                 "amount":999.00,"currency":"USD","eventTimestamp":"2024-01-15T10:00:00Z"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eventId").value("evt-dup-1"))
                .andExpect(jsonPath("$.type").value("CREDIT"))   // original preserved
                .andExpect(jsonPath("$.amount").value(100.0));    // original preserved
    }

    // -----------------------------------------------------------------------
    // Read endpoints
    // -----------------------------------------------------------------------

    @Test
    void getEvent_existingEvent_returns200() throws Exception {
        String token = obtainToken();

        mvc.perform(post("/events")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(eventBody("evt-get-1", "acc-get")))
                .andExpect(status().isCreated());

        mvc.perform(get("/events/evt-get-1")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eventId").value("evt-get-1"))
                .andExpect(jsonPath("$.accountId").value("acc-get"));
    }

    @Test
    void getEvent_unknownId_returns404() throws Exception {
        String token = obtainToken();

        mvc.perform(get("/events/evt-does-not-exist")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
    }

    @Test
    void listEvents_byAccount_returnsChronologicalList() throws Exception {
        String token = obtainToken();
        String accountId = "acc-list";

        // Submit two events (out-of-timestamp-order)
        mvc.perform(post("/events")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"eventId":"evt-list-2","accountId":"%s","type":"DEBIT",
                                 "amount":30.00,"currency":"USD","eventTimestamp":"2024-01-15T12:00:00Z"}
                                """.formatted(accountId)))
                .andExpect(status().isCreated());

        mvc.perform(post("/events")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"eventId":"evt-list-1","accountId":"%s","type":"CREDIT",
                                 "amount":100.00,"currency":"USD","eventTimestamp":"2024-01-15T10:00:00Z"}
                                """.formatted(accountId)))
                .andExpect(status().isCreated());

        mvc.perform(get("/events")
                        .param("account", accountId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isArray())
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.totalElements").value(2))
                // First element has the earlier eventTimestamp (chronological order)
                .andExpect(jsonPath("$.content[0].eventId").value("evt-list-1"))
                .andExpect(jsonPath("$.content[1].eventId").value("evt-list-2"));
    }

    // -----------------------------------------------------------------------
    // Input validation
    // -----------------------------------------------------------------------

    @Test
    void submitEvent_blankEventId_returns422() throws Exception {
        String token = obtainToken();

        mvc.perform(post("/events")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"eventId":"","accountId":"acc-x","type":"CREDIT",
                                 "amount":10.00,"currency":"USD","eventTimestamp":"2024-01-15T10:00:00Z"}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.title").value("Validation failed"));
    }

    @Test
    void submitEvent_negativeAmount_returns422() throws Exception {
        String token = obtainToken();

        mvc.perform(post("/events")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"eventId":"evt-neg","accountId":"acc-x","type":"CREDIT",
                                 "amount":-5.00,"currency":"USD","eventTimestamp":"2024-01-15T10:00:00Z"}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.title").value("Validation failed"));
    }

    @Test
    void submitEvent_invalidType_returns422() throws Exception {
        String token = obtainToken();

        mvc.perform(post("/events")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"eventId":"evt-inv","accountId":"acc-x","type":"TRANSFER",
                                 "amount":10.00,"currency":"USD","eventTimestamp":"2024-01-15T10:00:00Z"}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.title").value("Validation failed"));
    }

    // -----------------------------------------------------------------------
    // Distributed tracing — X-Trace-Id header propagation
    // -----------------------------------------------------------------------

    @Test
    void response_includesTraceIdHeader() throws Exception {
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Trace-Id"))
                .andExpect(header().string("X-Trace-Id", not(equalTo("none"))));
    }

    // -----------------------------------------------------------------------
    // Circuit breaker — graceful degradation when Account Service is down
    // -----------------------------------------------------------------------

    @Test
    void submitEvent_whenAccountServiceDown_returns503() throws Exception {
        // Replace the default 201 stub with a 500 to simulate account service failure
        wireMock.resetAll();
        wireMock.stubFor(WireMock.post(urlMatching("/accounts/.*/transactions"))
                .willReturn(aResponse().withStatus(500)));

        String token = obtainToken();

        // slidingWindowSize=3, failureRateThreshold=100 → 3 failures open the circuit
        for (int i = 1; i <= 3; i++) {
            mvc.perform(post("/events")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(eventBody("evt-cb-" + i, "acc-cb")))
                    .andExpect(status().isServiceUnavailable());
        }

        // 4th call: circuit is now OPEN, rejected without calling account service
        mvc.perform(post("/events")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(eventBody("evt-cb-open", "acc-cb")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.title",
                        containsString("unavailable")));
    }

    // -----------------------------------------------------------------------
    // Rate limiting — 429 after exceeding per-IP bucket
    // -----------------------------------------------------------------------

    @Test
    void rateLimiting_returns429AfterExceedingCapacity() throws Exception {
        // capacity=10 (from application-test.yml), clearBuckets() in @BeforeEach
        // Dedicated IP guarantees a fresh bucket regardless of other tests
        String ip = "10.99.99.1";

        // Exhaust all 10 tokens
        for (int i = 0; i < 10; i++) {
            mvc.perform(get("/actuator/health")
                            .header("X-Forwarded-For", ip))
                    .andExpect(status().isOk());
        }

        // 11th request exceeds the bucket capacity
        mvc.perform(get("/actuator/health")
                        .header("X-Forwarded-For", ip))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"));
    }
}
