# Virtual card API

REST service for issuing virtual cards: create, top up, spend, block and close, with a full transaction history. Built with Java 21, Spring Boot, jOOQ, Flyway, PostgreSQL and Kafka.

**Using it:** [Run](#run) · [API](#api) · [Behaviour](#behaviour) · [Test](#test)

**How and why:** [Code structure](#code-structure) · [Design choices](#design-choices) · [Scaling](#scaling) · [Future enhancements](#future-enhancements-and-extensions) · [Time trade-offs](#time-trade-offs) · [Learning strategy](#learning-strategy)

[TESTING.md](TESTING.md) maps each requirement to the tests that prove it. [docs/PLAN.md](docs/PLAN.md) is the plan the work followed. Where they differ, this README describes the code as it is.

## Run

Needs JDK 21 and Docker with Compose. Docker must be running for every build, because the jOOQ classes are generated from the Flyway migrations on a real PostgreSQL. Ports used: 8080, 5432, 9092, 8081, 9090 and 3000.

```bash
docker compose up -d --wait   # PostgreSQL, Kafka, Prometheus, Grafana, Kafka UI
./mvnw spring-boot:run        # the application, with the local profile

# Optional: about 30 requests per second for 10 minutes, to watch in Grafana
docker run --rm -i --network host grafana/k6:2.4.0 run - < load-test/smoke.js
```

On Docker Desktop, turn on host networking or pass `-e BASE_URL=http://host.docker.internal:8080` to k6. If port 8080 is taken, add `-Dspring-boot.run.arguments=--server.port=8090`. The packaged jar has no default profile, so give it a datasource and `spring.kafka.bootstrap-servers`.

| Tool | URL |
|---|---|
| Swagger UI | http://localhost:8080/swagger-ui/index.html |
| Health and metrics | http://localhost:8080/actuator/health, `/actuator/prometheus` |
| Grafana dashboard (no login) | http://localhost:3000 |
| Prometheus | http://localhost:9090 |
| Kafka UI | http://localhost:8081 |

`docker compose down` stops everything; add `-v` to delete the data.

## API

| Method and path | Purpose | `Idempotency-Key` |
|---|---|---|
| `POST /api/v1/cards` | Create a card | Required |
| `GET /api/v1/cards/{id}` | Card details and balance | |
| `PATCH /api/v1/cards/{id}/status` | Block, unblock or close | |
| `POST /api/v1/cards/{id}/spend` | Spend | Required |
| `POST /api/v1/cards/{id}/top-ups` | Top up | Required |
| `GET /api/v1/cards/{id}/transactions?page=0&size=20` | History, newest first | |

```bash
curl -i localhost:8080/api/v1/cards -H 'Content-Type: application/json' -H "Idempotency-Key: $(uuidgen)" \
  -d '{"cardholderName": "Jane Doe", "initialBalance": 100.00, "currency": "EUR"}'
CARD=<id from the response>

# Run it twice with the same key: same response, charged once
KEY=$(uuidgen)
curl -i localhost:8080/api/v1/cards/$CARD/spend -H 'Content-Type: application/json' -H "Idempotency-Key: $KEY" \
  -d '{"amount": 30.25, "currency": "EUR"}'

curl -i -X PATCH localhost:8080/api/v1/cards/$CARD/status -H 'Content-Type: application/json' -d '{"status": "BLOCKED"}'
curl "localhost:8080/api/v1/cards/$CARD/transactions"
```

Errors use the RFC 9457 problem format:

| Status | Meaning |
|---|---|
| 400 | Invalid request or missing `Idempotency-Key` |
| 404 | Unknown card |
| 409 | Key already used for a different request, or status change not allowed |
| 413 | Request body over 16 KB |
| 422 | Payment declined: `INSUFFICIENT_FUNDS`, `CARD_NOT_ACTIVE`, `CARD_EXPIRED`, `CURRENCY_MISMATCH` or `TOP_UP_NOT_ALLOWED`. The response names the reason and the declined transaction, which is kept in the history |
| 429 | Too many requests; `Retry-After` says when to try again |

Amounts have at most two decimal places and at most 10,000 per request by default (`virtual-card.limits`). History pages hold 20 transactions unless the request asks for up to 100 (`virtual-card.history`). All settings are in `application.yml`.

## Behaviour

**Idempotency.** Creating a card, spending and topping up need an `Idempotency-Key` of up to 255 characters. The same key with the same request returns the original result, including a decline, even if the card has changed since. The same key with a different request, or on another card, is a 409. A key belongs to one operation. Invalid requests, unknown cards and server errors leave the key unused. Of simultaneous duplicates, the primary key lets one win and the others return its result. Keys do not expire yet (see [Time trade-offs](#time-trade-offs)).

**Currency.** Each card holds one currency, `EUR`, `USD` or `GBP`, chosen when it is created (default `EUR`). A payment in another currency is declined with `CURRENCY_MISMATCH`. There are no exchange rates.

**Card types.** A card is `STANDARD` unless the request names another `type`:

| Type | Rules | Behaviour |
|---|---|---|
| `STANDARD` | none | Any number of spends and top-ups |
| `SINGLE_USE` | `NoTopUps`, `ClosesAfterSpend` | Must be created with funds and cannot be topped up. Its first approved spend closes it in the same statement, so of 20 simultaneous spends exactly one is approved |

A type is a list of `CardRule`s. Each rule overrides only the hooks it needs: `declinesSpend`, `declinesTopUp`, `statusAfterSpend` and `requiresInitialBalance`. A hook sees the payment, never the card, so `JooqCardStore` evaluates the rules for every type before the UPDATE and filters on the type column (`type NOT IN (...)`, `CASE WHEN type IN (...) THEN 'CLOSED'`). The rules stay part of the single conditional UPDATE, and the SQL cannot drift from the Java.

- **A type made of existing rules** is one enum constant, and its name in the `ck_card_type` constraint in a new migration.
- **A rule that depends only on the payment,** such as a cap per spend, is one `CardRule` record, a decline reason and its message. No SQL changes.
- **A rule that needs data per card,** such as a merchant lock, needs a column and its own condition in the spend UPDATE. Rules that add up over time, such as a monthly limit, need their own design for concurrency.

**Expiry.** A card expires three years after it is created. From then on payments are declined with `CARD_EXPIRED`, and an hourly job closes expired cards in batches (`virtual-card.expiry`). Instances skip each other's cards with `SKIP LOCKED`.

**Rate limiting.** Each client may send 100 requests at once and 50 per second after that, identified by `X-Api-Key` or else its IP address. All keys from one IP also share a limit ten times higher, because keys are not checked. Bodies over 16 KB are refused and slow connections are closed. `/actuator/health` is not limited. Behind a proxy, add it to `server.tomcat.remoteip.internal-proxies`, so `X-Forwarded-For` is trusted only from there.

**Audit events.** Each new card, spend and top-up, declined ones included, writes an event to `outbox_event` in the same transaction. `OutboxPublisher` sends it to the Kafka topic `card-events`, keyed by card id, at least once and in order per card. Payments do not depend on Kafka: while it is down, events wait in the outbox. `AuditConsumer` writes each event once to `audit_log`; messages it cannot process go to `card-events-dlt`. Events contain no cardholder names. Watch them in Kafka UI, or:

```bash
docker compose exec postgres psql -U virtualcard -c 'SELECT occurred_at, event_type, payload FROM audit_log ORDER BY occurred_at DESC LIMIT 10'
```

**Logs and metrics.** Every response has an `X-Request-Id`, also on each of its log lines. Logs are JSON outside the `local` profile, and never contain cardholder names. Business metrics, counted only after commit:

| Metric (Prometheus name) | Tags |
|---|---|
| `cards_total` | |
| `card_transactions_total` | `type`, `status`, `reason` |
| `card_transaction_duration_seconds` | `type` |
| `idempotent_replays_total` | `operation` |

Spring Boot adds HTTP, connection pool, Kafka and JVM metrics. The Grafana dashboard (`monitoring/`) shows request rates and latency, payment outcomes, pool usage, event throughput and the JVM.

## Test

```bash
./mvnw test     # unit tests (*Test)
./mvnw verify   # unit and integration tests (*IT), with PostgreSQL and Kafka in Testcontainers
```

Docker Compose does not need to be running. [TESTING.md](TESTING.md) explains the test layers and which test proves which rule.

## Code structure

One Maven module, one package per feature, each built as **ports and adapters** (hexagonal):

| Package | Responsibility |
|---|---|
| `card` | Cards, types and rules, status changes, expiry |
| `transaction` | Spends, top-ups and the ledger |
| `idempotency` | Running an action once per key and replaying its result |
| `audit` | Outbox, Kafka publisher and audit consumer |
| `observability` | Request ids, business logs and metrics |
| `common` | Money, error format, request limits, clock |

```
 adapter/in                     application                      adapter/out
 ───────────                    ───────────                      ───────────
 web: controllers,   ──▶   use cases (CardService,    ──▶ port ◀── persistence: Jooq*Store
 filters, DTOs              PaymentService,                         kafka: OutboxPublisher
 kafka: AuditConsumer       AuditRecorder, ...)
                                    │
                                    ▼
                                 domain  (Card, CardRule, Money...: no Spring, SQL or Kafka)
```

Inside a feature:

- **`domain`** holds the business rules and imports nothing from Spring, jOOQ or Kafka.
- **`application`** holds the use cases and their transactions. It depends only on the domain and on its own ports, in `application/port/out`.
- **`adapter/in/...`** drives the application: HTTP in `adapter/in/web`, Kafka in `adapter/in/kafka`.
- **`adapter/out/...`** implements the ports: jOOQ in `adapter/out/persistence`, Kafka in `adapter/out/kafka`.

Scheduled jobs that are business work, `CardExpiryJob` and `OutboxCleanup`, are use cases in `application`, triggered by Spring's scheduler. `OutboxPublisher` is scheduled too, but only relays events to Kafka, so it is an adapter. `observability` holds only adapters, a request filter and a listener for domain events, so it has no sub-packages.

| Port (application) | Contract | Adapter |
|---|---|---|
| `CardStore` | Its `...IfAllowed` methods check and change atomically; this is the concurrency guarantee | `JooqCardStore` |
| `TransactionStore` | Append-only ledger: no update or delete | `JooqTransactionStore` |
| `IdempotencyStore` | Insert fails on a duplicate key, which detects simultaneous duplicates | `JooqIdempotencyStore` |
| `OutboxStore` | Events locked per batch, one per card, oldest first | `JooqOutboxStore`, read by `OutboxPublisher` (Kafka) |
| `AuditLogStore` | Each event stored once | `JooqAuditLogStore` |
| Domain events (Spring's `ApplicationEventPublisher`) | Published inside the transaction | `OutboxWriter`, `InitialLoadRecorder`, and after commit `ActivityListener` |
| `Clock` | The current time | System clock; tests control it |

Each port has one production adapter today. The ports still matter:
- **The use cases are tested without a database,** with the ports mocked (`CardServiceTest`, `PaymentServiceTest`, ...).
- **`transaction` uses `card` through its port,** not through its storage.
- **Each adapter's integration test proves the contract** (`JooqCardStoreIT` and the others), so another implementation would know what it must guarantee.

There are no inbound port interfaces. With one controller per use case they would add a layer without separating anything.

**Adding an external system,** such as a card processor or fraud scoring:
1. Define what the use case needs as a port in `application/port/out`, in domain terms, for example `PaymentAuthoriser.authorise(cardId, amount)` returning an approval or a decline reason.
2. Implement it in `adapter/out/<provider>`, translating the provider's model, with a timeout and a fallback decided in advance.
3. Call it from the use case before the payment transaction, never inside it.
4. Test the use case with a fake, and the adapter against a stub of the provider, for example WireMock.

Dependencies between features point one way:

```
common  ◀──  card  ◀──  transaction  ◀──  audit, observability
              ▲              │
              └─ idempotency ┘   (used by both)
```

`card` knows nothing about payments: it publishes `CardCreatedEvent` inside its transaction, and `transaction` records the initial balance from it. `audit` and `observability` only listen to domain events, so nothing depends on them. This is the line a split into services would follow.

## Design choices

### Balance changes are one conditional UPDATE

```sql
UPDATE card SET balance = balance - :amount
WHERE id = :id AND status = 'ACTIVE' AND expires_at > :now AND currency = :currency AND balance >= :amount
RETURNING balance
```

The check and the change cannot be separated by another request: PostgreSQL makes a concurrent spend wait, then checks its conditions again on the new balance. If no row comes back, the card is read to name the reason, and the payment is recorded as declined. `CHECK (balance >= 0)` is a last safety net.

| Alternative | Why not |
|---|---|
| `SELECT … FOR UPDATE`, then update | Correct too, but an extra round trip with the lock held while Java runs. The better choice once rules no longer fit a `WHERE` clause |
| Optimistic version column | Concurrent spends on one card conflict and retry, so it gets worse exactly when a card is busy |
| Locks in the application | Do not work across instances |

The cost is that the rules exist twice: in the `WHERE` clause, which decides, and in `Card`, which names the reason.

### Other choices

- **Append-only ledger.** `card_transaction` records every payment, declined ones included, and a trigger rejects updates and deletes. `card.balance` is a stored total updated in the same transaction; `LedgerReconciler`, in the test sources, checks the two agree after every concurrency scenario.
- **A decline is a result, not an exception.** An exception would roll back the declined ledger row, the idempotency record and the event. `PaymentService` returns `Approved` or `Declined`.
- **Idempotency is stored with the change it protects,** in the same transaction, so money never moves without the key being recorded. Redis would be faster to look up, but would bring that gap back.
- **jOOQ instead of JPA.** The important statements are SQL: conditional updates with `RETURNING`, `SKIP LOCKED` and `ON CONFLICT`. jOOQ writes them directly and checks them against the schema at compile time; JPA's cached entities work against updates made in the database. The price is Docker for every build.
- **PostgreSQL everywhere,** including tests, because locking, triggers and partial indexes are what the service relies on, and H2 does not reproduce them.
- **An outbox for events,** so an event exists exactly when its change commits, and payments keep working while Kafka is down. For auditing alone an in-process event would do; the outbox is there because other services would build on these events. Debezium could replace the polling publisher later.
- **Money** is a value object with two decimal places and a currency. More decimals are rejected, never rounded, and mixing currencies throws.
- **Card types are an enum of rule lists,** not a class per type: methods on a class would only run in Java after the card is read, but the rules must be part of the UPDATE.
- **`PENDING`** is in the model, as the brief asks, but nothing creates it yet. It is meant for authorise and capture.

## Scaling

A [load test](load-test/README.md) on one laptop, which also ran the database and k6, reached these with 95% of requests under 500 ms and under 1% failures:

| Scenario | Concurrent users | Requests per second |
|---|---|---|
| Mixed reads and payments, 1,000 cards | 8,775 | 8,215 |
| Payments only, 1,000 cards | 7,500 | 5,645 |
| Payments on one card | 450 | 361 |

These are short runs on one machine, not production capacity.

The application keeps no state in memory, so instances can be added behind a load balancer; correctness comes from the database. Rate limits are the exception, counted per instance. The database is the first limit, and I would expect to need these in order:

1. **Connections.** 40 per instance, chosen by the load test. PostgreSQL's default of 100 fits two instances; beyond that, PgBouncer, and fewer round trips per payment.
2. **Table growth.** Expire idempotency keys, and partition `card_transaction` by a hash of the card id.
3. **History reads** on a read replica, with keyset instead of `OFFSET` paging. Payments stay on the primary and never decide from a cache.
4. **Sharding by card id,** since every payment touches one card. Transfers between cards would then need a saga.

Payments on one card run one after another, because each holds the row lock until it commits. That suits a personal card. A card shared by a whole company would need its balance split over several rows, or its payments batched.

## Future enhancements and extensions

**Product.** Per-card controls such as merchant locks and spend caps, stored per card rather than per type. Authorise and capture, using `PENDING`, with available and held balances. Refunds linked to the original payment. Exchange rates recorded on each ledger row.

**External systems.**

| System | How it would connect |
|---|---|
| Card processor or network | Its authorisation request becomes a spend, with its authorisation id as the idempotency key, because processors retry. The single UPDATE answers quickly enough for its deadline. Settlement files are reconciled against the ledger |
| Card data vault | Holds card numbers and CVVs; this service keeps a token and the last four digits, to stay out of most PCI DSS scope |
| Funding source | Top-ups stay `PENDING` until a webhook confirms the funds |
| KYC and identity | A card starts unverified; the cardholder name moves to a customer service |
| Fraud scoring | Called before the payment transaction, with a short timeout and a fallback decided in advance |
| Notifications and client webhooks | New consumers of `card-events`; webhooks signed, retried, and deduplicated by `eventId` |

Every integration sits behind an interface the application owns, so the provider's model never reaches the domain. No network call happens inside the payment transaction, because it would hold the row lock and a connection while waiting. Outgoing calls go through the outbox, incoming ones are deduplicated with the idempotency table, every call has a timeout, retry policy and fallback, and each provider's records are reconciled daily.

**Towards services and events.** I would keep one deployable until teams or load justify more.

1. **Move the audit consumer out.** It only reads the topic and writes its own table.
2. **Add consumers** for notifications, fraud or reporting, each ignoring duplicates. The event format then needs a version and a schema registry; status changes and expiry need events too.
3. **Split cards from the ledger.** The ledger would keep its own copy of the status, updated by events, so a just-blocked card could be charged for a moment. The alternative is a synchronous call, which couples their availability.
4. **Payments through a processor become a saga:** hold as `PENDING`, call, then capture or release, each as a new ledger row.
5. **Double-entry ledger** once money moves between cards, merchants and fees.
6. **Tracing and an API gateway:** OpenTelemetry through HTTP and Kafka headers, and authentication and rate limits counted in one place.
7. **High availability:** a PostgreSQL replica with failover and Kafka with three replicas. Across regions, each card would belong to one region, because its balance needs a single writer.

## Time trade-offs

| Choice | Consequence |
|---|---|
| No authentication | Anyone who can reach the API can use any card. It must not be exposed as it is |
| Idempotency keys never deleted | The table grows, and keeps cardholder names |
| Reconciliation only in tests | A mismatch in production would not be noticed |
| Status changes not audited | The audit log covers cards and payments only |
| Dead-letter topic has no reader | Failed audit messages are logged for manual handling |
| Rate limits in memory | The real limit grows with the number of instances |
| Load tested briefly, on one laptop | Production capacity is unknown |
| No container image, pipeline or alerts | Nothing warns anyone when something goes wrong |

The time went into what is hard to correct later: balances, concurrency, idempotency, the ledger, and their tests. Next, in order: authentication with per-client keys and limits; key expiry and a nightly reconciliation with an alert; faster event publishing for busy cards; events for status changes; a 503 with `Retry-After` when the database is overloaded; a pipeline, image, tracing and alerts.

## Learning strategy

Each new library was compared with alternatives first (see the decision table in [docs/PLAN.md](docs/PLAN.md)), added in the step that needed it with its own tests, tried against the real thing with Testcontainers, and broken on purpose: Kafka stopped, transactions rolled back, requests raced. Surprises were kept as tests:

| Library | What was learned | Where it is handled |
|---|---|---|
| Kafka clients | During an outage, closing the admin client waits a minute by default, delaying retries | Shorter timeouts, found by `KafkaOutageIT` |
| PostgreSQL driver | Error messages quote the whole row, which would log cardholder names | `logServerErrorDetail: false`, checked by `ObservabilityIT` |
| Micrometer | `cards.created` is exported as `cards_total`; Prometheus reserves `_created` | Checked by `ObservabilityIT` |
| Jackson and Spring MVC | An error while reading a body shows as invalid JSON (400), hiding the 413 | `ApiExceptionHandler`, checked by `RequestLimitsIT` |
