# Virtual card API

REST service for issuing virtual cards. Built with Java 21, Spring Boot, jOOQ, Flyway and PostgreSQL.

Cards can be created, topped up, spent from, blocked and closed, with a full transaction history.

**Using it:** [Run](#run) · [API](#api) · [Idempotency](#idempotency) · [Rate limiting](#rate-limiting) · [Card expiry](#card-expiry) · [Logs and metrics](#logs-and-metrics) · [Audit events](#audit-events) · [Test](#test)

**How and why:** [Code structure](#code-structure) · [Design choices](#design-choices) · [Scaling](#scaling) · [Towards microservices and events](#towards-microservices-and-events) · [Time trade-offs](#time-trade-offs) · [Future work](#future-work) · [Learning strategy](#learning-strategy)

[TESTING.md](TESTING.md) maps each requirement to the tests that prove it. [docs/PLAN.md](docs/PLAN.md) is the plan the work followed, one step at a time. Where the two differ, this README describes the code as it is.

## Prerequisites

- JDK 21
- Docker with Docker Compose. Docker must be running for every build, not only for the integration tests (see [Database schema and jOOQ](#database-schema-and-jooq))

- Free ports 8080 (application), 5432 (PostgreSQL), 9092 (Kafka), 8081 (Kafka UI), 9090 (Prometheus) and 3000 (Grafana)

Maven is not required; use the included wrapper, `./mvnw`.

## Run

```bash
# 1. PostgreSQL, Kafka, Prometheus, Grafana and Kafka UI
docker compose up -d --wait

# 2. The application, in its own terminal
./mvnw spring-boot:run

# 3. Optional, in another terminal: a small load of about 30 requests per second for 10 minutes
docker run --rm -i --network host grafana/k6:2.4.0 run - < load-test/smoke.js
```

Then open Grafana at http://localhost:3000 to watch it (see [Dashboards](#dashboards)). The load creates 10 cards, then sends reads, history requests, spends, top-ups and a few repeated requests, under the default rate limits. Declines appear after about two minutes, once cards run low. Stop it with Ctrl+C, or set its length with `-e DURATION=2m`.

On Docker Desktop, turn on host networking in its settings first, or run step 3 as `docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 grafana/k6:2.4.0 run - < load-test/smoke.js`.

If `./mvnw spring-boot:run` fails with "Port 8080 was already in use", another copy of the application is running, for example from the IDE. Stop it, or use another port: `./mvnw spring-boot:run -Dspring-boot.run.arguments=--server.port=8090`.

`spring-boot:run` uses the `local` profile by default, which connects to PostgreSQL and Kafka from `docker-compose.yml`. The packaged jar has no default profile, so configure a datasource and `spring.kafka.bootstrap-servers` when running it.

Check that it is running:

```bash
curl http://localhost:8080/actuator/health
curl http://localhost:8080/actuator/prometheus
```

Docker Compose also starts tools to look inside:

| Tool | URL | Shows |
|---|---|---|
| Grafana | http://localhost:3000 | The application's metrics, live (see [Dashboards](#dashboards)) |
| Prometheus | http://localhost:9090 | The metrics it collects every 5 seconds |
| Kafka UI | http://localhost:8081 | Topics, their messages and the consumer groups |

Stop them all with `docker compose down`. Add `-v` to delete the database as well.

## API

Interactive documentation is at http://localhost:8080/swagger-ui/index.html while the application is running.

| Method and path | Purpose | Idempotency key |
|---|---|---|
| `POST /api/v1/cards` | Create a card | Required |
| `GET /api/v1/cards/{id}` | Card details and balance | |
| `PATCH /api/v1/cards/{id}/status` | Block, unblock or close | |
| `POST /api/v1/cards/{id}/spend` | Spend | Required |
| `POST /api/v1/cards/{id}/top-ups` | Top up | Required |
| `GET /api/v1/cards/{id}/transactions?page=0&size=20` | History, newest first | |

```bash
curl -i http://localhost:8080/api/v1/cards \
  -H 'Content-Type: application/json' -H "Idempotency-Key: $(uuidgen)" \
  -d '{"cardholderName": "Jane Doe", "initialBalance": 100.00, "currency": "EUR"}'

CARD=<id from the response>

# Spend. Run the same command again with the same key: same response, charged once.
KEY=$(uuidgen)
curl -i http://localhost:8080/api/v1/cards/$CARD/spend \
  -H 'Content-Type: application/json' -H "Idempotency-Key: $KEY" \
  -d '{"amount": 30.25, "currency": "EUR"}'

# Top up
curl -i http://localhost:8080/api/v1/cards/$CARD/top-ups \
  -H 'Content-Type: application/json' -H "Idempotency-Key: $(uuidgen)" \
  -d '{"amount": 10.00, "currency": "EUR"}'

# Declined: more than the balance
curl -i http://localhost:8080/api/v1/cards/$CARD/spend \
  -H 'Content-Type: application/json' -H "Idempotency-Key: $(uuidgen)" \
  -d '{"amount": 5000.00, "currency": "EUR"}'

# Declined: not the card's currency
curl -i http://localhost:8080/api/v1/cards/$CARD/spend \
  -H 'Content-Type: application/json' -H "Idempotency-Key: $(uuidgen)" \
  -d '{"amount": 1.00, "currency": "USD"}'

# Block the card. "ACTIVE" unblocks it, "CLOSED" is final.
curl -i -X PATCH http://localhost:8080/api/v1/cards/$CARD/status \
  -H 'Content-Type: application/json' -d '{"status": "BLOCKED"}'

# Balance and history
curl http://localhost:8080/api/v1/cards/$CARD
curl "http://localhost:8080/api/v1/cards/$CARD/transactions?page=0&size=20"
```

A declined payment is kept in the history, and its response names the reason and the transaction:

```json
{
  "type": "urn:virtual-card:problem:payment-declined",
  "title": "Payment declined",
  "status": 422,
  "detail": "The card does not have enough funds",
  "declineReason": "INSUFFICIENT_FUNDS",
  "transactionId": "b2a9…"
}
```

Errors use the RFC 9457 problem format:

| Status | Meaning |
|---|---|
| 400 | Invalid request, unsupported currency or missing `Idempotency-Key` |
| 404 | Unknown card |
| 409 | Key already used for a different request, or status change not allowed |
| 422 | Payment declined: `INSUFFICIENT_FUNDS`, `CARD_NOT_ACTIVE`, `CARD_EXPIRED`, `CURRENCY_MISMATCH` or `TOP_UP_NOT_ALLOWED` |
| 413 | Request body over 16 KB |
| 429 | Too many requests; `Retry-After` says how many seconds to wait |

Amounts have at most two decimal places. The largest amount per request is set by `virtual-card.limits` in `application.yml`, 10,000 by default. The limits are the same number in every currency.

Each card holds one currency, `EUR`, `USD` or `GBP`, chosen when it is created; without one it is `EUR`. Spends and top-ups must name their currency. One in another currency than the card's is declined with `CURRENCY_MISMATCH` and kept in the history, like other declines. There are no exchange rates. Cards, transactions and events all include the currency.

## Idempotency

Creating a card, spending and topping up require an `Idempotency-Key` header, a unique value of up to 255 characters chosen by the client. After a timeout or a lost connection, the client can send the same request with the same key and cannot be charged twice.

- **Same key, same request:** the original result is returned, even if the card has changed since. Requests and results stored before cards had a currency were in euros, and still replay: a EUR amount hashes as it did then, and a stored amount without a currency is read as EUR. A decline is replayed too, so a customer who tops up and tries again needs a new key.
- **Same key, different request:** 409. The comparison covers the operation, the card and the body, so using a key again on another card is also a conflict.
- **Scope:** a key belongs to one operation. The same value can be used once for a spend and once for a top-up. Keys are shared by all callers, because the API has no authentication. With it, they should be scoped to each client.
- **What is remembered:** successes and declines. Invalid requests, unknown cards and server errors leave the key unused.
- **Simultaneous duplicates:** the primary key of `idempotency_key` lets one of them win. The others roll back and return the winner's result.

**Keys do not expire yet.** They are kept forever, so the table grows with every payment, and stored card creations contain the cardholder name. A scheduled job that deletes keys after, say, 24 to 72 hours is future work. The trade-off is that a retry arriving after that would be treated as a new payment, so the period must be longer than any client keeps retrying, and it should be part of the API's contract.

`PATCH …/status` needs no key, because setting the same status twice changes nothing.

## Rate limiting

Each client can send 100 requests at once and 50 per second after that. A client is identified by its `X-Api-Key` header, or by its IP address if it sends none. Beyond the limit it gets a 429. The request was not processed, so it can be repeated with the same `Idempotency-Key`.

API keys are not checked, so anyone could send a new one each time. All keys from one IP address therefore also share a limit, ten times higher. `/actuator/health` is not limited, so health probes keep working.

The limits are under `virtual-card.rate-limit` in `application.yml`.

- **Behind a proxy or load balancer,** add its address to `server.tomcat.remoteip.internal-proxies`. `X-Forwarded-For` is believed only from those addresses, because anyone can send that header. Without it, all clients behind the proxy share one IP address. By default, only the local machine is trusted.
- **With several application instances,** each one counts separately, so the real limit is higher. An API gateway or buckets in Redis, which Bucket4j supports, would share the count.
- **In production,** limits should be tied to authenticated clients. IP addresses are a weak identity: many users can share one, an attacker can use many, and a service that trusts `X-Forwarded-For` from anyone lets a caller pick a new address for every request.

These limits protect against clients that overuse the API. They do not stop a distributed or network-level attack, which has to be handled in front of the application. Request bodies are also limited to 16 KB, and slow or idle connections are closed.

## Card types

A card is created as a `STANDARD` card unless the request names another `type`:

| Type | Behaviour |
|---|---|
| `STANDARD` | Any number of spends and top-ups until it expires or is closed |
| `SINGLE_USE` | Must be created with funds and cannot be topped up (`TOP_UP_NOT_ALLOWED`). Its first approved spend also closes it; any remainder stays on the closed card |

```bash
curl -i http://localhost:8080/api/v1/cards \
  -H 'Content-Type: application/json' -H "Idempotency-Key: $(uuidgen)" \
  -d '{"cardholderName": "Jane Doe", "initialBalance": 25.00, "type": "SINGLE_USE"}'
```

A single-use card is closed by the same statement that takes the money, so two simultaneous spends cannot both be approved: the second waits for the first, then finds the card `CLOSED`. `PaymentServiceIT.singleUseCardApprovesExactlyOneOfManySimultaneousSpends` sends 20 at once. The spend is audited like any other, but the close is not a separate event, as with other status changes.

**How types and rules fit together.** A type is a name for a list of rules. Each rule is one small class in `CardRule`, and overrides only the hooks it needs:

| Hook on `CardRule` | Default | Used by |
|---|---|---|
| `declinesSpend(amount)` | allows | `Card.debit`, and the spend UPDATE, which does not match types whose rules decline it |
| `declinesTopUp(amount)` | allows | `Card.credit`, and the top-up UPDATE, in the same way |
| `statusAfterSpend(status)` | unchanged | `Card.statusAfterSpend`, and the spend UPDATE, which sets that status in the same statement |
| `requiresInitialBalance()` | no | Card creation, which rejects such a card without funds with a 400 |

| Type | Rules |
|---|---|
| `STANDARD` | none |
| `SINGLE_USE` | `NoTopUps`, `ClosesAfterSpend` |

A hook sees the payment, never the card. So `CardRepository` evaluates the rules in Java for every type before the UPDATE runs, and filters on the type column: `type NOT IN (types whose rules decline this payment)`, and `CASE WHEN type IN (...) THEN 'CLOSED' ELSE status END`. The rules and the balance check stay one statement, and the SQL cannot drift from the Java. Payment code never checks for a specific type.

- **A type made of existing rules,** such as a gift card that cannot be topped up but can be spent many times (`NoTopUps` alone), is one new constant listing its rules, and its name added to the `ck_card_type` constraint in a new migration. Nothing else changes.
- **A new rule that depends only on the payment,** such as a cap on each spend, is one new `CardRule` record, a decline reason, and tests. Any type can then list it, and the SQL follows without changes.
- **A rule that needs data stored for each card,** such as a card locked to one merchant, does not fit the hooks, because the answer differs between cards of the same type. It needs the merchant on each spend, a column for the allowed merchant, its own condition in the spend UPDATE, and a decline reason such as `MERCHANT_NOT_ALLOWED`. Real issuers keep such per-card controls apart from the card product, and so would this API.
- **Rules that add up over time,** such as a monthly limit, need a counter updated in the same statement, so they need their own design for concurrency.

## Card expiry

A card can be used until its `expiresAt`, three years after it was created. From that moment spends and top-ups are declined with `CARD_EXPIRED`. An hourly job then sets expired cards to `CLOSED`, in batches. Until it has run, an expired card may still show as `ACTIVE`, but it cannot be used.

The validity, schedule and batch size are under `virtual-card.expiry` in `application.yml`. A new validity applies to new cards only.

With several application instances, the job runs on each of them. That is safe, because they skip each other's cards, but redundant. [ShedLock](https://github.com/lukas-krecan/ShedLock) would limit it to one instance at a time.

## Logs and metrics

Every response has an `X-Request-Id` header, which is also on each log line of that request as `requestId`. Send your own (up to 64 letters, digits, `.`, `_` or `-`) to trace a call across systems; otherwise one is generated.

Logs are plain text in the `local` profile and JSON (Elastic Common Schema) in every other. They cover created cards, payment outcomes, idempotent replays and conflicts, and never include cardholder names.

Metrics are at `/actuator/prometheus`:

| Metric | Prometheus name | Tags |
|---|---|---|
| `cards.created` | `cards_total` (Prometheus reserves the `_created` suffix) | |
| `card.transactions` | `card_transactions_total` | `type`, `status`, `reason` (`NONE` on success) |
| `card.transaction.duration` | `card_transaction_duration_seconds` | `type` |
| `idempotent.replays` | `idempotent_replays_total` | `operation` |

Cards and payments are counted only after their database transaction commits, and replays are not counted again. `card.transactions` covers spends and top-ups, not initial balances. The timer includes replays and failed calls. HTTP requests and the payment timer are also published as histograms, so percentiles can be calculated over several instances.

Spring Boot adds its own metrics, among them `http_server_requests_seconds` per endpoint and status, `hikaricp_connections_*` for the connection pool, Kafka producer and consumer metrics, and JVM memory, threads and CPU.

### Dashboards

Prometheus collects the metrics every 5 seconds from the application on the host, on port 8080, labelled `env=local`. Grafana opens on the dashboard **Virtual card API**, with no login, and refreshes every 5 seconds. It shows:

- requests per second, p95 response time and responses by status, per endpoint
- payments per second by outcome, declines by reason, and payment duration
- database connections in use and waiting, and the time to get one
- events sent to Kafka and read by the audit consumer
- JVM heap, CPU, threads and garbage collection

To see it with some traffic, run the small load from step 3 of [Run](#run).

The configuration is in `monitoring/`, and the dashboard is `monitoring/grafana/dashboards/virtual-card-api.json`. A change made in Grafana is lost when the container is recreated; export it to that file to keep it. Prometheus keeps two days of data, and loses it when its container is recreated. The application needs no exporter, because it serves the Prometheus format itself. Exporters for PostgreSQL and Kafka internals are not included.

## Audit events

Every new card, spend and top-up, including declined ones, also writes an event to the `outbox_event` table in the same database transaction, so an event exists exactly when the change was committed. `OutboxPublisher` then sends it to the Kafka topic `card-events`, with the card id as the key, and sets `published_at` once Kafka has acknowledged it. Events contain no cardholder name.

- **Delivery is at least once.** A crash at the wrong moment can send an event twice, with the same `eventId`.
- **Events of one card are sent in order,** also with several application instances. The price is that each batch holds one event per card, so a very busy card's events are published late (see [the load test](load-test/README.md#audit-events-fall-behind-under-load)).
- **Payments do not depend on Kafka.** If it is down, the application starts and works normally, events wait in the outbox, and publishing is retried with growing pauses of up to a minute.
- **Cleanup:** published events are deleted after 7 days, every night at 03:00.

Settings are under `audit` in `application.yml`. Set `audit.kafka.enabled` to `false` to run without Kafka; events then stay in the outbox.

To watch the events locally, open **Topics → card-events → Messages** in Kafka UI at http://localhost:8081, or use the console consumer:

```bash
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:9092 --topic card-events --from-beginning
```

`AuditConsumer` reads the topic and writes each event to the `audit_log` table. An event that arrives twice is stored once, because the event id is the primary key. A message that cannot be processed goes to the topic `card-events-dlt`: at once if it is invalid, or after about two minutes of retries if the cause may be temporary. Nothing reads that topic automatically; each message there is also logged as an error.

```bash
docker compose exec postgres psql -U virtualcard \
  -c 'SELECT occurred_at, event_type, payload FROM audit_log ORDER BY occurred_at DESC LIMIT 10'
```

## Test

```bash
./mvnw test     # unit tests (*Test)
./mvnw verify   # unit and integration tests (*IT)
```

Both need Docker. The build and the integration tests start their own PostgreSQL and Kafka containers with Testcontainers, so Docker Compose does not need to be running. [TESTING.md](TESTING.md) explains the test layers and which test proves which rule. The results of a load test are kept in [load-test/README.md](load-test/README.md) for reference; its scripts are not included.

## Database schema and jOOQ

Flyway migrations in `src/main/resources/db/migration` define the schema and run when the application starts.

The same scripts drive jOOQ code generation. On each build, `testcontainers-jooq-codegen-maven-plugin` starts a temporary PostgreSQL container, applies the migrations and generates classes into `target/generated-sources/jooq`. After adding a migration, run `./mvnw compile` to regenerate them. The generated code is not committed.

Generating from a real PostgreSQL means the classes match the database the application runs on. The alternative, jOOQ's `DDLDatabase`, needs no Docker but simulates the schema in H2, which is a poor fit for PostgreSQL features such as the trigger that keeps `card_transaction` append-only.

## Code structure

One Maven module, with a package per feature:

| Package | Responsibility |
|---|---|
| `card` | Cards, status changes, expiry |
| `transaction` | Spends, top-ups, the ledger and its reconciliation |
| `idempotency` | Running an action once per key and replaying its result |
| `audit` | Outbox, Kafka publisher and audit consumer |
| `observability` | Request ids, business logs and metrics |
| `common` | Error format, request limits, money rules, clock |

Inside a feature, `api` holds controllers and DTOs, `service` the use cases and transaction boundaries, `domain` the business rules without Spring or SQL, and `persistence` the jOOQ repositories. Services report what happened through domain events (`CardCreatedEvent`, `PaymentRecordedEvent`), so they do not depend on auditing or on the business metrics and logs that listen to them.

Dependencies between features point one way:

```
common  ◀──  card  ◀──  transaction  ◀──  audit, observability
              ▲              │
              └─ idempotency ┘   (used by both)
```

- `card` knows nothing about payments or the ledger. When a card is created it publishes `CardCreatedEvent` inside its transaction, and `transaction` records the initial balance from it (`InitialLoadRecorder`). The card and its ledger row still commit together or not at all.
- `transaction` uses the card, because payments act on cards. The decline reasons belong to the card, because its rules decide them.
- `common` knows no feature. Features extend its `NotFoundException` and `ConflictException`, so one handler turns them into 404 and 409 without importing them.
- `audit` and `observability` only react to events. Nothing depends on them.

This is the line a split into services would follow (see [Towards microservices and events](#towards-microservices-and-events)).

## Design choices

### Balance changes are one conditional UPDATE

A spend is a single statement:

```sql
UPDATE card SET balance = balance - :amount
WHERE id = :id AND status = 'ACTIVE' AND expires_at > :now AND currency = :currency AND balance >= :amount
RETURNING balance
```

The check and the change cannot be separated by another request. When two spends hit the same card, PostgreSQL makes the second wait for the first to commit and then checks its conditions again on the new balance. If no row is returned, the card is read to find the reason, and the payment is recorded as declined.

| Alternative | Why not |
|---|---|
| `SELECT … FOR UPDATE`, then update | Also correct, but takes an extra round trip and holds the lock while Java code runs. The better choice if the rules become too complex for a `WHERE` clause |
| Version column with retries (optimistic) | Concurrent spends on one card conflict and retry, so it gets worse exactly when a card is busy |
| Locks in the application | Do not work across several instances |

The cost is that the rules exist twice: in the `WHERE` clause, which decides, and in `Card`, which names the decline reason. `CHECK (balance >= 0)` in the database is a last safety net.

### The ledger is append-only, and the balance is derived from it

`card_transaction` records every initial balance, spend and top-up, including declined ones. A database trigger rejects updates and deletes, so history cannot be rewritten by a bug. `card.balance` is a stored total, updated in the same transaction, which keeps reads and the balance check fast.

`LedgerReconciler` checks that a card's balance equals the sum of its successful ledger rows. The tests run it after every concurrency scenario. It is not scheduled or exposed; running it nightly over all cards is future work.

### A decline is a result, not an exception

An exception would roll the transaction back, and with it the declined ledger row, the idempotency record and the audit event. `PaymentService` therefore returns `Approved` or `Declined`, and the controller turns a decline into a 422. Exceptions are for cases where nothing should be kept, such as an unknown card.

### Idempotency is stored with the change it protects

The key, a hash of the request and the result are written in the same transaction as the balance. There is no moment at which money has moved but the key is not recorded. A separate store such as Redis would be faster to look up, but would reintroduce that gap.

`IdempotencyService` uses `TransactionTemplate` instead of `@Transactional`. A request that loses the race on a key has to finish rolling back before it can read the winner's result.

### jOOQ instead of JPA

The important statements here are SQL: conditional updates with `RETURNING`, `FOR UPDATE SKIP LOCKED`, and `ON CONFLICT DO NOTHING`. jOOQ expresses them directly, checks them against the schema at compile time, and runs nothing that is not visible in the code. JPA would save some mapping code, but its cached entities and dirty checking work against updates made in the database. The price is that every build needs Docker to generate code.

### PostgreSQL everywhere

Tests use the same PostgreSQL version as local runs. H2 would need no Docker, but locking, triggers and partial indexes are what this service depends on, and H2 does not reproduce them faithfully.

### Audit events go through an outbox

Sending to Kafka from the payment code could lose an event (commit succeeds, send fails) or invent one (send succeeds, transaction rolls back). Writing the event to a table in the same transaction avoids both, and keeps payments working while Kafka is down.

For auditing alone this is more than strictly needed: `card_transaction` already holds every payment, and an in-process Spring event would have been simpler. It is here because reliable events are what other services would build on.

A polling publisher was chosen over change data capture. Debezium can read the same table from PostgreSQL's log with less delay and no polling, but it means running Kafka Connect and a replication slot. The outbox table stays useful if that becomes worthwhile.

### Smaller decisions

- **Money** is a `Money` value object: a `BigDecimal` amount with two decimal places and a currency, stored as `NUMERIC(19,2)` and `CHAR(3)`. More than two decimal places is rejected, never rounded. Adding or comparing two currencies throws, because without exchange rates that is always a bug. Only currencies with two decimal places are supported; JPY (none) or BHD (three) would need the scale to depend on the currency.
- **Currency** belongs to the card and cannot change. A mismatch is declined, not converted, because converting needs a rate source, a spread and a record of the rate used, none of which exist yet. The conditional UPDATE checks the currency too, and a trigger refuses a successful ledger row in another currency than its card's, so the ledger of a card always adds up in one currency. A declined row keeps the currency that was asked for.
- **`PENDING`** exists in the model, as the brief asks, but nothing creates it yet. It is reserved for payments that are authorised first and captured later.
- **Errors** use Spring's `ProblemDetail` with a stable `type`, so clients do not have to parse messages.
- **Expiry** is checked by each payment, so it does not depend on when the expiry job runs.
- **An initial balance of zero** is allowed for a `STANDARD` card. It creates no ledger row, because ledger amounts are always positive.
- **Card types** are an enum, each constant a list of `CardRule`s, rather than a class per type. A class per type would put the behaviour in methods that only run in Java, after the card is read, but the rules must be part of the conditional UPDATE. With a rule per class, a rule is written once and shared, and types stay plain names that map onto a column. Rules see only the payment, which is what lets the SQL be built from them; rules that need per-card data would get their own columns and conditions.

## Scaling

A [load test](load-test/README.md) on one laptop, which also ran the database and k6, found these maximums with 95% of requests under 500 ms and under 1% failures. Each user sends about one request per second, and the rate limits were raised for the test.

| Scenario | Concurrent users | Requests per second |
|---|---|---|
| Mixed reads and payments, 1,000 cards | 8,775 | 8,215 |
| Payments only, 1,000 cards | 7,500 | 5,645 |
| Payments on one card | 450 | 361 |

These are short runs on one machine, not production capacity. The rest of this section is reasoning, except where it mentions the test.

**What already helps.** The application keeps no session or card state in memory, so several instances can run behind a load balancer. Correctness under concurrency comes from the database, not from the application. The publisher and the expiry job use `SKIP LOCKED`, so instances do not block each other or process the same row at the same time. The exception is rate limiting, which each instance counts for itself.

Access to the database is the first limit. Roughly in the order I would expect to need them:

1. **Connection pool.** Each instance uses up to 40 connections, shared by requests and background jobs. The load test chose this size: from 10 to 40, payments per second grew almost in step, and 60 added little more. PostgreSQL accepts 100 by default, so two instances fit. Requests still wait for a connection at the limit, so the next gain is a shorter time per payment, for example fewer round trips to the database. With more instances, PgBouncer in front of PostgreSQL would share connections.
2. **Table growth.** Ledger and idempotency rows are added with every payment. Keys need an expiry. `card_transaction` can be partitioned by a hash of the card id, which suits its main query, the history of one card. Its primary key would then have to include the card id.
3. **History reads.** These can move to a read replica, at the price of a short delay before a payment appears. Balances and payments must stay on the primary. Very deep pages are slow with `OFFSET`; continuing from the last row seen would fix that.
4. **Caching card reads.** A lookup by primary key is already cheap, and a cached balance can be out of date, so this is worth it only if measurements show that reads dominate. Payments must never decide from a cache.
5. **Sharding by card id.** Every payment touches one card, so cards can be spread over several databases. Idempotency keys would have to live on the card's shard, and transfers between cards would need a saga.

**Busy cards.** Payments on different cards do not wait for each other, but payments on one card run one after another, because each holds the row lock until it commits. That is fine for a personal card: the load test reached about 360 payments per second on one card. Its audit events could not keep up, because the publisher sends one event per card at a time. A card shared by a whole company could become a bottleneck, and would need its balance split into several rows, or its payments queued and applied in batches.

## Towards microservices and events

I would keep one deployable until separate teams, or parts with very different load, justify more. The features are already separate packages, and `card-events` is the first contract between them.

1. **Move the audit consumer out.** It only reads the Kafka topic, has its own message class and writes its own table, so it can move without changing payments.
2. **Add consumers.** Notifications, fraud detection or reporting can read the same topic with their own consumer group. Delivery is at least once, so each must ignore events it has seen. At this point the event format needs a schema registry with compatibility rules, for example Avro. Status changes and expiry do not produce events yet and would have to.
3. **Split cards from the ledger.** A card service would own the cardholder, status and expiry. A ledger service would own balances and transactions. Today one SQL statement checks status and balance together. After the split, the ledger would need its own copy of the status, kept up to date by events, so a card that was just blocked could still be charged for a moment. The alternative is a synchronous call, which makes each service depend on the other being up.
4. **Connect external processors.** A payment through a card network cannot share our database transaction. It becomes a saga: reserve the amount and record it as `PENDING`, call the processor, then capture it, or release the money if the call fails or times out. Because the ledger is append-only, the outcome is a new row, not a change to the pending one.
5. **Double-entry ledger.** Once money moves between accounts, such as cards, merchants and fees, each movement should be recorded as matching debits and credits that always add up to zero.

## Time trade-offs

Shortcuts taken to finish in the available time, and what each one means:

| Choice | Consequence |
|---|---|
| No authentication or authorisation | Anyone who can reach the API can use any card. It must not be exposed as it is |
| Rate limits kept in memory | The real limit grows with the number of instances |
| Idempotency keys never deleted | The table grows, and keeps cardholder names |
| Reconciliation only runs in tests | A mismatch in production would not be noticed |
| Status changes are not audited | The audit log covers card creation and payments only |
| No limit on the total balance | Only single amounts are limited |
| Dead-letter topic has no reader | Failed audit messages are logged and need manual handling |
| Load tested briefly, on one laptop | Production capacity and behaviour over hours are unknown. The pool size is right for this laptop, not necessarily for production |
| No container image, pipeline, dashboards or alerts | Metrics are exposed, but nothing collects them |

The time went into the parts that are hard to correct later: balances, concurrency, idempotency and the ledger, and the tests for them.

## Future work

With more time, roughly in this order:

1. Authentication, card ownership, and idempotency keys and rate limits per client.
2. Expiry of idempotency keys, and a nightly reconciliation that raises an alert.
3. Sending several events of one card per batch, still in order, so a busy card's audit events keep up. Also fewer database round trips per payment, and a repeatable load test, run on separate machines and for longer.
4. Audit events for status changes and expiry, and a way to replay dead letters.
5. Kafka as a separate health indicator and a metric for the age of the oldest unpublished event. Today an outage only shows in the logs.
6. A 503 with `Retry-After` when the database is overloaded, instead of a general 500.
7. A build pipeline, a container image, tracing, dashboards and alerts.
8. Product features: more card types such as merchant-locked cards, exchange rates for payments in another currency than the card's, spending limits per card or period, refunds, and authorise and capture.

## Learning strategy

New libraries were adopted in the same way each time:

1. **Compare first.** Alternatives and the reason for each choice were written down before coding (see the decision table in [docs/PLAN.md](docs/PLAN.md)).
2. **One at a time.** Each library arrived in the step that needed it, as a small commit with its own tests, so a problem could only come from one place.
3. **Try it against the real thing.** Testcontainers runs the real PostgreSQL and Kafka, so the tests show how a library behaves and not how a mock was told to.
4. **Break it on purpose.** Failure cases such as Kafka stopping, a transaction rolling back or two requests racing teach more than the normal case.
5. **Keep surprises as tests** where possible, so that an upgrade cannot bring them back unnoticed.

Some behaviour that only showed up this way:

| Library | What was learned | Where it is handled |
|---|---|---|
| Kafka clients | During an outage, closing the admin client waits up to a minute by default, which delayed the publisher's retries | Shorter timeouts in `application.yml`. Found by `KafkaOutageIT`, which sets its own |
| PostgreSQL driver | Error messages quote the whole row, which would have put cardholder names in the log | `logServerErrorDetail: false`, checked by `ObservabilityIT` |
| Micrometer and Prometheus | `cards.created` is exported as `cards_total`, because Prometheus reserves the `_created` suffix | Documented above, checked by `ObservabilityIT` |
| Jackson and Spring MVC | An error thrown while a body is being read is reported as invalid JSON (400) unless it is unwrapped, which hid the 413 | `ApiExceptionHandler`, checked by `RequestLimitsIT` |
