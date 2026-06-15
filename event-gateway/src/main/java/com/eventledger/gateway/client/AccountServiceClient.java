package com.eventledger.gateway.client;

import com.eventledger.gateway.config.AccountServiceProperties;
import com.eventledger.gateway.dto.EventRequest;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;

@Component
public class AccountServiceClient {

    private static final Logger log = LoggerFactory.getLogger(AccountServiceClient.class);
    private static final String CB_NAME = "accountService";

    private final RestClient restClient;
    private final AccountServiceProperties props;

    public AccountServiceClient(AccountServiceProperties props) {
        this.props = props;
        Duration timeout = Duration.ofSeconds(props.getTimeoutSeconds());
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(timeout);
        factory.setReadTimeout(timeout);
        this.restClient = RestClient.builder()
                .baseUrl(props.getUrl())
                .requestFactory(factory)
                .requestInterceptor((request, body, execution) -> {
                    request.getHeaders().set("X-Internal-Api-Key", props.getInternalApiKey());
                    return execution.execute(request, body);
                })
                .build();
    }

    public record TransactionRequest(
            String eventId, String type, BigDecimal amount,
            String currency, String eventTimestamp) {}

    /**
     * Forward event to Account Service. Protected by a Resilience4j circuit breaker.
     * Opens after 50% failure rate over 10 calls; stays open for 30 s.
     * Fallback returns 503 immediately without attempting the HTTP call.
     */
    @CircuitBreaker(name = CB_NAME, fallbackMethod = "applyTransactionFallback")
    public void applyTransaction(EventRequest event, String traceId) {
        var body = new TransactionRequest(
                event.eventId(), event.type(),
                event.amount(),
                event.currency(), event.eventTimestamp()
        );
        try {
            restClient.post()
                    .uri("/accounts/{accountId}/transactions", event.accountId())
                    .header("traceparent", traceId)
                    .header("X-Trace-Id", traceId)
                    .body(body)
                    .retrieve()
                    .toBodilessEntity();
            log.info("Transaction forwarded accountId={} eventId={} traceId={}",
                    event.accountId(), event.eventId(), traceId);
        } catch (ResourceAccessException ex) {
            log.error("Account Service unreachable eventId={} error={} traceId={}",
                    event.eventId(), ex.getMessage(), traceId);
            // Re-throw so Resilience4j records this as a failure
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Account Service is unreachable");
        }
    }

    // Fallback invoked when circuit is OPEN or call throws
    void applyTransactionFallback(EventRequest event, String traceId, CallNotPermittedException ex) {
        log.warn("Circuit breaker OPEN for account-service eventId={} traceId={}",
                event.eventId(), traceId);
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Account Service is temporarily unavailable (circuit open). Try again later.");
    }

    void applyTransactionFallback(EventRequest event, String traceId, Exception ex) {
        log.error("Account Service call failed eventId={} error={} traceId={}",
                event.eventId(), ex.getMessage(), traceId);
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Account Service is unavailable. Try again later.");
    }

    public String healthCheck() {
        try {
            var resp = restClient.get().uri("/health").retrieve().toEntity(Map.class);
            return resp.getStatusCode().is2xxSuccessful() ? "ok" : "degraded";
        } catch (Exception ex) {
            return "unreachable";
        }
    }
}
