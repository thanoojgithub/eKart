# eKart

eKart is a Java 21, Spring Boot 4.2.1, Gradle multi-project application that
demonstrates an event-driven checkout across order, inventory, payment and
notification services. This repository provides a production-oriented foundation
and local end-to-end stack; it is not a turnkey production deployment. See
[docs/architecture.md](docs/architecture.md) for the architecture and production
release gates.

## Architecture

Each service owns its code, business data, database schema and Flyway migrations.
Services communicate through versioned Kafka events rather than querying one
another's databases.

| Module | Responsibility |
| --- | --- |
| `order-service` | Order API, server-side product catalog, idempotency, checkout state machine and outbox/inbox |
| `inventory-service` | Stock reservation/release, inventory API and outbox/inbox |
| `payment-service` | Durable authorization work queue, payment gateway boundary and outbox/inbox |
| `notification-service` | Durable notification work queue, sender boundary and inbox |
| `event-contracts` | Shared event envelope and typed event payloads |
| `event-platform` | Shared Kafka topic names, transactional outbox/inbox, security and error handling |

The local Compose stack contains one Kafka broker and one PostgreSQL server with
four separate databases: `ekart_order`, `ekart_inventory`, `ekart_payment` and
`ekart_notification`.

The event sequence for a checkout is:

1. `order-service` validates the request, calculates price from its own catalog,
   and commits a `PENDING` order with an `OrderPlaced` outbox event.
2. The outbox relay publishes `OrderPlaced`. `inventory-service` consumes it,
   conditionally reserves stock, and publishes either `InventoryReserved` or
   `InventoryRejected`.
3. Only after `InventoryReserved`, `order-service` requests payment authorization.
   An inventory rejection fails the order without requesting payment.
4. `payment-service` durably queues the authorization request. A separate worker
   calls the configured gateway and publishes `PaymentAuthorized` or
   `PaymentDeclined`.
5. The order becomes `COMPLETED` after stock is reserved and payment is
   authorized. A definite payment decline fails the order and requests inventory
   release.
6. `notification-service` queues terminal order events and dispatches them through
   its configured sender.

The outbox makes a service's database change and event record atomic. Consumers
deduplicate event IDs through an inbox. Delivery is at-least-once, not
exactly-once; event consumers and provider adapters must therefore be idempotent.
Payment provider timeouts are treated as unknown outcomes and retried using the
stable order ID as the provider idempotency key.

`COMPLETED` means inventory is reserved and payment is authorized. It does not
mean funds have been captured or goods have been fulfilled. Capture, refunds,
shipment and fulfillment are outside this application's current scope.

## Tech stack

| Area | Technology |
| --- | --- |
| Language/runtime | Java 21 |
| Application framework | Spring Boot 4.2.1 |
| Build | Gradle 9.4.1 multi-project build |
| Messaging | Apache Kafka 4.1.1 in local Compose; Spring Kafka managed by Spring Boot |
| Persistence | PostgreSQL 17.5, Spring JDBC, HikariCP and Flyway |
| API/security | Spring MVC, Jakarta Bean Validation, Spring Security OAuth2 Resource Server/JWT |
| Operations | Spring Boot Actuator, Micrometer Prometheus registry, Docker Compose |
| Tests | JUnit 5, Mockito and Spring Boot Test |

## Run flow

### Local checkout

The local profile is intentionally unauthenticated and is for development only.
It uses a development payment gateway that approves authorizations and a
notification sender that logs simulated deliveries; it does not charge a payment
method or send email/SMS.

Create an order from PowerShell after starting the stack (see [Execution](#execution)):

```powershell
$body = @{
    customerEmail = "buyer@example.com"
    sku = "SKU-001"
    quantity = 2
} | ConvertTo-Json -Compress

$order = Invoke-RestMethod `
    -Method Post `
    -Uri "http://localhost:8081/api/v1/orders" `
    -Headers @{ "Idempotency-Key" = "demo-order-0001" } `
    -ContentType "application/json" `
    -Body $body

$orderId = $order.orderId
for ($attempt = 0; $attempt -lt 60 -and $order.status -eq "PENDING"; $attempt++) {
    Start-Sleep -Seconds 1
    $order = Invoke-RestMethod -Uri "http://localhost:8081/api/v1/orders/$orderId"
}
if ($order.status -eq "PENDING") {
    throw "Order did not reach a terminal status within 60 seconds."
}

$order
```

The create endpoint responds `202 Accepted` with an order initially in `PENDING`.
For the example above, the server-side catalog prices `SKU-001` at USD 12.50 per
unit, so the order amount is USD 25.00. With available stock, the local order
eventually becomes `COMPLETED`. The same idempotency key and same request return
the original order; reusing that key for a different request returns HTTP `409`.
The key is scoped to the customer. Use a new key for each new order.

The local catalog contains `SKU-001` at USD 12.50 and `SKU-002` at USD 9.99.
On a fresh database, initial stock is 100 units of `SKU-001` and 50 of `SKU-002`.
Stock persists in the Compose volume and is reduced by successful reservations.
An order that cannot reserve stock reaches terminal order status `FAILED` (with
an inventory rejection); its stock is not decremented and payment is not
requested.

### HTTP endpoints

| Service | Endpoint | Purpose |
| --- | --- | --- |
| Order | `POST /api/v1/orders` | Submit a checkout; requires `Idempotency-Key` |
| Order | `GET /api/v1/orders/{orderId}` | Read order status and server-calculated amount |
| Inventory | `GET /api/v1/inventory/{sku}` | Read available stock |
| All services | `/actuator/health/readiness` | Readiness probe |
| All services | `/actuator/prometheus` | Prometheus metrics |

Compose binds HTTP ports to loopback: order `8081`, payment `8082`, inventory
`8083`, notification `8084`. The Kafka host listener is `localhost:9092`.

Outside the local profile, the order API requires JWT scopes: `orders:write` for
creation and `orders:read` for reads. The JWT subject owns the order and a
verified `email` claim supplies the notification recipient; the submitted
`customerEmail` is not trusted for authenticated requests. Inventory reads
require `inventory:read`; non-health actuator endpoints require `metrics:read`.

## Execution

Run the following commands from the repository root in PowerShell.

### Build and unit tests

```powershell
.\gradlew.bat clean test bootJar
```

The checked-in wrapper downloads Gradle 9.4.1 and verifies the configured
distribution checksum. An installed Gradle 9.4.1 can also be used:

```powershell
gradle clean test bootJar
```

### Start the local stack

Docker Desktop with its Linux engine enabled is required. Create the local
environment file once; if you already have a customized `.env`, keep it:

```powershell
if (-not (Test-Path .env)) {
    Copy-Item .env.example .env
}
docker compose config --quiet
docker compose up --build -d
docker compose ps
```

Wait until PostgreSQL, Kafka and all four services report healthy:

```powershell
$ports = 8081, 8082, 8083, 8084
$allReady = $false
for ($attempt = 0; $attempt -lt 90; $attempt++) {
    $allReady = $true
    foreach ($port in $ports) {
        try {
            $health = Invoke-RestMethod `
                -Uri "http://localhost:$port/actuator/health/readiness" `
                -TimeoutSec 3
            if ($health.status -ne "UP") {
                $allReady = $false
            }
        } catch {
            $allReady = $false
        }
    }
    if ($allReady) {
        break
    }
    Start-Sleep -Seconds 2
}
if (-not $allReady) {
    throw "One or more eKart services did not become ready."
}
```

Inspect service logs with `docker compose logs -f order-service` (replace the
service name as needed). Stop the stack with:

```powershell
docker compose down
```

This preserves the PostgreSQL and Kafka volumes. **To intentionally erase local
database and broker data**, use `docker compose down --volumes`.

## Test cases

The unit tests cover:

- Server-side price calculation, unknown SKU rejection, idempotency conflicts and
  customer ownership checks.
- JWT identity handling and rejection of requests without a verified email.
- Payment authorization being requested only after inventory reservation;
  out-of-stock orders fail without requesting payment.
- Inventory reservation, insufficient-stock rejection and duplicate-event
  handling.
- Durable payment work queueing, inbox deduplication, persisted provider results
  and retry after transient provider errors.
- Durable notification queueing and duplicate-event handling.
- Production configuration rejecting a missing OIDC issuer, unverified database
  TLS and plaintext Kafka.

The GitHub Actions workflow also builds and runs a Docker Compose end-to-end
scenario. It checks service readiness, accepted order creation and catalog price,
idempotent replay, HTTP `409` for conflicting reuse, eventual order completion,
inventory decrement, insufficient-stock failure without stock decrement, and a
simulated notification.

Run the local unit/build checks with `.\gradlew.bat clean test bootJar`. The
Compose end-to-end scenario is defined in
[.github/workflows/ci.yml](.github/workflows/ci.yml).

## Production deployment boundary

The included Compose setup is a single-node local development stack, not a
high-availability production deployment. The production security profile requires
OIDC issuer/audience configuration, PostgreSQL TLS with `sslmode=verify-full`,
and TLS-protected Kafka. Production payment and notification adapters are not
included; without real `PaymentGateway` and `NotificationSender` beans, those
services fail startup rather than use development fakes.

Before production deployment, integrate and certify the payment and notification
providers; configure OIDC, Kafka TLS/SASL/ACLs and replicated topics; use managed
secrets and least-privilege database accounts; and implement backups, restore
drills, retention, alerting, network policy and target-environment load/failure
testing. See [docs/architecture.md](docs/architecture.md) for the detailed
release gates and consistency guarantees.
