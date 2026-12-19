# eKart architecture and implementation plan

## Goal and scope

Build an independently deployable four-service checkout foundation on Java 21,
Spring Boot 4.2.1, Gradle, Kafka and PostgreSQL. The design prioritizes bounded
service ownership, durable event publication, idempotent consumption, recoverable
external operations, and a fail-closed production profile.

It does not claim exactly-once delivery. It does not include real acquiring,
capture/refund, email/SMS, identity-provider, or multi-region implementations.
Those are deployment-specific integrations and release gates, not safe defaults.

## Service and data boundaries

| Module | Owns | Public interface |
| --- | --- | --- |
| `order-service` | Orders, request idempotency, server-side product catalog, saga state, outbox/inbox | Create and retrieve orders |
| `inventory-service` | Stock and per-order reservations, outbox/inbox | Read stock; Kafka handlers reserve/release |
| `payment-service` | Payment authorization attempts, outbox/inbox | Kafka handler and durable provider worker |
| `notification-service` | Notification queue and delivery state, inbox | Kafka handler and durable provider worker |
| `event-contracts` | Versioned-topic payload records and envelope | Shared Java event types |
| `event-platform` | Topic constants, outbox relay/writer, inbox and shared runtime security/error handling | Shared infrastructure library |

Each service connects to its own database. Cross-service queries and shared
business tables are prohibited. Migrations are owned by the service that owns the
data.

## Checkout and compensation flow

1. The client submits `sku` and `quantity` with an `Idempotency-Key`. In the local
   profile, the request also supplies `customerEmail`; in production, customer ID,
   verified email and authorization come from the validated JWT. The order service
   computes price from its catalog (never a client-provided amount) and commits the
   pending order plus `OrderPlaced` in its PostgreSQL transaction.
2. Inventory consumes `OrderPlaced`; inbox claim, conditional stock decrement,
   reservation and `InventoryReserved`/`InventoryRejected` outbox event commit
   atomically.
3. Only after `InventoryReserved`, the order service validates SKU and quantity,
   records the reservation and publishes `PaymentAuthorizationRequested`. A
   rejection fails the order and never requests payment.
4. Payment consumes the authorization command and durably inserts a `PENDING`
   attempt with its inbox claim. A separate worker leases the row, calls the
   provider outside the database transaction, and stores the outcome together with
   `PaymentAuthorized` or `PaymentDeclined` in the outbox.
5. The order service completes after reservation and authorization. On a definite
   payment decline, it fails the order and emits a stock release command in the
   same transaction. Inventory releases only the matching active reservation.
6. Notification consumes terminal order events into a durable queue. A leased
   worker delivers asynchronously and records sent/simulated/failed status.

`COMPLETED` means checkout inventory is reserved and payment is authorized; it
does not mean funds were captured or an item was fulfilled. Capture, shipment and
refund lifecycle are intentionally outside this starter's current scope.

Payment provider timeouts are **unknown outcomes**, not declines. Authorization
attempts retry with the stable order ID as provider idempotency key. A production
provider adapter must guarantee idempotency and expose reconciliation. Without
provider idempotency, a retry after an ambiguous timeout could duplicate an
authorization and this design must not be deployed.

## Delivery and consistency guarantees

* Business state and emitted events share one local PostgreSQL transaction through
  the transactional outbox. Kafka publication is retried and may duplicate.
* Consumers persist `(event_id, consumer_name)` in an inbox in the same transaction
  as their business change. Effects are idempotent for a redelivered event ID.
* Provider calls are outside database transactions. A persisted work row plus a
  lease allows restart recovery; provider-specific idempotency protects the
  unavoidable call/commit ambiguity.
* Order state is eventually consistent. `PENDING` can persist during provider or
  broker outages; operations must alert on age and queue lag.
* Consumer failures retry a bounded number of times, then publish to a dead-letter
  topic. DLTs require production provisioning, retention, ownership, replay and
  alert procedures.

## Security and operations

The `local` profile is intentionally unauthenticated and is selected only by local
Compose. It binds HTTP and Kafka host ports to loopback. Do not expose it.
Local order ownership is derived from the submitted email and is only suitable for
a single-user development stack.

Without `local`, JWT resource-server security is enabled. Startup requires issuer
and audience, a PostgreSQL URL using `sslmode=verify-full`, and TLS-protected Kafka.
API scopes are `orders:write`, `orders:read`, `inventory:read`, and `metrics:read`.
Order reads are also filtered by JWT subject, and creation requires a verified
`email` claim. Health probes are public; other actuator access requires the metrics
scope.
Production must still configure Kafka SASL/ACLs, secret delivery, database
least-privilege accounts, ingress TLS, network policy, backups, retention, alerting,
and topic replication/partitions.

Migration V3 assigns pre-existing orders a `legacy:<order-id>` owner because a JWT
subject cannot be inferred safely from email. Map those rows to real customer IDs
before enabling customer access to migrated orders.

Compose is a single-node development stack, not HA. The local payment gateway
approves every request and the notification sender only logs a simulation. The
production profile has no provider fake: it fails startup until real
`PaymentGateway` and `NotificationSender` beans are supplied.

## Release gates

Do not represent this project as production-ready until all environment-specific
gates are met:

1. Integrate and certify the payment provider (idempotent authorization, capture,
   void/refund, timeouts, reconciliation, PCI scope review).
2. Integrate a notification provider (idempotent dispatch, retries, privacy,
   delivery/bounce handling, suppression).
3. Configure and test OIDC issuer, audience and scopes; restrict health/metrics
   exposure to trusted networks.
4. Provision Kafka with TLS/SASL, ACLs, replication, retention, partitioning and
   DLT operations; test broker loss and consumer rebalances.
5. Provision PostgreSQL with verified TLS, least privilege, backups, restore drills,
   migration rollback/forward policy, inbox/outbox retention and PII retention.
6. Run load, failure-injection, chaos, security, dependency/license and recovery
   tests against target infrastructure; set measurable SLOs and alerts.

## Verification in this repository

`gradle clean test bootJar` compiles and packages all modules and runs focused unit
tests for catalog pricing, idempotency, inventory-first payment ordering, inbox
deduplication and durable queueing. CI additionally runs the local Compose
end-to-end flow. A successful unit/build check alone is not evidence that external
providers or production infrastructure are certified.
