# Virtual card API

A REST service for issuing virtual cards: create a card, top it up, spend from it, block or close it, and see its history. Built with Java 21, Spring Boot, jOOQ, Flyway, PostgreSQL and Kafka.

Commit history: https://github.com/gabrieldimech/virtual-card-api

[Run](#run) · [API](#api) · [Behaviour](#behaviour) · [Testing](#testing) · [Code structure](#code-structure) · [Design choices](#design-choices) · [Scaling](#scaling) · [Evolution](#evolution) · [Time trade-offs](#time-trade-offs) · [Learning strategy](#learning-strategy)

## Run

You need **JDK 21** and **Docker with Compose v2**, running. Maven isn't needed, as `./mvnw` downloads it. Ports 8080 (app), 5432, 9092, 9090 and 3000 must be free. Even `./mvnw test` needs Docker, because the jOOQ classes are generated from the migrations against a real PostgreSQL.

```bash
docker compose up -d --wait   # PostgreSQL, Kafka, Prometheus, Grafana
./mvnw spring-boot:run        # starts the app with the local profile

# Optional: light, steady load for the Grafana dashboards
docker run --rm -i --network host grafana/k6:2.4.0 run - < monitoring/smoke.js
```

[Swagger UI](http://localhost:8080/swagger-ui/index.html) · [Grafana](http://localhost:3000) · [Prometheus](http://localhost:9090) · [Metrics](http://localhost:8080/actuator/prometheus)

`docker compose down -v` stops everything and wipes the data.

## API

| Method and path | Purpose |
|---|---|
| `POST /api/v1/cards` | Create a card* |
| `GET /api/v1/cards/{id}` | Details and balance |
| `PATCH /api/v1/cards/{id}/status` | Block, unblock or close |
| `POST /api/v1/cards/{id}/spend` | Spend* |
| `POST /api/v1/cards/{id}/top-ups` | Top up* |
| `GET /api/v1/cards/{id}/transactions?page=0&size=20` | History, newest first |

\* Requires an `Idempotency-Key` header.

```bash
API=localhost:8080/api/v1/cards
JSON='Content-Type: application/json'

# Create a card and keep its id
CARD=$(curl -s $API -H "$JSON" -H "Idempotency-Key: $(uuidgen)" \
  -d '{"cardholderName": "Jane Doe", "initialBalance": 100.00, "currency": "EUR"}' | grep -o '"id":"[^"]*"' | cut -d'"' -f4)

# Spend twice with the same key: the second call replays the first, and the card is charged once
KEY=$(uuidgen)
curl -siw '\n' $API/$CARD/spend -H "$JSON" -H "Idempotency-Key: $KEY" -d '{"amount": 30.25, "currency": "EUR"}'
curl -siw '\n' $API/$CARD/spend -H "$JSON" -H "Idempotency-Key: $KEY" -d '{"amount": 30.25, "currency": "EUR"}'

# Balance (69.75) and history
curl -sw '\n' $API/$CARD
curl -sw '\n' $API/$CARD/transactions
```

Errors are RFC 9457 problem details:

| Status | When |
|---|---|
| 400 | Invalid request |
| 404 | Unknown card |
| 409 | Idempotency key reused for a different request, or status change not allowed |
| 422 | Payment declined: `INSUFFICIENT_FUNDS`, `CARD_NOT_ACTIVE`, `CARD_EXPIRED`, `CURRENCY_MISMATCH` or `TOP_UP_NOT_ALLOWED` |
| 429 | Rate limited, with a `Retry-After` header |

## Behaviour

- **Idempotency.** The same key and request returns the original result, even a decline. A failed request doesn't use up its key. Keys are kept for 7 days; after that, a repeat counts as a new request.
- **Currency.** Each card holds one currency (`EUR`, `USD` or `GBP`). There's no conversion.
- **Card types.** Cards are `STANDARD` by default. A `SINGLE_USE` card is funded at creation, can't be topped up, and closes on its first approved spend.
- **Expiry.** Cards expire after three years. Payments are declined from that moment, and an hourly job closes expired cards.
- **Rate limiting.** Limits apply per `X-Api-Key`, or per IP without one. Keys from one IP also share a higher limit.
- **Audit.** Card creations and payments, including declines, go through an outbox table to Kafka, and a consumer writes them to `audit_log`. If Kafka is down, payments carry on and events wait.
- **Observability.** Every response has an `X-Request-Id`, which also appears in the JSON logs. Cardholder names are never logged. Business metrics are counted only after commit.

## Testing

```bash
./mvnw test     # unit and web slice tests (*Test)
./mvnw verify   # also integration tests (*IT), with PostgreSQL and Kafka in Testcontainers
```

What worries me most here is money: a wrong balance, a double charge, or a history that doesn't add up. So most tests run real concurrent transactions against a real PostgreSQL, with mocks only for logic that doesn't touch the database.

- **The balance never goes negative.** Of 100 simultaneous spends on a card with funds for 50, exactly 50 succeed.
- **Payments are idempotent.** 20 simultaneous requests with one key charge the card once and get the same response.
- **Only active cards work.** Blocked, closed and expired cards are declined, with their balance untouched.
- **Single-use means single use.** Of 20 simultaneous spends, one is approved.
- **The books balance.** After every concurrency test, each balance must equal the sum of its ledger. A failure mid-payment rolls everything back.
- **Audit events survive.** Events are saved only if the change commits, reach Kafka in order, and are sent after an outage. Duplicates are ignored.

Load was tested manually (see [Scaling](#scaling)). Endurance, multiple instances, database failover and code coverage aren't covered.

## Code structure

The code uses ports and adapters (hexagonal architecture), so business logic knows nothing about HTTP, PostgreSQL or Kafka:

```
REST controllers, Kafka consumer ──▶ application ──▶ ports ◀── jOOQ stores, Kafka publisher
                                          │
                                          ▼
                                       domain
```

It's one Maven module with a package per feature (`card`, `transaction`, `idempotency`, `audit`, `observability`, `common`), organised into:

- `domain`: business rules, with no framework imports.
- `application`: use cases, transaction boundaries and the ports they need (`application/port/out`).
- `adapter/in` and `adapter/out`: web, Kafka and persistence.

Money rules can therefore be tested in milliseconds without a database, and an external system is just a new port and adapter. I left out inbound port interfaces: each controller calls one use case class, so they'd add a layer without separating anything.

The main patterns:

- **Transactional outbox.** An event exists only if its change committed, and payments don't depend on Kafka. This solves a dual write problem.
- **Events for reactions, ports for required steps.** Audit and metrics listen to Spring events, so nothing depends on them. A new card's opening balance must reach the ledger, so it's an explicit call through the `CardLedger` port.
- **Composable card rules.** Each `CardType` is a list of `CardRule`s, so a new type made from existing rules is one enum constant.
- **Results instead of exceptions.** A decline has to be committed, so it's a sealed `Declined` result rather than an exception that rolls back.
- **Value objects.** `Money` rejects extra decimals and refuses to mix currencies.

## Design choices

**Every change to a card happens with the card locked (pessimistic locking).** A payment or status change reads the card with `SELECT … FOR UPDATE`, lets `Card` decide, and saves the result in the same transaction. A second request waits, then sees the card as the first left it. All the rules live in the domain.

**Why a transaction isn't enough.** The transaction makes the balance, ledger row, idempotency record and outbox event commit together. But PostgreSQL's default isolation level, `READ COMMITTED`, still lets two transactions read the same balance. Two €50 spends on a €50 card could both read €50, approve and save €0: a lost update that `CHECK (balance >= 0)` wouldn't catch. With `FOR UPDATE`, the second waits for the first to commit, reads €0 and declines.

The alternatives:

- **`SERIALIZABLE` isolation** would also prevent this, but PostgreSQL aborts one of the conflicting transactions, so the app has to retry.
- **A single conditional UPDATE** is slightly faster, and the service used it before. But rules had to fit in a `WHERE` clause and be repeated in Java to name the decline reason.
- **Optimistic locking** (a version column checked on save) retries most exactly when a card is busiest. Payments on one card really do compete, so waiting beats retrying.
- **Application locks** don't work across instances.

Other decisions:

- `CHECK (balance >= 0)` is a last line of defence.
- The ledger is append-only, enforced by a trigger.
- The idempotency record is saved in the same transaction as the payment, so money can't move without it.
- I chose jOOQ over JPA because the important statements are plain SQL (`FOR UPDATE`, `SKIP LOCKED`), checked against the schema at compile time.

## Scaling

I ran k6 (`monitoring/load.js`) with everything on one laptop and the rate limits raised. These are the most users, each sending about one request per second, with 95% of requests under 500 ms and under 1% failing:

| Scenario | Users | Requests/s | Limited by |
|---|---|---|---|
| Reads and payments, 1,000 cards | 8,775 | 8,200 | Tomcat's connection cap |
| Payments only, 1,000 cards | 6,400 | 5,100 | Database connections |
| Payments on one card | ~300 | ~270 | The card's row lock |

The runs were short, so treat the numbers as rough. After about 2 million payments, every balance matched its ledger. Compared with the conditional UPDATE, the lock costs about 10% across many cards and a quarter on a single card. Audit events fall behind under full load, but none are lost.

**Running a cluster.** Several identical instances would run behind a load balancer, for example as Kubernetes replicas. Any instance can serve any request, because cards, idempotency keys and locks live in PostgreSQL.

- **Shared state.** Rate limits are the only shared state still in memory, so each instance would count separately and a client could exceed its limit. They'd move to a shared store such as Redis, which Bucket4j supports.
- **Scheduled jobs.** Every instance runs them. That's safe today: card expiry, idempotency key cleanup and outbox publishing use `SKIP LOCKED`, and outbox cleanup can safely run twice. I'd still use ShedLock to run expiry and cleanup on one instance at a time, which avoids repeated work. Any future job that isn't safe to run in parallel would need it.
- **Kafka.** Audit consumers share a consumer group, so Kafka splits the partitions between instances.

**The database** runs out first. In order, I'd:

1. Add PgBouncer to share connections.
2. Partition the ledger by card id.
3. Serve history from a read replica, with keyset paging.
4. Shard by card id. Everything a payment touches belongs to one card, so it stays a local transaction on one shard. Card creation would be routed by idempotency key, with an id generated for that shard. 

Sharding doesn't help one very busy card. That would need its balance split into sub-balances.

## Evolution

- **External systems.** A card processor or fraud service would sit behind a port, with timeouts and a fallback, and never be called inside the payment transaction.
- **Microservices and events.** The audit consumer would move out first, since it only reads the topic and writes its own table. New consumers, such as notifications, would need versioned events. Splitting cards from the ledger comes last, at the cost of eventual consistency or a synchronous call. Payments through a real processor would become a saga using the `PENDING` status, with a double-entry ledger.
- **Authorise and capture.** Spends settle instantly today, so one balance is enough. With authorisations, reserved money would be tracked as holds, and new spends checked against the available balance (actual minus holds) under the same row lock. The ledger would still record only captured money.
- **Other product features.** Spending controls, refunds and currency conversion.

## Time trade-offs

I put the time into what's hardest to fix later: balances, concurrency, idempotency, the ledger and their tests. With more time, I'd add:

1. Authentication. Anyone who can reach the API can use any card, so don't expose it as it is.
2. A payment reference from the client, unique in the ledger, so a repeat is refused even after its idempotency key has expired.
3. Ledger reconciliation in production, with an alert.
4. Audit events for status changes, and handling for the dead-letter topic.
5. Rate limits shared across instances.
6. A container image, CI, tracing and alerting.

## Learning strategy

The biggest focus for my learning strategy in this test was on how I would translate the design patterns I am familiar with in other frameworks to work with the tools used in this test. This had to ensure data consistency, code extensibility, reliability and scalability. All considerations are important here, so all the decisions made were intended to balance these ideas without sacrificing one. In some cases as described below, I evaluated the other options available after the first iteration and decided to go for an alternative approach that would sacrifice a small concurrency / performance hit in favor of readable and extensible design.

In my experience, the code design tends to become the main bottleneck over time. As code is added over time, so do new code styles and it is very common to end up working in a code base that is difficult to traverse. At this point, no matter how small a change to the code base, it is extremely easy to introduce an unintended effect. Hence this is the reason I researched a little further on how best to organise the code for a highly concurrent distributed system using the tools available.

Since my recent background with distributed systems was mostly on rigid frameworks such as Akka and Axon, which tend to organise the code in a DDD style out of the box whilst packaging event store and trasnsaction boundaries, I wanted to explore achieving the equivalent using more lightweight and widely adopted tools as the ones used here.

The design evolved one step at a time, as the commit history shows. I started with the domain, database and payments, then added the API, metrics, auditing and expiry around them. Once it all worked, I restructured it to make it easier to extend:

- **The switch to hexagonal architecture.** The code began as features split into API, service, domain and persistence layers, with services calling the jOOQ repositories directly. I untangled `card` and `transaction` so that dependencies go one way, then moved to ports and adapters. The use cases now define the interfaces they need, and the database, Kafka and web code sit in adapters around them.
- **`Money` and composable card rules.** Currency became part of every amount, and card types became sets of reusable rules, so a new type doesn't mean changing the payment code.
- **Business rules moved from SQL to Java.** Payments first used a single conditional `UPDATE`, which was fast and safe. But as the rules grew, they were split between a `WHERE` clause and Java. Now the row is locked, `Card` makes every decision, and SQL only loads and saves. It costs some throughput (see [Scaling](#scaling)), but each rule lives in one place and can be tested without a database.
