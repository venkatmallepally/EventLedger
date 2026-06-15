# Event Ledger

A production-grade event ledger built as two Java/Spring Boot microservices. Events (financial transactions) are submitted to a public **Event Gateway**, which authenticates clients, rate-limits traffic, persists events locally, and forwards them to an internal **Account Service** for authoritative balance computation.

---

## Architecture

```
 Client
   │
   │  Bearer JWT
   ▼
┌─────────────────────────────────────────────────────┐
│               Event Gateway  :8000                  │
│                                                     │
│  ┌────────────┐  ┌───────────┐  ┌───────────────┐  │
│  │ Rate-Limit │→ │ JWT Auth  │→ │   REST API    │  │
│  │  (Bucket4j)│  │  Filter   │  │ /auth /events │  │
│  └────────────┘  └───────────┘  └───────┬───────┘  │
│                                         │           │
│  ┌──────────┐    ┌──────────────────┐   │           │
│  │  H2 DB   │←──│   EventService   │←──┘           │
│  │ (events) │    │ (idempotency,    │               │
│  └──────────┘    │  circuit-breaker)│               │
│                  └────────┬─────────┘               │
└───────────────────────────┼─────────────────────────┘
                            │  X-Internal-Api-Key
                            │
┌───────────────────────────▼─────────────────────────┐
│              Account Service  :8001                  │
│                                                      │
│  ┌─────────────┐  ┌────────────────────────────────┐ │
│  │ API-Key     │→ │ AccountService                 │ │
│  │ Filter      │  │ (idempotency, balance via JPQL)│ │
│  └─────────────┘  └──────────┬─────────────────────┘ │
│                              │                        │
│  ┌───────────────────────────▼──────────────────────┐│
│  │           H2 DB (transactions)                   ││
│  └──────────────────────────────────────────────────┘│
└──────────────────────────────────────────────────────┘
```

---

## Tech Stack

| Concern | Technology |
|---|---|
| Language & Framework | Java 17, Spring Boot 3.3.4 |
| Database | H2 (embedded, file-backed) |
| Build | Maven 3.9 (multi-module, wrapper included) |
| Authentication | JWT (jjwt 0.12.6, HS256) — Gateway; API key — Account Service |
| Rate Limiting | Bucket4j 8.10 (per-IP token bucket) |
| Resiliency | Resilience4j circuit breaker |
| Observability | Micrometer Tracing + OpenTelemetry bridge; Logstash JSON logs; X-Trace-Id header |
| Containerisation | Docker multi-stage builds; Docker Compose |
| Tests | Spring Boot Test + MockMvc + WireMock 3.6 |

---

## Quick Start (Docker Compose)

**Prerequisites:** Docker Desktop (or Docker Engine + Compose plugin).

```bash
# Build images and start both services
docker compose up --build

# Watch logs from both services
docker compose logs -f
```

Services are ready when you see `Started ... in X seconds` in both service logs. The gateway health-check polls the account service and Docker Compose waits until it is healthy before starting the gateway.

---

## Running Locally (without Docker)

**Prerequisites:** Java 17 on `PATH`. Maven is not required — the included wrapper (`mvnw.cmd` / `mvnw`) downloads Maven 3.9 on first run.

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

All 27 tests should pass (15 gateway + 12 account-service). Tests use in-memory H2 and WireMock so no external services are required.

---

## API Reference

### Authentication (Event Gateway — `/auth`)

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

Use the returned token as `Authorization: Bearer <jwt>` on all subsequent requests.

---

### Events (Event Gateway — `/events`)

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
| 201 Created | New event accepted and forwarded |
| 200 OK | Duplicate `eventId` — original record returned unchanged |
| 400 / 422 | Validation error (`type` must be `CREDIT` or `DEBIT`, `amount` > 0) |
| 401 | Missing or invalid JWT |
| 429 | Rate limit exceeded (60 req/min per IP) |
| 503 | Account Service unavailable (circuit breaker open) |

#### `GET /events/{eventId}` — Retrieve a single event

```bash
curl http://localhost:8000/events/evt-001 \
  -H "Authorization: Bearer <jwt>"
```

#### `GET /events?account={accountId}` — List events for an account

Events are returned ordered by `eventTimestamp` ascending (insertion order does not matter).

```bash
curl "http://localhost:8000/events?account=acc-alice" \
  -H "Authorization: Bearer <jwt>"
```

---

### Accounts (Account Service — internal, port 8001)

The Account Service is **internal only** and must not be exposed to the public internet. All requests require the `X-Internal-Api-Key` header.

#### `GET /accounts/{accountId}/balance`

```bash
curl http://localhost:8001/accounts/acc-alice/balance \
  -H "X-Internal-Api-Key: internal-secret-key"
```

**Response:**
```json
{ "accountId": "acc-alice", "balance": "470.00", "currency": "USD" }
```

#### `GET /accounts/{accountId}`

Returns balance, total transaction count, and up to 10 most recent transactions.

#### `POST /accounts/{accountId}/transactions`

Called internally by the Event Gateway. Not intended for direct use.

---

## Feature Deep-Dives

### Idempotency

Both services enforce idempotency at two levels:

1. **Database constraint** — `event_id` column has a `UNIQUE` constraint. Concurrent duplicate inserts fail with `DataIntegrityViolationException`, which is caught and converted to a 200 response.
2. **Application check** — `findByEventId` is called before inserting. If the record already exists, the original is returned immediately without touching the Account Service.

### Out-of-order Event Tolerance

Events carry an `eventTimestamp` in the payload (set by the producer, not the server). The gateway stores this as `event_ts` and the account service uses it for sorting:

- `GET /events?account=...` returns events ordered by `event_ts ASC`.
- Balance is computed with a single JPQL aggregate (`SUM(CASE WHEN type='CREDIT' THEN amount ELSE -amount END)`), which is order-independent — the correct balance is always returned regardless of submission order.

### Distributed Tracing

Every response includes an `X-Trace-Id` header. The trace ID is:

1. Generated by Micrometer/OpenTelemetry for each inbound request.
2. Written to SLF4J MDC so every log line for that request carries `"traceId":"<id>"`.
3. Propagated to the Account Service via the `traceparent` header.

JSON log sample:
```json
{
  "@timestamp": "2024-01-15T10:00:00Z",
  "level": "INFO",
  "message": "Event stored eventId=evt-001 accountId=acc-alice ...",
  "service": "event-gateway",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
}
```

### Circuit Breaker

The Event Gateway wraps every call to the Account Service with a Resilience4j circuit breaker (`accountService`):

| State | Trigger | Behaviour |
|---|---|---|
| CLOSED | Normal | Requests pass through |
| OPEN | ≥ 50% failure rate over last 10 calls | All calls immediately return 503 (no HTTP attempt) |
| HALF-OPEN | After 30 s | 3 probe requests; transitions back to CLOSED or OPEN |

When the circuit is open, GET endpoints (`/events/{id}`, `GET /events`) continue to work from the gateway's local database — graceful degradation.

### Rate Limiting

`RateLimitFilter` runs at `@Order(0)`, before JWT authentication, so even unauthenticated abuse is blocked. Each client IP gets an independent token bucket:

- **Capacity / refill:** 60 tokens per 60 seconds (configurable via `app.rate-limit.*`).
- **X-Forwarded-For** is honoured when present (for reverse-proxy deployments).
- Exhausted requests receive `429 Too Many Requests` with a `Retry-After` header.

---

## Environment Variables

| Variable | Default | Description |
|---|---|---|
| `INTERNAL_API_KEY` | `internal-secret-key` | Shared secret between gateway and account service |
| `JWT_SECRET` | `default-dev-secret-...` | HS256 key for JWT signing (must be ≥ 256 bits) |
| `ACCOUNT_SERVICE_URL` | `http://localhost:8001` | Base URL the gateway uses to reach account service |

**Important:** Change `INTERNAL_API_KEY` and `JWT_SECRET` before any non-local deployment. The demo credentials (`admin` / `admin123`) are for development only.

---

## Project Layout

```
EventLedger/
├── pom.xml                        # Parent POM (manages versions, modules)
├── docker-compose.yml
├── README.md
├── account-service/
│   ├── Dockerfile                 # Multi-stage: maven:3.9 build → jre-alpine runtime
│   ├── pom.xml
│   └── src/
│       ├── main/java/com/eventledger/account/
│       │   ├── controller/        # AccountController, GlobalExceptionHandler
│       │   ├── dto/               # TransactionRequest/Response, BalanceResponse, AccountResponse
│       │   ├── entity/            # Transaction (JPA)
│       │   ├── repository/        # TransactionRepository (balance JPQL query)
│       │   ├── security/          # ApiKeyFilter, SecurityConfig
│       │   ├── service/           # AccountService (idempotency, balance)
│       │   └── config/            # TracingFilter
│       └── test/                  # AccountControllerTest (12 tests)
└── event-gateway/
    ├── Dockerfile                 # Multi-stage: maven:3.9 build → jre-alpine runtime
    ├── pom.xml
    └── src/
        ├── main/java/com/eventledger/gateway/
        │   ├── client/            # AccountServiceClient (RestClient + circuit breaker)
        │   ├── config/            # RateLimitFilter, RateLimitProperties, TracingFilter
        │   ├── controller/        # EventController, AuthController, GlobalExceptionHandler
        │   ├── dto/               # EventRequest, EventResponse
        │   ├── entity/            # Event (JPA)
        │   ├── repository/        # EventRepository
        │   ├── security/          # JwtAuthFilter, JwtService, JwtProperties, SecurityConfig
        │   └── service/           # EventService (idempotency, out-of-order)
        └── test/                  # EventGatewayTest (15 tests, WireMock)
```
