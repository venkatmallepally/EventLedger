# Event Ledger

A production-grade event ledger built as two Java/Spring Boot microservices. Events (financial transactions) are submitted to a public **Event Gateway**, which authenticates clients, rate-limits traffic, persists events, and forwards them to an internal **Account Service** for authoritative balance computation. An async Kafka bus decouples an audit log from the synchronous request path.

---

## Architecture

```
 Client
   │
   │  Bearer JWT
   ▼
┌────────────────────────────────────────────────────────────────┐
│                    Event Gateway  :8000                        │
│                                                                │
│  ┌────────────┐  ┌───────────┐  ┌──────────────────────────┐  │
│  │ Rate-Limit │→ │ JWT Auth  │→ │        REST API          │  │
│  │ (Bucket4j) │  │  Filter   │  │  /auth  /events          │  │
│  └────────────┘  └───────────┘  └────────────┬─────────────┘  │
│                                              │                 │
│  ┌──────────┐    ┌──────────────────────┐    │                 │
│  │  H2 DB   │←──│     EventService     │←───┘                 │
│  │ (events) │    │  idempotency         │                      │
│  └──────────┘    │  circuit-breaker     │                      │
│                  │  pagination          │                      │
│                  └──────┬──────┬────────┘                      │
└─────────────────────────┼──────┼───────────────────────────────┘
                          │      │
          X-Internal-Api-Key     │ Kafka (fire-and-forget)
          sync REST call  │      │ topic: transaction-events
                          │      │
┌─────────────────────────▼──────┼───────────────────────────────┐
│                Account Service  :8001                          │
│                                │                               │
│  ┌─────────────┐  ┌────────────▼──────────────────────────┐   │
│  │  API-Key    │→ │          AccountService                │   │
│  │  Filter     │  │  idempotency, balance (JPQL aggregate) │   │
│  └─────────────┘  └────────────────────┬──────────────────┘   │
│                                        │                       │
│  ┌─────────────────────────────────────▼──────────────────┐   │
│  │                H2 DB (transactions)                     │   │
│  └─────────────────────────────────────────────────────────┘   │
│                                                                │
│  ┌─────────────────────────────────────────────────────────┐   │
│  │  TransactionEventConsumer  (Kafka, audit log)           │   │
│  └─────────────────────────────────────────────────────────┘   │
└────────────────────────────────────────────────────────────────┘

            ┌──────────────────────────────────────────┐
            │   Apache Kafka (KRaft, no ZooKeeper)     │
            │   topic: transaction-events (3 partitions)│
            └──────────────────────────────────────────┘
```

### Request Flow

1. Client sends `POST /events` with a Bearer JWT.
2. `RateLimitFilter` (Order 0) enforces per-IP token bucket — rejected early if exhausted.
3. `JwtAuthFilter` validates the JWT — 401 if missing or expired.
4. `EventService` checks for duplicate `eventId` in the gateway's H2 DB.
5. If new: persists the event, publishes to the `transaction-events` Kafka topic (non-blocking), then calls Account Service synchronously via `RestClient` (protected by circuit breaker).
6. Account Service applies the transaction to its own H2 DB (idempotent — duplicate `eventId` is a no-op).
7. Account Service's `TransactionEventConsumer` independently reads from Kafka and writes a structured audit log entry.

---

## Tech Stack

| Concern | Technology |
|---|---|
| Language & Framework | Java 17, Spring Boot 3.3.4 |
| Database | H2 (embedded, file-backed in prod; in-memory for tests) |
| Build | Maven 3.9 (multi-module, wrapper included) |
| Authentication | JWT (jjwt 0.12.6, HS256) — Gateway; API key header — Account Service |
| Rate Limiting | Bucket4j 8.10 (per-IP token bucket) |
| Resiliency | Resilience4j circuit breaker + `SimpleClientHttpRequestFactory` connect/read timeouts |
| Async Event Bus | Apache Kafka (KRaft, spring-kafka) — `transaction-events` topic, 3 partitions |
| Observability | Micrometer Tracing + OpenTelemetry bridge; Logstash JSON logs; `X-Trace-Id` header |
| API Documentation | springdoc-openapi 2.6.0 (Swagger UI on both services) |
| Containerisation | Docker multi-stage builds; Docker Compose (Kafka → account-service → gateway) |
| Tests | Spring Boot Test + MockMvc + WireMock 3.6 (27 tests total) |

---

## Quick Start (Docker Compose)

**Prerequisites:** Docker Desktop (or Docker Engine + Compose plugin).

```bash
# Build images and start Kafka, account-service, and event-gateway
docker compose up --build

# Watch logs from all services
docker compose logs -f
```

Start-up order is enforced via health checks: Kafka must be healthy before account-service starts, and account-service must be healthy before the gateway starts.

---

## Running Locally (without Docker)

**Prerequisites:** Java 17 on `PATH`. Maven is not required — the included wrapper downloads Maven 3.9 on first run.

You need a running Kafka instance for the event bus. The simplest option is to start only Kafka from Docker Compose:

```bash
docker compose up kafka
```

Then in separate terminals:

**Windows:**
```cmd
cd EventLedger
mvnw.cmd package -DskipTests
start "account-service" java -jar account-service/target/account-service-*.jar
start "event-gateway"  java -jar event-gateway/target/event-gateway-*.jar
```

**macOS / Linux:**
```bash
cd EventLedger
./mvnw package -DskipTests
java -jar account-service/target/account-service-*.jar &
java -jar event-gateway/target/event-gateway-*.jar &
```

---

## Running Tests

```bash
# Windows
mvnw.cmd test

# macOS / Linux
./mvnw test
```

All **27 tests** pass (15 gateway + 12 account-service). Tests use in-memory H2 and WireMock — no external services (Kafka, Docker) are required.

- Kafka is isolated in tests: `TransactionEventPublisher` is replaced with `@MockBean` in gateway tests; the Kafka listener in account-service tests is disabled via `spring.kafka.listener.auto-startup=false`.
- WireMock stubs the Account Service HTTP calls in gateway tests.

---

## API Reference

### Swagger UI

Interactive API documentation is available on both services when running:

| Service | URL |
|---|---|
| Event Gateway | `http://localhost:8000/swagger-ui/index.html` |
| Account Service | `http://localhost:8001/swagger-ui/index.html` |

OpenAPI JSON specs are at `/v3/api-docs` on each service.

---

### Authentication (Event Gateway — port 8000)

#### `POST /auth/token` — Obtain a JWT

```bash
curl -X POST http://localhost:8000/auth/token \
  -H "Content-Type: application/json" \
  -d '{"username":"admin","password":"admin123"}'
```

**Response 200:**
```json
{ "token": "<jwt>", "type": "Bearer" }
```

Use the returned token as `Authorization: Bearer <jwt>` on all subsequent `/events` requests.

---

### Events (Event Gateway — port 8000)

All `/events` endpoints require `Authorization: Bearer <jwt>`.

#### `POST /events` — Submit an event

```bash
curl -X POST http://localhost:8000/events \
  -H "Authorization: Bearer <jwt>" \
  -H "Content-Type: application/json" \
  -d '{
    "eventId":        "evt-001",
    "accountId":      "acc-alice",
    "type":           "CREDIT",
    "amount":         500.00,
    "currency":       "USD",
    "eventTimestamp": "2024-01-15T10:00:00Z",
    "metadata":       { "source": "payroll" }
  }'
```

| Status | Meaning |
|---|---|
| 201 Created | New event accepted, persisted, and forwarded to Account Service |
| 200 OK | Duplicate `eventId` — original record returned unchanged |
| 401 | Missing or invalid JWT |
| 422 | Validation error (`type` must be `CREDIT` or `DEBIT`; `amount` must be > 0; `eventId` must not be blank) |
| 429 | Rate limit exceeded — `Retry-After` header indicates when to retry |
| 503 | Account Service unavailable (circuit breaker open) |

**Response body (201 / 200):**
```json
{
  "eventId":        "evt-001",
  "accountId":      "acc-alice",
  "type":           "CREDIT",
  "amount":         500.00,
  "currency":       "USD",
  "eventTimestamp": "2024-01-15T10:00:00.000Z",
  "metadata":       { "source": "payroll" },
  "receivedAt":     "2024-01-15T10:00:00.123Z",
  "status":         "ACCEPTED"
}
```

#### `GET /events/{eventId}` — Retrieve a single event

```bash
curl http://localhost:8000/events/evt-001 \
  -H "Authorization: Bearer <jwt>"
```

| Status | Meaning |
|---|---|
| 200 OK | Event found |
| 401 | Missing or invalid JWT |
| 404 | Event not found |

#### `GET /events?account={accountId}` — List events for an account (paginated)

Events are returned ordered by `eventTimestamp` ascending — submission order does not matter.

```bash
# First page (default: 20 records)
curl "http://localhost:8000/events?account=acc-alice" \
  -H "Authorization: Bearer <jwt>"

# Page 2, 50 records per page
curl "http://localhost:8000/events?account=acc-alice&page=1&size=50" \
  -H "Authorization: Bearer <jwt>"
```

**Query parameters:**

| Parameter | Default | Description |
|---|---|---|
| `account` | required | Account ID to filter by |
| `page` | `0` | Zero-based page number |
| `size` | `20` | Records per page |

**Response body (Spring `Page<EventResponse>`):**
```json
{
  "content": [
    { "eventId": "evt-001", "type": "CREDIT", "amount": 500.00, ... },
    { "eventId": "evt-002", "type": "DEBIT",  "amount": 30.00,  ... }
  ],
  "totalElements": 42,
  "totalPages": 3,
  "number": 0,
  "size": 20,
  "first": true,
  "last": false
}
```

---

### Accounts (Account Service — internal, port 8001)

The Account Service is **internal only** and should not be exposed to the public internet. All requests require the `X-Internal-Api-Key` header.

#### `GET /accounts/{accountId}/balance`

```bash
curl http://localhost:8001/accounts/acc-alice/balance \
  -H "X-Internal-Api-Key: internal-secret-key"
```

**Response 200:**
```json
{ "accountId": "acc-alice", "balance": "470.00", "currency": "USD" }
```

Balance is computed with a single JPQL aggregate (`SUM(CASE WHEN type='CREDIT' THEN amount ELSE -amount END)`) — always correct regardless of event submission order.

#### `GET /accounts/{accountId}` — Account summary

Returns balance, total transaction count, and the 10 most recent transactions.

**Response 200:**
```json
{
  "accountId": "acc-alice",
  "balance": "470.00",
  "currency": "USD",
  "transactionCount": 12,
  "recentTransactions": [ ... ]
}
```

#### `POST /accounts/{accountId}/transactions`

Called internally by the Event Gateway. Not intended for direct use. Idempotent — re-posting the same `eventId` returns the original transaction without modifying the balance.

---

## Feature Deep-Dives

### Idempotency

Both services enforce idempotency at two levels:

1. **Application-level pre-check** — `findByEventId` is called before inserting. If the record exists, the original is returned immediately with no side effects.
2. **Database-level safety net** — `event_id` has a `UNIQUE` constraint. If two threads both pass the pre-check before either inserts (race window), only one `INSERT` succeeds; the loser gets a `DataIntegrityViolationException`, which is caught at the controller layer (outside the `@Transactional` boundary, so the transaction has already rolled back). The controller re-invokes the service, which now finds the winner's record via `findByEventId` and returns it as a 200.

This guarantees exactly-once processing under concurrent load without distributed locks.

### Async Kafka Event Bus

Every new event (not duplicates) is published to the `transaction-events` Kafka topic immediately after the gateway persists it locally, **before** the synchronous Account Service call. Publishing is fire-and-forget — failures are logged but never propagate to the HTTP caller.

```
POST /events
  → save to gateway H2
  → KafkaTemplate.send("transaction-events", accountId, event)   ← async, keyed by accountId
  → AccountServiceClient.applyTransaction(...)                    ← sync, circuit-breaker
```

Key design decisions:

| Decision | Rationale |
|---|---|
| Fire-and-forget (not awaiting `CompletableFuture`) | Kafka latency must not add to HTTP response time |
| Keyed by `accountId` | Preserves per-account ordering within a partition |
| Kafka not on the critical path | Account Service still applies balance synchronously; Kafka is for audit/analytics |
| `spring.json.add.type.headers=false` on producer | Decouples gateway and account-service class names — consumer specifies its own target type |

The Account Service's `TransactionEventConsumer` (`@KafkaListener`, group `account-service-audit`) reads from the topic and writes a structured JSON audit log entry per event.

**Topic configuration:** `transaction-events`, 3 partitions, 1 replica (suitable for single-broker dev/test). Kafka runs in KRaft mode (no ZooKeeper) in Docker Compose.

### Out-of-order Event Tolerance

Events carry an `eventTimestamp` set by the producer (not the server). The gateway stores it as `event_ts`:

- `GET /events?account=...` orders by `event_ts ASC` using a JPA derived query — events submitted out of order are always returned in correct chronological order.
- Balance computation uses a pure aggregate SQL query, which is inherently order-independent.

### Pagination

`GET /events?account=...` uses Spring Data's `Page<T>` + `Pageable` — the database query includes `LIMIT` and `OFFSET`, so large accounts never cause OOM by loading all rows into memory. Defaults to page 0, 20 records.

The account service's `getBalance()` uses `findFirstByAccountIdOrderByEventTsAsc` (a single-row `LIMIT 1` query) to look up the currency, avoiding a full table scan just to read one field.

### API Timeout

The gateway's `RestClient` (used to call Account Service) is configured with both connect and read timeouts via `SimpleClientHttpRequestFactory`:

```yaml
# application.yml
app:
  account-service:
    timeout-seconds: 5
```

A hung Account Service will not block a gateway thread indefinitely — the request times out after 5 seconds, and the circuit breaker records the failure.

### Circuit Breaker

The Event Gateway wraps every Account Service call with a Resilience4j circuit breaker (`accountService`):

| State | Trigger | Behaviour |
|---|---|---|
| CLOSED | Normal | Requests pass through |
| OPEN | ≥ 50% failure rate over last 10 calls | All calls immediately return 503 (no HTTP attempt made) |
| HALF-OPEN | After 30 s | 3 probe requests — transitions back to CLOSED or stays OPEN |

When the circuit is open, read-only endpoints (`GET /events/{id}`, `GET /events`) continue to serve data from the gateway's local database — graceful degradation without any Account Service dependency.

### Rate Limiting

`RateLimitFilter` runs at `@Order(0)`, before JWT authentication, so unauthenticated abuse is blocked before any token validation work is done. Each client IP gets an independent Bucket4j token bucket:

- **Capacity / refill:** 60 tokens per 60 seconds (configurable via `app.rate-limit.*` properties).
- **X-Forwarded-For** is honoured when present (reverse-proxy deployments).
- Exhausted requests receive `429 Too Many Requests` with a `Retry-After` header.

### Distributed Tracing

Every HTTP response from both services includes an `X-Trace-Id` header. The trace ID is:

1. Generated by Micrometer / OpenTelemetry on every inbound request.
2. Written to SLF4J MDC so every log line carries `"traceId":"<id>"`.
3. Propagated to the Account Service via the `traceparent` header on the internal HTTP call.
4. Logged in the Kafka audit consumer alongside the published event.

JSON log sample:
```json
{
  "@timestamp": "2024-01-15T10:00:00.123Z",
  "level": "INFO",
  "message": "Event stored eventId=evt-001 accountId=acc-alice type=CREDIT amount=500.00 traceId=4bf92f35...",
  "service": "event-gateway",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
}
```

### API Contracts Between Services

The gateway sends camelCase JSON to the account service (`eventId`, `eventTimestamp`, `BigDecimal amount`) matching the account service's `@Valid`-annotated `TransactionRequest` DTO exactly. Mismatches would cause `@NotBlank` validation failures — the field names and types are locked in both services.

The Account Service is documented separately at `http://localhost:8001/swagger-ui/index.html` including the `X-Internal-Api-Key` security scheme, making the internal contract explicit and testable.

---

## Configuration Reference

### Environment Variables

| Variable | Default | Description |
|---|---|---|
| `INTERNAL_API_KEY` | `internal-secret-key` | Shared secret between gateway and account service |
| `JWT_SECRET` | `default-dev-secret-...` | HS256 signing key (must be ≥ 256 bits in production) |
| `ACCOUNT_SERVICE_URL` | `http://localhost:8001` | Base URL the gateway uses to reach account service |
| `SPRING_KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` | Kafka broker(s) |

> **Security note:** Change `INTERNAL_API_KEY` and `JWT_SECRET` before any non-local deployment. The demo credentials (`admin` / `admin123`) are for development only.

### Key Application Properties

#### Event Gateway (`application.yml`)

```yaml
app:
  account-service:
    url: http://localhost:8001
    internal-api-key: internal-secret-key
    timeout-seconds: 5          # connect + read timeout for Account Service calls
  rate-limit:
    capacity: 60                # token bucket max tokens
    refillTokens: 60            # tokens added per period
    refillPeriodSeconds: 60     # refill period

resilience4j:
  circuitbreaker:
    instances:
      accountService:
        slidingWindowSize: 10
        failureRateThreshold: 50
        waitDurationInOpenState: 30s
        permittedNumberOfCallsInHalfOpenState: 3
```

#### Account Service (`application.yml`)

```yaml
app:
  internal-api-key: internal-secret-key

spring:
  kafka:
    listener:
      auto-startup: true        # set to false in tests
```

---

## Project Layout

```
EventLedger/
├── pom.xml                        # Parent POM (manages versions, modules)
├── docker-compose.yml             # Kafka (KRaft) + account-service + event-gateway
├── README.md
│
├── account-service/
│   ├── Dockerfile                 # Multi-stage: maven:3.9 build → jre-alpine runtime
│   ├── pom.xml
│   └── src/
│       ├── main/java/com/eventledger/account/
│       │   ├── config/            # TracingFilter, OpenApiConfig
│       │   ├── controller/        # AccountController, GlobalExceptionHandler
│       │   ├── dto/               # TransactionRequest/Response, BalanceResponse, AccountResponse
│       │   ├── entity/            # Transaction (JPA, unique event_id constraint)
│       │   ├── kafka/             # TransactionEvent (record), TransactionEventConsumer
│       │   ├── repository/        # TransactionRepository (JPQL balance query)
│       │   ├── security/          # ApiKeyFilter, SecurityConfig
│       │   └── service/           # AccountService (idempotency, balance)
│       └── test/
│           ├── java/              # AccountControllerTest (12 tests)
│           └── resources/         # application-test.yml (in-memory H2, Kafka disabled)
│
└── event-gateway/
    ├── Dockerfile                 # Multi-stage: maven:3.9 build → jre-alpine runtime
    ├── pom.xml
    └── src/
        ├── main/java/com/eventledger/gateway/
        │   ├── client/            # AccountServiceClient (RestClient, circuit breaker, timeout)
        │   ├── config/            # RateLimitFilter, RateLimitProperties, TracingFilter, OpenApiConfig
        │   ├── controller/        # EventController, AuthController, GlobalExceptionHandler
        │   ├── dto/               # EventRequest, EventResponse
        │   ├── entity/            # Event (JPA, unique event_id constraint)
        │   ├── kafka/             # KafkaConfig (topic), TransactionEvent, TransactionEventPublisher
        │   ├── repository/        # EventRepository (paginated findByAccountId)
        │   ├── security/          # JwtAuthFilter, JwtService, JwtProperties, SecurityConfig
        │   └── service/           # EventService (idempotency, pagination, Kafka publish)
        └── test/
            ├── java/              # EventGatewayTest (15 tests, WireMock, @MockBean Kafka)
            └── resources/         # application-test.yml (in-memory H2, fast Kafka timeout)
```

---

## Test Coverage Summary

| Test class | Tests | What is covered |
|---|---|---|
| `EventGatewayTest` | 15 | JWT issue/rejection, protected-endpoint guard, new event 201, duplicate 200, GET by ID, 404, paginated list (chronological order), 3 validation cases (422), trace-ID header, circuit breaker 503, rate limit 429 |
| `AccountControllerTest` | 12 | POST transaction 201, idempotency, CREDIT+DEBIT balance, multi-credit sum, out-of-order events, account summary, API key missing/wrong (401), actuator bypass, blank eventId / negative amount / invalid type (422) |
