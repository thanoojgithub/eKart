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
| `web-ui` | React storefront, checkout form and asynchronous order-status pages |
| `order-service` | Order API, server-side product catalog, idempotency, checkout state machine and outbox/inbox |
| `inventory-service` | Stock reservation/release, inventory API and outbox/inbox |
| `payment-service` | Durable authorization work queue, payment gateway boundary and outbox/inbox |
| `notification-service` | Durable notification work queue, sender boundary and inbox |
| `event-contracts` | Shared event envelope and typed event payloads |
| `event-platform` | Shared Kafka topic names, transactional outbox/inbox, security and error handling |

The local Compose stack contains one Kafka broker and one PostgreSQL server with
four separate databases: `ekart_order`, `ekart_inventory`, `ekart_payment` and
`ekart_notification`.

### Local Compose services

The following describes the containers declared in [compose.yaml](compose.yaml).
This Compose configuration is for local development:

| Compose service | What it does |
| --- | --- |
| `postgres` | Runs PostgreSQL 17.5 and initializes the four service databases on a new data volume. Database files persist in `postgres-data`; the container is checked with `pg_isready`. No PostgreSQL host port is published. |
| `kafka` | Runs Apache Kafka 4.1.1 as a single-node KRaft broker/controller. Applications connect over the Compose network at `kafka:9092`; host tools use `localhost:9092`, bound to loopback. Broker data persists in `kafka-data`. This is not a replicated production cluster. |
| `order-service` | Runs the order HTTP API, catalog pricing, idempotency and checkout state machine on port `8081`; it uses `ekart_order`. |
| `inventory-service` | Runs stock queries and Kafka consumers that reserve or release stock on port `8083`; it uses `ekart_inventory`. |
| `payment-service` | Runs the Kafka consumer and durable payment-authorization worker on port `8082`; it uses `ekart_payment`. In the local profile its gateway approves authorizations for demonstration. |
| `notification-service` | Runs the Kafka consumer and durable notification worker on port `8084`; it uses `ekart_notification`. In the local profile it records simulated deliveries in logs/database, not through an email or SMS provider. |
| `web-ui` | Builds the React application and serves it with unprivileged Nginx on port `8080`. It proxies same-origin `/api/` requests to `order-service`; the published port is loopback-only. |

All four application containers use the `local` Spring profile, wait for healthy
PostgreSQL and Kafka dependencies, and expose their mapped ports only on the
loopback interface. Each has a readiness health check. The application
containers and the web UI run as non-root users with read-only root
filesystems and a temporary `/tmp` filesystem. The UI health check is
`/healthz`; Spring services use their readiness actuator endpoint.

### Kafka architecture and components

The local `kafka` container is a single Apache Kafka 4.1.1 node configured in
KRaft mode with both broker and controller roles; it does not use ZooKeeper.
Compose configures three listeners:

- `kafka:9092` is the plaintext listener used by application containers on the
  Compose network.
- `kafka:9093` is the controller/quorum listener used by the Kafka node itself;
  it is not published to the host.
- `localhost:9092` is the host-facing listener for local tools. Docker binds it
  to `127.0.0.1`; it is not intended for remote access.

Kafka data is kept in the `kafka-data` volume. Local topic auto-creation is
enabled. Compose configures Kafka's internal offsets and transaction-state topics
with replication factor one; application topics are auto-created using broker
defaults. With only one broker, this local stack has no broker redundancy or
production durability.

The application uses these Kafka components:

| Component | Role in eKart |
| --- | --- |
| Event envelope | Each JSON message includes `eventId`, `eventType`, `occurredAt` and a typed `payload`. |
| Topic and event contracts | Topic names are versioned with `.v1`; shared event records are in `event-contracts`. |
| Transactional outbox | A service stores its business update and outgoing event in its own PostgreSQL transaction. The relay leases pending rows, publishes them with the order ID as the Kafka key, and marks them published after broker acknowledgement. Failed sends are retried with backoff. |
| Consumer groups and inbox | `order-service`, `inventory-service`, `payment-service` and `notification-service` use separate consumer groups. A consumer records the event ID in its database inbox in the same transaction as its business update to deduplicate redeliveries. |
| Producer/consumer settings | Producers use string keys/JSON values, `acks=all` and Kafka producer idempotence. Consumers disable auto-commit, use `read_committed` isolation and acknowledge records after listener processing. Listener concurrency defaults to three and can be configured with `KAFKA_CONCURRENCY`. |
| Listener error handling | Retryable listener failures receive a one-second backoff for three retries before Spring Kafka's dead-letter publisher handles them. Production deployments must provision, monitor and operate the dead-letter topics. |

`acks=all` acknowledges writes according to the topic's in-sync replicas; in
this single-broker local stack it does not provide broker failover or protect
against loss of that broker. Kafka producer idempotence also does not make the
entire database-to-Kafka workflow exactly-once. A crash after Kafka accepts an
event but before its outbox row is marked published can cause a resend, which is
why consumers use the inbox.

### Kafka topics and checkout flow

The `KafkaTopics` constants map the event path between services:

| Topic | Publisher -> consumer | Purpose |
| --- | --- | --- |
| `ekart.order-placed.v1` | Order -> Inventory | Begin stock reservation |
| `ekart.inventory-reserved.v1` | Inventory -> Order | Confirm stock reservation |
| `ekart.inventory-rejected.v1` | Inventory -> Order | Report unavailable/unknown SKU or insufficient stock |
| `ekart.payment-authorization-requested.v1` | Order -> Payment | Request authorization after reservation |
| `ekart.payment-authorized.v1` | Payment -> Order | Report approved authorization |
| `ekart.payment-declined.v1` | Payment -> Order | Report a definite authorization decline |
| `ekart.inventory-release-requested.v1` | Order -> Inventory | Compensate a reserved order after payment decline |
| `ekart.inventory-released.v1` | Inventory -> No current consumer | Report successful inventory compensation |
| `ekart.order-completed.v1` | Order -> Notification | Queue an order-confirmation notification |
| `ekart.order-failed.v1` | Order -> Notification | Queue an order-failure notification |

The checkout crosses Kafka in this order:

1. `order-service` validates the request, calculates price from its catalog and
   commits the `PENDING` order plus an outbox row for `ekart.order-placed.v1`.
2. `inventory-service` consumes that event, conditionally reserves stock and
   publishes either `ekart.inventory-reserved.v1` or
   `ekart.inventory-rejected.v1`.
3. On reservation only, `order-service` writes
   `ekart.payment-authorization-requested.v1`. An inventory rejection fails the
   order without requesting payment.
4. `payment-service` consumes the request into its durable work queue. A separate
   worker calls the configured gateway outside the database transaction and
   publishes `ekart.payment-authorized.v1` or `ekart.payment-declined.v1`.
5. After reservation and authorization, `order-service` publishes
   `ekart.order-completed.v1`. On a definite decline it fails the order and
   publishes both `ekart.inventory-release-requested.v1` and
   `ekart.order-failed.v1`; inventory releases the reservation and publishes
   `ekart.inventory-released.v1`.
6. `notification-service` consumes completed/failed events into its durable
   queue, then invokes its configured sender asynchronously.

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
| Web UI | React 19, TypeScript 7, Vite 8, React Router and OIDC client |
| Messaging | Apache Kafka 4.1.1 in local Compose; Spring Kafka managed by Spring Boot |
| Persistence | PostgreSQL 17.5, Spring JDBC, HikariCP and Flyway |
| API/security | Spring MVC, Jakarta Bean Validation, Spring Security OAuth2 Resource Server/JWT |
| Operations | Spring Boot Actuator, Micrometer Prometheus registry, Docker Compose |
| UI serving | Nginx in a non-root, read-only container; same-origin proxy to the order API |
| Tests | JUnit 5, Mockito, Spring Boot Test, Vitest and Testing Library |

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

### Storefront UI flow

The Compose storefront is available at
[http://localhost:8080](http://localhost:8080). The browser uses the UI and API
on the same origin; Nginx serves the single-page application and forwards `/api/`
requests to `order-service`.

1. Opening the storefront calls `GET /api/v1/catalog`. The endpoint returns only
   active SKU, unit price and currency values. The current catalog has no
   product names, descriptions or image URLs, so the UI displays the real SKU
   and price with decorative artwork; it does not invent product details. The
   UI does not show stock availability.
2. Select a SKU and quantity from 1 to 10,000. The displayed total is an
   estimate for convenience; the browser sends no price or total, and
   `order-service` calculates the authoritative amount from its catalog.
3. In the local Compose profile, enter an email address. No account or payment
   method is collected; the development gateway simulates authorization and
   the notification service records simulated delivery in its logs/database.
   In an OIDC build, sign in and use an account with a verified email claim; the
   UI sends the bearer token and does not send `customerEmail` in the request
   body.
4. Submitting creates a UUID idempotency key and sends
   `POST /api/v1/orders`. The service responds `202 Accepted` with a `PENDING`
   order. The UI navigates to `/orders/{orderId}` and retrieves status from
   `GET /api/v1/orders/{orderId}`. If the POST has an ambiguous network failure,
   Retry order reuses the same key while the page remains loaded; reloading the
   page starts a new submission key.
5. While the status is `PENDING`, the page polls every two seconds, increasing
   the delay up to ten seconds. Polling stops at `COMPLETED` or `FAILED`; a
   temporary status-fetch error can be retried from the page. A failed checkout
   is shown as failed rather than as a confirmation.
6. `COMPLETED` means inventory is reserved and payment is authorized. It does
   not mean that funds were captured or goods were fulfilled. An inventory
   rejection can result in `FAILED` without requesting payment.

### HTTP endpoints

| Service | Endpoint | Purpose |
| --- | --- | --- |
| Order | `GET /api/v1/catalog` | List active SKUs and server-owned unit prices; public for storefront browsing |
| Order | `POST /api/v1/orders` | Submit a checkout; requires `Idempotency-Key` |
| Order | `GET /api/v1/orders/{orderId}` | Read order status and server-calculated amount |
| Inventory | `GET /api/v1/inventory/{sku}` | Read available stock |
| All services | `/actuator/health/readiness` | Readiness probe |
| All services | `/actuator/prometheus` | Prometheus metrics |

Compose binds HTTP ports to loopback: order `8081`, payment `8082`, inventory
`8083`, notification `8084`, and the storefront `8080`. The Kafka host listener
is `localhost:9092`. Open `http://localhost:8080` after the `web-ui` container is
healthy.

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

Run the frontend checks from PowerShell in the repository root:

```powershell
Push-Location .\web-ui
npm.cmd ci
npm.cmd test
npm.cmd run lint
$env:VITE_AUTH_MODE = "local"
npm.cmd run build
Remove-Item Env:VITE_AUTH_MODE
Pop-Location
```

The local Vite development server is available with `npm.cmd run dev` from
`web-ui`; it proxies `/api/` to `http://127.0.0.1:8081`. The local Compose image
explicitly uses demo-only local authentication. Production builds must set
`VITE_AUTH_MODE=oidc`, `VITE_OIDC_AUTHORITY`, and `VITE_OIDC_CLIENT_ID` at build
time. These are public browser settings, not secrets. Configure the OIDC client
with the deployed UI URL as its redirect and logout URI, and configure the
backend issuer, audience and required scopes to match. For example:

```powershell
docker build `
    -f docker/web-ui.Dockerfile `
    --build-arg VITE_AUTH_MODE=oidc `
    --build-arg VITE_OIDC_AUTHORITY=https://identity.example.com `
    --build-arg VITE_OIDC_CLIENT_ID=ekart-browser `
    -t ekart-web-ui:local .
```

The production image still needs TLS termination, a reachable OIDC provider and
the production backend's security configuration; the local Compose profile is
not a production identity setup. The bundled Nginx configuration proxies to
`order-service:8081`; in another deployment environment, make that DNS name
reachable on the UI container's network or adjust
`docker/nginx/default.conf` to the backend's service address.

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

The `web-ui` service waits for `order-service` readiness and has its own
`/healthz` container health check. When it is healthy, open
[http://localhost:8080](http://localhost:8080). The app containers are published
only on loopback.

Use the following PowerShell checks to wait for the four Spring services and the
UI. `docker compose ps` also shows the PostgreSQL and Kafka health checks:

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

$uiReady = $false
for ($attempt = 0; $attempt -lt 30; $attempt++) {
    try {
        $uiHealth = Invoke-WebRequest `
            -UseBasicParsing `
            -Uri "http://localhost:8080/healthz" `
            -TimeoutSec 3
        if ($uiHealth.StatusCode -eq 200 -and $uiHealth.Content.Trim() -eq "ok") {
            $uiReady = $true
            break
        }
    } catch {
        $uiReady = $false
    }
    Start-Sleep -Seconds 2
}
if (-not $uiReady) {
    throw "The eKart storefront did not become ready."
}
```

For a browser smoke run, open the storefront, select an item, enter an email
for local mode, choose a quantity and submit. The order page updates
asynchronously until it shows `COMPLETED` or `FAILED`.

### Run the UI with Vite during frontend development

The Compose deployment above serves the built UI through Nginx. To use Vite's
hot reload instead, first create `.env` as described above, then start the
backend dependencies and services from the repository root:

```powershell
docker compose up -d postgres kafka order-service inventory-service payment-service notification-service
```

With Node.js 22 and npm installed, use a second PowerShell terminal to install
the locked UI dependencies and start the Vite development server:

```powershell
Push-Location .\web-ui
npm.cmd ci
npm.cmd run dev -- --host 127.0.0.1
```

Open [http://localhost:5173](http://localhost:5173). Vite defaults to local
demo authentication in development and proxies `/api/` to
`http://127.0.0.1:8081`. The Compose UI uses the same local-only mode. Do not
use local mode for a production deployment; configure the OIDC build settings
described above.

Inspect service logs with `docker compose logs -f order-service` (replace the
service name as needed). Stop the stack with:

```powershell
docker compose down
```

This preserves the PostgreSQL and Kafka volumes. **To intentionally erase local
database and broker data**, use `docker compose down --volumes`.

## Test cases

The unit tests cover:

- Catalog API ordering and active-product selection; UI catalog parsing, order
  payloads and idempotency headers.
- Storefront checkout data, verified-email gating, idempotent retry after an
  ambiguous network result, and order-status polling/authorization messaging.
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

The GitHub Actions workflow also tests, lints and builds the web UI, then builds
and runs a Docker Compose end-to-end scenario. It checks backend and UI health,
the same-origin catalog proxy, accepted order creation and catalog price,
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
