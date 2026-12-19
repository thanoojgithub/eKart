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
- Windows PowerShell and `curl.exe` for the copy/paste walkthrough below
- Optional for running Gradle commands directly: Java 21

The Docker build uses the Gradle wrapper/toolchain and does not require Java
installed on the host. Compose activates the unauthenticated `local` profile and
publishes application and Kafka ports only on loopback. Its credentials and
single-node settings are for local development.

### Start the stack

Run these commands from the repository root in PowerShell:

```powershell
if (-not (Test-Path .env)) { Copy-Item .env.example .env }
```

`.env.example` contains a local-only password. Keep `.env` private and never use
the sample password in a shared or production environment. To reproduce the
walkthrough from its original seed data, reset local volumes before starting.
**This permanently deletes local eKart database and broker data:**

```powershell
docker compose down --volumes
```

Start the services:

```powershell
docker compose config --quiet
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
Wait for every readiness probe before sending requests. This PowerShell loop
retries for up to three minutes and throws if a service stays unready:

```powershell
$readinessUrls = @(
  "http://localhost:8081/actuator/health/readiness",
  "http://localhost:8082/actuator/health/readiness",
  "http://localhost:8083/actuator/health/readiness",
  "http://localhost:8084/actuator/health/readiness"
)

foreach ($url in $readinessUrls) {
  $deadline = (Get-Date).AddSeconds(180)
  do {
    & curl.exe --fail --silent $url *> $null
    if ($LASTEXITCODE -eq 0) { break }
    Start-Sleep -Seconds 2
  } while ((Get-Date) -lt $deadline)

  if ($LASTEXITCODE -ne 0) {
    throw "Service did not become ready: $url"
  }
}
```

Read service logs in a separate terminal:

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

The ten unit tests do not start Kafka or PostgreSQL. They cover:

- `OrderServiceTest`: catalog-based pricing and rejection of an unknown SKU.
- `OrderEventsListenerTest`: inventory rejection fails an order without queuing payment.
- `InventoryEventsListenerTest`: reservation success, insufficient-stock rejection,
  and inbox duplicate suppression.
- `PaymentEventsListenerTest`: durable authorization queueing and inbox duplicate
  suppression.
- `OrderNotificationListenerTest`: durable notification queueing and duplicate
  suppression.

The GitHub Actions [CI workflow](.github/workflows/ci.yml) runs tests and builds,
validates the Compose configuration, starts the local stack, and smoke-tests a
successful order, idempotent replay, key/payload conflict, and insufficient-stock
order. It also checks the dependency license policy.

### Manual end-to-end execution and API cases

The following walk-through covers successful orders, idempotency, invalid input,
unknown resources, insufficient stock, exact-stock reservation, and depleted
stock. Reset local volumes using the warning under [Start the stack](#start-the-stack)
first if you need the original seeded quantities. Run these PowerShell blocks
top-to-bottom in the same terminal so variables and helper functions remain
defined.

#### 1. Check seeded stock

```powershell
$stock001 = Invoke-RestMethod -Uri "http://localhost:8083/api/v1/inventory/SKU-001"
$stock002 = Invoke-RestMethod -Uri "http://localhost:8083/api/v1/inventory/SKU-002"
$stock001
$stock002
```

Expected: `SKU-001` has 100 available; `SKU-002` has 50.
The inventory response shape is `{"sku":"SKU-001","available":100}`.

#### 2. Create and poll a successful order

```powershell
$orderUri = "http://localhost:8081/api/v1/orders"
$orderBody = '{"customerEmail":"buyer@example.com","sku":"SKU-001","quantity":2}'
$successKey = "demo-success-0001"

$order = Invoke-RestMethod `
  -Method Post `
  -Uri $orderUri `
  -Headers @{ "Idempotency-Key" = $successKey } `
  -ContentType "application/json" `
  -Body $orderBody

$order | ConvertTo-Json
```

The response is `202 Accepted`, normally showing `PENDING`, the generated
`orderId`, `amount: 25.00`, and `currency: USD`. The service calculates price
from its catalog; clients cannot set a price.

Define a polling helper to wait for `COMPLETED` or `FAILED`:

```powershell
function Wait-ForOrderTerminal {
  param(
    [Parameter(Mandatory = $true)][string]$OrderId,
    [int]$TimeoutSeconds = 120
  )

  $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
  while ((Get-Date) -lt $deadline) {
    $current = Invoke-RestMethod `
      -Uri "http://localhost:8081/api/v1/orders/$OrderId"
    if ($current.status -eq "COMPLETED" -or $current.status -eq "FAILED") {
      return $current
    }
    Start-Sleep -Seconds 2
  }

  throw "Order $OrderId did not reach a terminal state within $TimeoutSeconds seconds."
}

$finalOrder = Wait-ForOrderTerminal -OrderId $order.orderId
$finalOrder | ConvertTo-Json
```

Expected: `COMPLETED`; available `SKU-001` stock drops from 100 to 98.

#### 3. Replay the same request, then try a conflicting request

Repeat the original key and body:

```powershell
$replay = Invoke-RestMethod `
  -Method Post `
  -Uri $orderUri `
  -Headers @{ "Idempotency-Key" = $successKey } `
  -ContentType "application/json" `
  -Body $orderBody

if ($replay.orderId -ne $order.orderId) {
  throw "Idempotent replay returned a different order ID."
}
```

Expected: the original order ID and current state; inventory is not decremented
again. Reuse the key with a changed quantity to verify `409 Conflict`:

```powershell
function Get-HttpStatusCode {
  param([string[]]$CurlArguments)
  $status = & curl.exe --silent --show-error --output NUL --write-out "%{http_code}" @CurlArguments
  if ($LASTEXITCODE -ne 0) {
    throw "curl.exe failed with exit code $LASTEXITCODE."
  }
  return [int]$status
}

$conflictStatus = Get-HttpStatusCode -CurlArguments @(
  "-X", "POST",
  "-H", "Content-Type: application/json",
  "-H", "Idempotency-Key: $successKey",
  "--data-raw", '{"customerEmail":"buyer@example.com","sku":"SKU-001","quantity":3}',
  $orderUri
)
if ($conflictStatus -ne 409) {
  throw "Expected HTTP 409 for a changed idempotent request; got $conflictStatus."
}
```

#### 4. Verify request validation and unknown products

This helper checks HTTP statuses without hiding transport failures:

```powershell
function Get-OrderPostStatus {
  param(
    [Parameter(Mandatory = $true)][string]$Body,
    [AllowNull()][string]$IdempotencyKey
  )

  $curlArguments = @(
    "-X", "POST",
    "-H", "Content-Type: application/json",
    "--data-raw", $Body
  )
  if ($null -ne $IdempotencyKey) {
    if ($IdempotencyKey.Length -eq 0) {
      $curlArguments += @("-H", "Idempotency-Key;")
    } else {
      $curlArguments += @("-H", "Idempotency-Key: $IdempotencyKey")
    }
  }
  $curlArguments += $orderUri
  return Get-HttpStatusCode -CurlArguments $curlArguments
}

$longEmail = "user@" + ((("a" * 63) + ".") * 3) + ("a" * 58)
$longSku = "A" * 65
$longKey = "k" * 129
$malformedJson = '{"customerEmail":'
$longEmailBody = '{"customerEmail":"' + $longEmail + '","sku":"SKU-001","quantity":1}'
$longSkuBody = '{"customerEmail":"buyer@example.com","sku":"' + $longSku + '","quantity":1}'

$validationCases = @(
  [pscustomobject]@{ Name = "missing idempotency key"; Key = $null; Body = $orderBody; Expected = 400 },
  [pscustomobject]@{ Name = "blank idempotency key"; Key = ""; Body = $orderBody; Expected = 400 },
  [pscustomobject]@{ Name = "short idempotency key"; Key = "short"; Body = $orderBody; Expected = 400 },
  [pscustomobject]@{ Name = "idempotency key over 128 characters"; Key = $longKey; Body = $orderBody; Expected = 400 },
  [pscustomobject]@{ Name = "malformed JSON"; Key = "malformed-json-01"; Body = $malformedJson; Expected = 400 },
  [pscustomobject]@{ Name = "missing email"; Key = "missing-email-001"; Body = '{"sku":"SKU-001","quantity":1}'; Expected = 400 },
  [pscustomobject]@{ Name = "blank email"; Key = "blank-email-0001"; Body = '{"customerEmail":"","sku":"SKU-001","quantity":1}'; Expected = 400 },
  [pscustomobject]@{ Name = "invalid email"; Key = "invalid-email-0001"; Body = '{"customerEmail":"not-an-email","sku":"SKU-001","quantity":1}'; Expected = 400 },
  [pscustomobject]@{ Name = "email over 254 characters"; Key = "long-email-00001"; Body = $longEmailBody; Expected = 400 },
  [pscustomobject]@{ Name = "missing SKU"; Key = "missing-sku-0001"; Body = '{"customerEmail":"buyer@example.com","quantity":1}'; Expected = 400 },
  [pscustomobject]@{ Name = "blank SKU"; Key = "blank-sku-000001"; Body = '{"customerEmail":"buyer@example.com","sku":"","quantity":1}'; Expected = 400 },
  [pscustomobject]@{ Name = "invalid SKU syntax"; Key = "invalid-sku-00001"; Body = '{"customerEmail":"buyer@example.com","sku":"BAD/SKU","quantity":1}'; Expected = 400 },
  [pscustomobject]@{ Name = "SKU over 64 characters"; Key = "long-sku-000001"; Body = $longSkuBody; Expected = 400 },
  [pscustomobject]@{ Name = "missing quantity"; Key = "missing-quantity"; Body = '{"customerEmail":"buyer@example.com","sku":"SKU-001"}'; Expected = 400 },
  [pscustomobject]@{ Name = "negative quantity"; Key = "quantity-negative"; Body = '{"customerEmail":"buyer@example.com","sku":"SKU-001","quantity":-1}'; Expected = 400 },
  [pscustomobject]@{ Name = "zero quantity"; Key = "quantity-zero-001"; Body = '{"customerEmail":"buyer@example.com","sku":"SKU-001","quantity":0}'; Expected = 400 },
  [pscustomobject]@{ Name = "quantity over 10000"; Key = "quantity-limit-001"; Body = '{"customerEmail":"buyer@example.com","sku":"SKU-001","quantity":10001}'; Expected = 400 },
  [pscustomobject]@{ Name = "unknown catalog SKU"; Key = "unknown-sku-0001"; Body = '{"customerEmail":"buyer@example.com","sku":"SKU-MISSING","quantity":1}'; Expected = 422 }
)

foreach ($case in $validationCases) {
  $actual = Get-OrderPostStatus -Body $case.Body -IdempotencyKey $case.Key
  Write-Output "$($case.Name): expected $($case.Expected), received $actual"
  if ($actual -ne $case.Expected) {
    throw "Unexpected HTTP status for case '$($case.Name)'."
  }
}
```

Expected: invalid headers or payloads return `400 Bad Request` and create no
order; an unknown/inactive but syntactically valid SKU returns `422 Unprocessable
Entity` and creates no order. Other validated inputs: `customerEmail` must be a
nonblank email of at most 254 characters; SKU must match `[A-Za-z0-9._-]{1,64}`;
quantity must be from 1 to 10,000; an idempotency key must be nonblank and 8–128
characters. Malformed JSON also returns `400`.

#### 5. Check missing resources and malformed order IDs

```powershell
$unknownOrderStatus = Get-HttpStatusCode -CurlArguments @(
  "http://localhost:8081/api/v1/orders/00000000-0000-0000-0000-000000000000"
)
$malformedOrderIdStatus = Get-HttpStatusCode -CurlArguments @(
  "http://localhost:8081/api/v1/orders/not-a-uuid"
)
$unknownInventoryStatus = Get-HttpStatusCode -CurlArguments @(
  "http://localhost:8083/api/v1/inventory/SKU-MISSING"
)

if ($unknownOrderStatus -ne 404) { throw "Expected HTTP 404 for an unknown order." }
if ($malformedOrderIdStatus -ne 400) { throw "Expected HTTP 400 for a malformed order ID." }
if ($unknownInventoryStatus -ne 404) { throw "Expected HTTP 404 for an unknown inventory SKU." }
```

#### 6. Verify insufficient stock and exact-stock behavior

The API permits a quantity of up to 10,000. The maximum is valid input, but
exceeds `SKU-001` stock and must be rejected asynchronously without changing the
remaining 98 units:

```powershell
$maxQuantityOrder = Invoke-RestMethod `
  -Method Post `
  -Uri $orderUri `
  -Headers @{ "Idempotency-Key" = "demo-max-quantity-001" } `
  -ContentType "application/json" `
  -Body '{"customerEmail":"buyer@example.com","sku":"SKU-001","quantity":10000}'
$maxQuantityResult = Wait-ForOrderTerminal -OrderId $maxQuantityOrder.orderId
$stock001 = Invoke-RestMethod -Uri "http://localhost:8083/api/v1/inventory/SKU-001"
if ($maxQuantityResult.status -ne "FAILED" -or $stock001.available -ne 98) {
  throw "Maximum valid quantity should fail for insufficient stock without deduction."
}
```

`SKU-002` has 50 units. Ordering 51 is accepted by the HTTP endpoint, then
asynchronously fails inventory reservation. No stock is deducted and Order does
not request payment:

```powershell
$rejectedOrder = Invoke-RestMethod `
  -Method Post `
  -Uri $orderUri `
  -Headers @{ "Idempotency-Key" = "demo-out-of-stock-0001" } `
  -ContentType "application/json" `
  -Body '{"customerEmail":"buyer@example.com","sku":"SKU-002","quantity":51}'
$rejectedResult = Wait-ForOrderTerminal -OrderId $rejectedOrder.orderId
$stock002 = Invoke-RestMethod -Uri "http://localhost:8083/api/v1/inventory/SKU-002"
if ($rejectedResult.status -ne "FAILED" -or $stock002.available -ne 50) {
  throw "Insufficient-stock order did not fail cleanly or changed inventory."
}
```

Ordering exactly the remaining 50 units should complete and leave zero stock:

```powershell
$exactStockOrder = Invoke-RestMethod `
  -Method Post `
  -Uri $orderUri `
  -Headers @{ "Idempotency-Key" = "demo-exact-stock-0001" } `
  -ContentType "application/json" `
  -Body '{"customerEmail":"buyer@example.com","sku":"SKU-002","quantity":50}'
$exactStockResult = Wait-ForOrderTerminal -OrderId $exactStockOrder.orderId
$stock002 = Invoke-RestMethod -Uri "http://localhost:8083/api/v1/inventory/SKU-002"
if ($exactStockResult.status -ne "COMPLETED" -or $stock002.available -ne 0) {
  throw "An order equal to available stock should complete and leave zero."
}
```

A further order for one unit of the depleted SKU should end `FAILED`; stock
remains zero:

```powershell
$depletedOrder = Invoke-RestMethod `
  -Method Post `
  -Uri $orderUri `
  -Headers @{ "Idempotency-Key" = "demo-depleted-stock-0001" } `
  -ContentType "application/json" `
  -Body '{"customerEmail":"buyer@example.com","sku":"SKU-002","quantity":1}'
$depletedResult = Wait-ForOrderTerminal -OrderId $depletedOrder.orderId
$stock002 = Invoke-RestMethod -Uri "http://localhost:8083/api/v1/inventory/SKU-002"
if ($depletedResult.status -ne "FAILED" -or $stock002.available -ne 0) {
  throw "Order against depleted stock should fail without changing inventory."
}
```

#### 7. Inspect service outcomes and stop

```powershell
docker compose logs --since 5m payment-service notification-service
docker compose down
```

In the `local` profile, payment is always simulated as approved and notification
delivery is logged as simulated; neither a real charge nor an email/SMS is sent.
`docker compose down` keeps the named volumes. To restore seed data for another
run, use `docker compose down --volumes` and then start the stack again.

#### Scenario result matrix

| Case | HTTP response / order result | Expected side effect |
| --- | --- | --- |
| Valid SKU and quantity | `202`, then `COMPLETED` when payment approves | Deducts reserved quantity once |
| Same idempotency key and same request | `202`, same order ID and current state | No duplicate order/reservation |
| Same key with changed request | `409` | No new order |
| Invalid/missing fields or idempotency key | `400` | No order or event |
| Unknown/inactive catalog SKU | `422` | No order or event |
| Quantity exceeds available stock | `202`, then `FAILED` | No stock deduction/payment request |
| Quantity exactly equals available stock | `202`, then `COMPLETED` | Stock becomes zero |
| Unknown order or inventory SKU | `404` | No side effect |
| Malformed order UUID | `400` | No side effect |

#### HTTP endpoint reference

| Method and path | Success | Error cases |
| --- | --- | --- |
| `POST /api/v1/orders` | `202 Accepted`; order starts `PENDING` | `400` validation, `409` idempotency-key conflict, `422` unknown/inactive SKU |
| `GET /api/v1/orders/{orderId}` | `200 OK`; current order state | `400` malformed UUID, `404` order does not exist |
| `GET /api/v1/inventory/{sku}` | `200 OK`; available stock | `404` SKU is not in inventory |

### Cases requiring non-local integration

- The local payment gateway always approves. A decline and compensating inventory
  release cannot be triggered with the supplied adapter; test this with a
  provider-compatible test adapter before release.
- Provider timeouts/exceptions and recovery after process restart require an
  adapter or integration test that can inject those failures.
- Kafka dead-letter routing, PostgreSQL failover/restore, TLS/SASL/ACLs, and
  multi-instance concurrency are not covered by unit tests or single-node Compose.
- Notification delivery is simulated locally. No real email or SMS is sent.

These are limitations of the sample, not successful automated integration-test
results.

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
