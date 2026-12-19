# eKart
<<<<<<< HEAD

eKart is a Java 21 / Spring Boot 4.2.1 event-driven commerce starter, organized as
four independently deployable services in one Gradle multi-project build. PostgreSQL
stores each service's private state; Kafka carries versioned integration events.

## What the application does

A client submits an order to the Order API. Order calculates the price from its own
catalog, then the services coordinate asynchronously: Inventory reserves stock,
Payment authorizes the amount, and Notification records the outcome. The HTTP
request is accepted before the workflow finishes, so an order initially has
`PENDING` status. Poll the Order API to see its eventual `COMPLETED` or `FAILED`
status.

The services bind these local ports (Order and Inventory expose the business REST
endpoints; Payment and Notification are event consumers):

| Service | Local URL | Purpose |
| --- | --- | --- |
| Order | `http://localhost:8081` | Create and retrieve orders |
| Payment | `http://localhost:8082` | Process payment authorization events |
| Inventory | `http://localhost:8083` | Reserve stock; inspect available quantities |
| Notification | `http://localhost:8084` | Process terminal order notifications |

In the local profile, payment approval is simulated and notifications are logged
as simulated; no real charge, email, or SMS is sent.

## Architecture

```text
Client
  | POST /api/v1/orders
  v
Order service -- order-placed.v1 --> Inventory service
       |<-- inventory decision --------|
       +-- payment-authorization-requested.v1 --> Payment service
       |<-- payment decision -------------------|
       +-- order-completed/failed.v1 --> Notification service
       +-- inventory-release-requested.v1 --> Inventory compensation
```

| Module | Responsibility |
| --- | --- |
| `order-service` | Validates and accepts orders, enforces request idempotency, coordinates the order saga |
| `payment-service` | Consumes order events, creates idempotent payment attempts, publishes authorization decisions |
| `inventory-service` | Atomically reserves stock and handles reservation compensation |
| `notification-service` | Consumes terminal order events and durably queues notification records |
| `event-contracts` | Shared, typed event payloads and envelope |
| `event-platform` | Transactional outbox writer/relay, inbox deduplication, and topic names |

Services own separate databases; no service reads another service's tables. Every
database has Flyway migrations. Domain changes and outbound events are committed in
one local transaction. The outbox relay publishes with bounded batches, row leases,
and exponential retry. Consumers store the event ID in an inbox in the same database
transaction as their domain changes. This gives at-least-once delivery with
idempotent effects; it does not claim distributed exactly-once processing. Kafka
listener failures receive bounded retries and are published to a `.DLT` topic; the
DLT must be provisioned, monitored, and replayed deliberately in production.

Payment authorization is requested only after the order service records a successful
inventory reservation; an out-of-stock order is therefore never sent to the payment
gateway. The payment service first durably queues the authorization request, then a
worker calls the gateway outside a database transaction. Worker leases, retry
backoff, and a stable order-ID provider idempotency key protect recovery after
timeouts and process restarts. A production gateway must honor that idempotency key.
The order saga can complete when inventory is reserved and payment is authorized.
Any rejection fails the order. A payment decline after reservation emits a
compensating release request. Order state is eventually consistent and can remain
`PENDING` while services recover.

The order API accepts a SKU and quantity, not a client-supplied total. Order service
prices from its own active product catalog and persists the resulting amount and
currency with the order before publishing it. The initial local catalog contains
`SKU-001` at USD 12.50 and `SKU-002` at USD 9.99. Catalog administration and price
history are deployment-specific integrations and must be added before live sales.

## Local run

Prerequisites: Docker Desktop with the Linux container engine enabled.

```powershell
Copy-Item .env.example .env
docker compose up --build -d
docker compose ps
```

The sample `.env` credentials are for local development only. Replace them before
sharing or exposing this stack. Compose enables the `local` profile, which uses the
development payment adapter and permits unauthenticated local API calls; the service
ports are bound to loopback. Postgres and Kafka data persist in named volumes.

Follow startup logs if needed:

```powershell
docker compose logs -f order-service inventory-service payment-service notification-service
```

### Create an order

The request contains a customer email, SKU, and quantity. Do not send a price:
the Order service calculates it from its catalog. `Idempotency-Key` is required;
repeating the same key and request returns the original order instead of creating
a second one.

```powershell
$order = Invoke-RestMethod `
  -Method Post `
  -Uri "http://localhost:8081/api/v1/orders" `
  -Headers @{ "Idempotency-Key" = "demo-order-0001" } `
  -ContentType "application/json" `
  -Body '{"customerEmail":"buyer@example.com","sku":"SKU-001","quantity":2}'

$order | ConvertTo-Json
```

The API responds with HTTP `202 Accepted` and a JSON order summary similar to:

```json
{
  "orderId": "generated-order-uuid",
  "status": "PENDING",
  "customerEmail": "buyer@example.com",
  "sku": "SKU-001",
  "quantity": 2,
  "amount": 25.00,
  "currency": "USD"
}
```

Prices in the local catalog are USD 12.50 for `SKU-001` and USD 9.99 for
`SKU-002`. Local inventory starts with 100 units of `SKU-001` and 50 of `SKU-002`.

### Follow the order

The workflow is asynchronous; poll with the `orderId` returned above. The order
will typically finish within a few seconds while all services are healthy:

```powershell
$orderId = $order.orderId
Invoke-RestMethod -Uri "http://localhost:8081/api/v1/orders/$orderId" |
  ConvertTo-Json
```

Inspect the current stock count:

```powershell
Invoke-RestMethod -Uri "http://localhost:8083/api/v1/inventory/SKU-001" |
  ConvertTo-Json
```

For the example order, a successful reservation reduces available `SKU-001` stock
from 100 to 98. To view payment and simulated notification processing:

```powershell
docker compose logs -f payment-service notification-service
```

### Order event flow

1. **Order accepted:** Order validates the request, checks the idempotency key,
   calculates the catalog price, then saves the order and an `OrderPlaced` outbox
   event in one database transaction.
2. **Inventory decision:** The outbox relay publishes to Kafka. Inventory atomically
   reserves the requested quantity and emits `InventoryReserved` or
   `InventoryRejected`.
3. **Payment authorization:** An out-of-stock order becomes `FAILED` without
   requesting payment. After a successful reservation, Order emits
   `PaymentAuthorizationRequested`; Payment durably queues it and its worker
   processes it. The local adapter simulates approval.
4. **Outcome and notification:** Once both reservation and authorization succeed,
   Order becomes `COMPLETED`. Any rejection fails the order. A payment decline after
   reservation triggers a compensating inventory release. Notification consumes
   the terminal event and logs a simulated notification locally.

Outbox and inbox records make event publication and consumption recoverable and
idempotent. Because services communicate asynchronously, an order can remain
`PENDING` during recovery; it is not an immediate indication of failure.

Health/readiness endpoints:

* `http://localhost:8081/actuator/health/readiness` (order)
* `http://localhost:8082/actuator/health/readiness` (payment)
* `http://localhost:8083/actuator/health/readiness` (inventory)
* `http://localhost:8084/actuator/health/readiness` (notification)
* `http://localhost:8081/actuator/prometheus` (and corresponding service ports)

Stop with `docker compose down`; persistent local data is kept. To erase local
database and broker data, explicitly remove the `postgres-data` and `kafka-data`
volumes with `docker compose down --volumes`.

## Build and tests

Run the automated test suite and build all service jars:

```powershell
.\gradlew.bat clean test
.\gradlew.bat bootJar
```

The [GitHub Actions CI workflow](.github/workflows/ci.yml) runs `clean test bootJar`,
validates the Compose configuration, starts the local stack, and smoke-tests
successful and insufficient-stock order flows (including idempotent retries) on
pushes and pull requests.

The services are separate Spring Boot applications and can be built individually,
for example `.\gradlew.bat :order-service:bootJar`.

The automated tests are focused unit tests covering server-side catalog pricing,
unknown SKU rejection, the inventory-reservation success/rejection and inbox
deduplication paths, failure of an out-of-stock order without requesting payment,
durable payment authorization queuing, and notification queuing/deduplication.
Run a single module's tests with, for example,
`.\gradlew.bat :order-service:test`.

The Gradle unit tests do not start Kafka or PostgreSQL. The following is a manual
service-to-service smoke test using the local Compose stack (the same success and
insufficient-stock scenarios are also exercised by CI):

1. Start the stack using the steps in [Local run](#local-run) and confirm all
   services are healthy with `docker compose ps`.
2. Submit the sample order. Poll `GET /api/v1/orders/{orderId}` until it reaches
   `COMPLETED`.
3. Check `GET http://localhost:8083/api/v1/inventory/SKU-001`; on a fresh database,
   available stock should be 98 after ordering two units.
4. Submit another order for `SKU-001` with quantity `101` and a new
   `Idempotency-Key`. It should eventually reach `FAILED` without reserving stock
   or requesting payment because the initial stock is 100.
5. Inspect `docker compose logs -f payment-service notification-service` to see
   simulated payment processing and notification delivery for the successful order.

The local payment adapter only simulates approval, and the notification adapter
only logs simulated delivery. This smoke test is not a substitute for provider,
Kafka, database, or production-environment integration tests.

## Configuration and operational notes

Each service supports `EKART_DB_URL`, `EKART_DB_USER` (local Compose uses `ekart`),
`EKART_DB_PASSWORD`,
`KAFKA_BOOTSTRAP_SERVERS`, `SERVER_PORT`, `DB_POOL_SIZE`, `KAFKA_CONCURRENCY`,
`OUTBOX_BATCH_SIZE`, and `OUTBOX_POLL_INTERVAL_MS`. Payment polling also supports
`PAYMENT_POLL_INTERVAL_MS`. Database credentials have no application default;
supply them through a secret manager in deployed environments.

Before production deployment:

1. Implement a payment provider adapter and register it outside the `local`
   profile. Production startup deliberately fails without a provider implementation.
   The adapter must use order ID as the provider idempotency key and implement
   authorization, capture, refunds, timeouts, and reconciliation. The local adapter
   approves every request and is **not** a payment processor.
2. Implement and register a real notification delivery adapter outside the `local`
   profile. Production startup deliberately fails without a provider implementation.
   The notification worker durably queues deliveries, retries failures, and passes
   the event ID as the provider idempotency key. The local adapter only logs a
   simulated notification; it does not send email or SMS.
3. Configure `EKART_SECURITY_ISSUER_URI` and `EKART_SECURITY_AUDIENCE` for every
   non-local service. Non-local profiles enforce JWT issuer and audience validation,
   with `orders:write`, `orders:read`, `inventory:read`, and `metrics:read` scopes
   for their corresponding endpoints. Health probes are public; all other endpoints
   require authentication. Apply TLS and SASL/ACLs to Kafka, and restrict
   actuator/Prometheus access. Compose is a single-node local environment, not an
   HA deployment.
4. Provision Kafka topics and matching `.DLT` topics with production replication,
   retention, partition counts, and ACLs; configure alerting and deliberate replay
   for dead letters and repeated outbox, consumer, database, and notification failures.
5. Add production secrets management, database TLS/backups/restore drills,
   migration rollout policy, PII encryption/retention, rate limits, and dashboards
   for order age, outbox lag, consumer lag, and saga failure rates.

Thus this repository is a runnable, production-oriented foundation with durable
messaging patterns—not a substitute for provider, identity, security, and
multi-zone operations decisions.
=======
eKart - Java 21, Spring Boot 4.2, Apache Kafka, PostgreSQL 15, Docker, Gradle 
>>>>>>> efa1d4e519a34c498efcf3fd901c7585efdc79ca
