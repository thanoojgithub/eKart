# eKart

eKart is an event-driven commerce sample built as a Gradle multi-project with four
independently deployable Spring Boot services. Order, inventory, payment, and
notification services own their data in separate PostgreSQL databases and
coordinate through Apache Kafka. The project demonstrates durable asynchronous
workflows; the local profile uses simulated payment and notification adapters.

> **Production scope:** this is a production-oriented foundation, not a turnkey
> commerce platform. Real payment and notification providers, identity and secret
> management, secured Kafka, high-availability infrastructure, and operational
> policies must be supplied and validated before a production deployment.

## Architecture

```text
Client
  | POST /api/v1/orders
  v
Order service -- OrderPlaced --------------------> Inventory service
       ^                                                   |
       | InventoryReserved / InventoryRejected            |
       |                                                   |
       +-- PaymentAuthorizationRequested --> Payment service
       ^                                      |
       | PaymentAuthorized / PaymentDeclined  |
       |                                      |
       +-- OrderCompleted / OrderFailed <-----+
       |                 |
       |                 +--------------------> Notification service
       +-- InventoryReleaseRequested --------> Inventory compensation
```

| Module | Responsibility |
| --- | --- |
| `order-service` | Validates and accepts orders, enforces request idempotency, calculates catalog prices, and coordinates the order saga |
| `inventory-service` | Atomically reserves stock, rejects insufficient stock, and handles reservation compensation |
| `payment-service` | Durably queues idempotent authorization work and publishes payment decisions |
| `notification-service` | Durably queues terminal-order notifications for delivery |
| `event-contracts` | Shared, typed event payloads and event envelope |
| `event-platform` | Transactional outbox writer/relay, inbox deduplication, and Kafka topic names |

Services do not read one another's tables. Each service has a private PostgreSQL
database and Flyway migrations. Domain changes and outbound events are persisted
in the same local transaction. The outbox relay publishes with bounded batches,
leases, and retry backoff. Consumers persist event IDs in an inbox alongside
domain changes, so redelivery is safe. Delivery is **at least once with
idempotent effects**, not distributed exactly-once processing. Listener failures
are retried and eventually routed to a `.DLT` topic; dead-letter topics require
provisioning, monitoring, and deliberate replay procedures in production.

The order API accepts a SKU and quantity, not a client-provided price. The order
service calculates and persists the catalog price before publishing the order.
The sample local catalog contains `SKU-001` (USD 12.50) and `SKU-002` (USD 9.99).
Catalog administration and price history are not included.

## Technology stack

| Area | Technology |
| --- | --- |
| Language/runtime | Java 21 |
| Application framework | Spring Boot 4.2.1, Spring Security |
| Build | Gradle 9.4.1 multi-project build |
| Messaging | Apache Kafka; versioned application event contracts |
| Persistence | PostgreSQL 17.5, JDBC, Flyway migrations |
| Local orchestration | Docker Compose |
| Operations | Spring Boot Actuator, readiness probes, Micrometer Prometheus metrics |
| Tests | JUnit Platform, Spring Boot test dependencies |

## Order lifecycle

1. **Accept:** Order validates the payload and required `Idempotency-Key`, looks
   up the SKU in its catalog, calculates the total, then saves the order and
   `OrderPlaced` outbox event in one database transaction. The API returns
   `202 Accepted`; the order initially has `PENDING` status.
2. **Reserve:** Inventory consumes the event and atomically reserves stock. It
   publishes `InventoryReserved` or `InventoryRejected`.
3. **Authorize:** Only after successful reservation does Order publish
   `PaymentAuthorizationRequested`. An out-of-stock order fails without requesting
   payment. Payment stores work durably before calling its provider outside a
   database transaction. The local adapter simulates approval.
4. **Complete or compensate:** Order completes when inventory is reserved and
   payment is authorized. Any rejection fails the order. A payment decline after
   reservation triggers an inventory-release compensation.
5. **Notify:** Notification consumes terminal order events and queues delivery.
   The local adapter logs a simulated notification and does not send email or SMS.

The workflow is asynchronous and may remain `PENDING` while services recover.
Payment retries use a stable order-ID provider idempotency key; a production
provider must honor it.

## Run locally

### Prerequisites

- Docker Desktop with the Linux container engine enabled
- Git
- Optional for running Gradle commands directly: Java 21

The Docker build uses the Gradle wrapper/toolchain and does not require Java
installed on the host. Compose activates the unauthenticated `local` profile and
publishes application and Kafka ports only on loopback. Its credentials and
single-node settings are for local development.

### Start the stack

Run these commands from the repository root in PowerShell:

```powershell
Copy-Item .env.example .env
docker compose up --build -d
docker compose ps
```

Services and local endpoints:

| Service | Address | Purpose |
| --- | --- | --- |
| Order | `http://localhost:8081` | Create and retrieve orders |
| Payment | `http://localhost:8082` | Internal payment event consumer |
| Inventory | `http://localhost:8083` | Inventory consumer and stock lookup |
| Notification | `http://localhost:8084` | Internal notification event consumer |
| Kafka | `localhost:9092` | Local broker listener |

`docker compose ps` should show the database, broker, and four services running.
Read service logs with:

```powershell
docker compose logs -f order-service inventory-service payment-service notification-service
```

### Create and inspect an order

The `Idempotency-Key` is required. Repeating the same key and payload returns the
original order; reusing the key with a different payload returns HTTP `409`.

```powershell
$order = Invoke-RestMethod `
  -Method Post `
  -Uri "http://localhost:8081/api/v1/orders" `
  -Headers @{ "Idempotency-Key" = "demo-order-0001" } `
  -ContentType "application/json" `
  -Body '{"customerEmail":"buyer@example.com","sku":"SKU-001","quantity":2}'

$order | ConvertTo-Json
```

The response is `202 Accepted`, with an order summary similar to:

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

Use the returned ID to check the eventual order status:

```powershell
$orderId = $order.orderId
Invoke-RestMethod -Uri "http://localhost:8081/api/v1/orders/$orderId" |
  ConvertTo-Json
```

Check available inventory:

```powershell
Invoke-RestMethod -Uri "http://localhost:8083/api/v1/inventory/SKU-001" |
  ConvertTo-Json
```

On a fresh local database, ordering two units of `SKU-001` reduces its available
quantity from 100 to 98. Payment approval and notification delivery are simulated;
inspect `docker compose logs -f payment-service notification-service` to follow
those steps.

### Health and metrics

Each service exposes readiness at
`http://localhost:<service-port>/actuator/health/readiness` and Prometheus metrics
at `http://localhost:<service-port>/actuator/prometheus`. The service ports are
8081 through 8084 as listed above.

### Stop the stack

```powershell
docker compose down
```

This keeps named-volume data. To intentionally remove local PostgreSQL and Kafka
data as well:

```powershell
docker compose down --volumes
```

## Build and tests

Run the unit tests and package every service:

```powershell
.\gradlew.bat clean test bootJar
```

Build or test a single service with, for example:

```powershell
.\gradlew.bat :order-service:test
.\gradlew.bat :order-service:bootJar
```

The unit tests do not start Kafka or PostgreSQL. They cover:

- Catalog-based pricing and rejection of an unknown SKU
- Inventory reservation, insufficient-stock rejection, and inbox deduplication
- Failing an out-of-stock order without requesting payment
- Durable queuing of payment authorization and notifications
- Idempotency behavior in the order workflow

The GitHub Actions [CI workflow](.github/workflows/ci.yml) runs tests and builds,
validates the Compose configuration, starts the local stack, and smoke-tests a
successful order, idempotent replay, key/payload conflict, and insufficient-stock
order. It also checks the dependency license policy.

### Manual end-to-end smoke test

1. Start the stack using the steps above and wait until all four readiness
   endpoints respond successfully.
2. Submit the sample order and poll `GET /api/v1/orders/{orderId}` until it
   reaches `COMPLETED`.
3. Confirm `GET http://localhost:8083/api/v1/inventory/SKU-001` reports 98 units
   on a fresh database.
4. Submit a new order for 101 units of `SKU-001` with a different idempotency
   key. It should eventually reach `FAILED`, and stock should remain unchanged.
5. Inspect the payment and notification logs. The payment adapter should report
   its simulated approval and notification delivery should be logged as simulated.

This local smoke test does not replace provider, Kafka, database, or production
environment integration tests.

## Configuration and production checklist

Each service accepts `EKART_DB_URL`, `EKART_DB_USER`, `EKART_DB_PASSWORD`,
`KAFKA_BOOTSTRAP_SERVERS`, `SERVER_PORT`, `DB_POOL_SIZE`, `KAFKA_CONCURRENCY`,
`OUTBOX_BATCH_SIZE`, and `OUTBOX_POLL_INTERVAL_MS`. Payment polling also supports
`PAYMENT_POLL_INTERVAL_MS`. Database credentials have no application default;
use a secret manager outside local development.

Before deploying beyond a local environment:

1. Implement and register a real payment adapter. Production startup fails without
   one. It must handle authorization, capture, refunds, timeouts, reconciliation,
   and the order-ID idempotency key. The local adapter approves requests and is
   **not** a payment processor.
2. Implement and register a real notification adapter. Production startup fails
   without one. The local adapter only logs simulated delivery.
3. Configure `EKART_SECURITY_ISSUER_URI` and `EKART_SECURITY_AUDIENCE` for every
   non-local service. Non-local profiles validate JWT issuer and audience and
   require endpoint-specific scopes (`orders:write`, `orders:read`,
   `inventory:read`, and `metrics:read`). Health probes are public; secure and
   restrict actuator/Prometheus endpoints as appropriate.
4. Configure Kafka TLS, SASL, ACLs, production topic and `.DLT` replication,
   retention, partitions, monitoring, and deliberate dead-letter replay.
5. Add production secrets management, database TLS, backups and restore drills,
   migration rollout policy, PII encryption and retention, rate limits, and
   dashboards for order age, outbox lag, consumer lag, and saga failures.
6. Replace single-node Compose infrastructure with a deployment-specific
   high-availability design. Pin images by digest and scan images and their OS
   packages before publishing.

## Open-source licensing and dependency review

The eKart project is licensed under [Apache License 2.0](LICENSE). The generated
[third-party dependency report](compliance/THIRD-PARTY-LICENSES.html) lists
dependency versions, available license metadata, and upstream URLs where
available for the application and test runtime configurations. It currently
reports 125 artifacts. The report includes multiple license declarations where
available; do not infer that a package is legally approved merely because the
automated policy check passes.

Regenerate the report and run the allow-list check:

```powershell
.\gradlew.bat checkLicense --no-parallel
```

The recognized-license policy is in
[config/allowed-licenses.json](config/allowed-licenses.json). The current
dependency metadata includes Apache-2.0, BSD-2-Clause, BSD-3-Clause, CC0-1.0,
EPL-2.0, MIT, and packages declaring GPL-2.0-only with the Classpath Exception
and/or LGPL-2.1-only. Some components offer alternatives; inspect each component's
entries and choose and satisfy an applicable license before redistributing.

The Gradle report does **not** cover Maven/Gradle plugin implementation
dependencies, the Gradle wrapper distribution, the JDK, Docker base-image
contents, or operating-system packages installed in images. The Docker images
include Gradle/JDK and Temurin JRE build/runtime layers, plus PostgreSQL and Kafka
images. Review the upstream licenses and notices, generate an image SBOM, and
include applicable third-party notices when distributing images or binaries.
Re-run the report after dependency changes and review newly introduced licenses
and notice obligations; automated metadata may be missing or inaccurate.

No legal opinion is provided. Distribution, deployment, and license compatibility
decisions require review of the exact artifacts and applicable upstream license
texts.
