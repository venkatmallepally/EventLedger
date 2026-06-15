package com.eventledger.gateway.client;

import com.eventledger.gateway.config.AccountServiceProperties;
import com.eventledger.gateway.dto.EventRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.Map;

@Component
public class AccountServiceClient {

    private static final Logger log = LoggerFactory.getLogger(AccountServiceClient.class);

    private final RestClient restClient;
    private final AccountServiceProperties props;

    public AccountServiceClient(AccountServiceProperties props) {
        this.props = props;
        this.restClient = RestClient.builder()
                .baseUrl(props.getUrl())
                .requestInterceptor((request, body, execution) -> {
                    request.getHeaders().set("X-Internal-Api-Key", props.getInternalApiKey());
                    return execution.execute(request, body);
                })
                .build();
    }

    public record TransactionRequest(
            String event_id, String type, double amount, String currency, String event_timestamp) {}

    public void applyTransaction(EventRequest event, String traceId) {
        var body = new TransactionRequest(
                event.eventId(), event.type(),
                event.amount().doubleValue(),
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
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Account Service is unreachable");
        }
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
