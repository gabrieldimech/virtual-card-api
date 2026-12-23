# Virtual card API

A REST service for issuing virtual cards. You can create a card, top it up, spend from it, block or close it, and see its transaction history. It's built with Java 21, Spring Boot, jOOQ, Flyway, PostgreSQL and Kafka.

[Run](#run) · [API](#api) · [Behaviour](#behaviour) · [Testing](#testing) · [Code structure](#code-structure) · [Design choices](#design-choices) · [Scaling](#scaling) · [Evolution](#evolution) · [Time trade-offs](#time-trade-offs) · [Learning strategy](#learning-strategy)

## Run

You need JDK 21 and Docker. Docker has to be running for any build, even `./mvnw test`, because the jOOQ classes are generated from the Flyway migrations against a real PostgreSQL.

```bash
docker compose up -d --wait   # PostgreSQL, Kafka, Prometheus, Grafana
./mvnw spring-boot:run        # starts the app with the local profile

# Optional: a light, steady load so the Grafana dashboards have something to show
docker run --rm -i --network host grafana/k6:2.4.0 run - < monitoring/smoke.js
```

Once it's up:

- Swagger UI: http://localhost:8080/swagger-ui/index.html
- Grafana: http://localhost:3000
- Prometheus: http://localhost:9090
- Metrics: http://localhost:8080/actuator/prometheus

`docker compose down -v` stops everything and wipes the data.

## API

| Method and path | Purpose | `Idempotency-Key` |
|---|---|---|
| `POST /api/v1/cards` | Create a card | Required |
| `GET /api/v1/cards/{id}` | Card details and balance | |
| `PATCH /api/v1/cards/{id}/status` | Block, unblock or close | |
| `POST /api/v1/cards/{id}/spend` | Spend | Required |
| `POST /api/v1/cards/{id}/top-ups` | Top up | Required |
| `GET /api/v1/cards/{id}/transactions?page=0&size=20` | History, newest first | |

With the app running, you can paste this into a terminal to try the main flows:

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

# Block the card, then try to spend: declined with 422 CARD_NOT_ACTIVE
curl -siw '\n' -X PATCH $API/$CARD/status -H "$JSON" -d '{"status": "BLOCKED"}'
curl -siw '\n' $API/$CARD/spend -H "$JSON" -H "Idempotency-Key: $(uuidgen)" -d '{"amount": 5.00, "currency": "EUR"}'

# Balance (69.75) and history, including the declined spend
curl -sw '\n' $API/$CARD
curl -sw '\n' $API/$CARD/transactions
```

Errors come back as RFC 9457 problem details:

| Status | When |
|---|---|
| 400 | Invalid request |
| 404 | Unknown card |
| 409 | Idempotency key reused for a different request, or a status change that isn't allowed |
| 422 | Payment declined: `INSUFFICIENT_FUNDS`, `CARD_NOT_ACTIVE`, `CARD_EXPIRED`, `CURRENCY_MISMATCH` or `TOP_UP_NOT_ALLOWED`. The declined transaction still shows up in the history |
| 429 | Rate limited, with a `Retry-After` header |

Amount limits and page sizes can be changed in `application.yml`.

## Behaviour

**Idempotency.** Sending the same key with the same request gives back the original result, even if it was a decline. The same key with a different request, or on a different card, gets a 409. If a request fails, the key isn't used up and can be retried.

**Currency.** Each card holds a single currency (`EUR`, `USD` or `GBP`). A payment in any other currency is declined. There's no currency conversion.

**Card types.** Cards are `STANDARD` by default. A `SINGLE_USE` card has to be funded when it's created, can't be topped up, and closes on its first approved spend. Each type is made up of `CardRule`s, which `Card` checks while the card is locked, so they still hold when requests race each other.

**Expiry.** Cards expire three years after creation. Payments are declined from that moment, and an hourly job closes expired cards, using `SKIP LOCKED` so several instances don't trip over each other.

**Rate limiting.** Limits apply per `X-Api-Key`, or per IP when there's no key. All keys from one IP also share a higher limit. Slow connections are cut off after 10 seconds.

**Audit.** Every card creation and payment, including declines, is written to an outbox table in the same transaction. A publisher sends these events to the Kafka topic `card-events`, keyed by card id, and a consumer writes them to `audit_log`. Messages that can't be processed go to `card-events-dlt`. If Kafka is down, payments carry on and the events wait in the outbox.

**Observability.** Every response gets an `X-Request-Id`, which also appears on its log lines. Logs are JSON and never include cardholder names. The business metrics are `cards_total`, `card_transactions_total`, `card_transaction_duration_seconds` and `idempotent_replays_total`, and they're only counted once the transaction commits.

## Testing

```bash
./mvnw test     # unit and web slice tests (*Test)
./mvnw verify   # also runs the integration tests (*IT), with PostgreSQL and Kafka in Testcontainers
```

What worries me most in a service like this is money: a wrong balance, a double charge, or a history that doesn't add up. So most of the tests run real transactions and real concurrency against a real PostgreSQL. I only used mocks for logic that doesn't touch the database.

| Layer | What it checks | Examples |
|---|---|---|
| Unit | Domain rules, and use cases with their ports mocked | `CardTest`, `MoneyTest`, `PaymentServiceTest` |
| Web slice | Validation, status codes, error format, rate limits | `CardControllerTest`, `RateLimitFilterTest` |
| Persistence | Each port's contract against the real schema | `JooqCardStoreIT`, `JooqTransactionStoreIT` |
| Integration | Commits, rollbacks, constraints, concurrency | `PaymentServiceIT`, `CardServiceIT`, `SchemaIT`, `CardExpiryIT` |
| HTTP and Kafka | The running app, publishing, consuming, outages | `VirtualCardApiIT`, `ObservabilityIT`, `KafkaOutageIT` |

The main business rules and how they're tested:

- **The balance never goes negative.** 100 spends are fired at once at a card with funds for 50. Exactly 50 go through and the balance ends at zero. There's also a `CHECK` constraint as a last line of defence, tested in `SchemaIT`.
- **Payments are idempotent.** 20 simultaneous requests with the same key charge the card once, and all 20 get the same response. Card creation is tested the same way.
- **Only active cards can be used.** Blocked, closed and expired cards are declined, and their balance is left untouched.
- **Single-use cards really are single use.** Out of 20 simultaneous spends, exactly one is approved.
- **The books balance.** After every concurrency test, `LedgerReconciler` checks that each card's balance equals the sum of its ledger. A failure halfway through a payment rolls back everything.
- **Audit events.** An event is saved only if its change commits, and events reach Kafka in order. Payments keep working through a Kafka outage, and the events are sent once it's back. Kafka can deliver the same event twice, so the consumer ignores an event id it has already stored.
- **Expiry.** The tests move the clock forward rather than waiting.

What isn't tested automatically: load (see [Scaling](#scaling) for the manual runs), long endurance runs, multiple running instances, database failover, and code coverage.

## Code structure

### Hexagonal architecture

The code is organised as ports and adapters (hexagonal architecture). The business logic sits in the middle and knows nothing about HTTP, PostgreSQL or Kafka. Anything technical talks to it through a port, which is an interface the application defines in its own terms, and an adapter implements that port with a specific technology.

```
   driving adapters                 the hexagon                     driven adapters
   ────────────────                 ───────────                     ───────────────
   REST controllers  ──▶  application (use cases)  ──▶  port  ◀──  jOOQ stores (PostgreSQL)
   Kafka consumer                    │                              Kafka publisher
                                     ▼
                         domain (Card, Money, CardRule...)
```

It's a single Maven module with one package per feature (`card`, `transaction`, `idempotency`, `audit`, `observability`, `common`), and each feature has the same layout:

- `domain` holds the business rules. It doesn't import Spring, jOOQ or Kafka.
- `application` holds the use cases and owns the transaction boundaries. The ports it needs live in `application/port/out`, for example `CardStore`, `TransactionStore` and `IdempotencyStore`.
- `adapter/in/web` and `adapter/in/kafka` drive the use cases.
- `adapter/out/persistence` and `adapter/out/kafka` implement the ports.

Why it fits this service:

- **The money rules can be tested on their own.** `CardTest` and `PaymentServiceTest` run in milliseconds with no database, because the domain and use cases only see interfaces.
- **The concurrency guarantee is written into a contract.** `CardStore.findByIdForUpdate` promises to lock the card until the transaction ends. The use cases rely on that promise, `JooqCardStore` keeps it with `SELECT … FOR UPDATE`, and the concurrency tests in `PaymentServiceIT` prove it. Another implementation would know exactly what it has to guarantee.
- **External systems have an obvious place to go.** A card processor or fraud service would be a new port in `application/port/out` and a new adapter, without touching the domain.
- **Features stay apart.** Dependencies only go one way, `transaction` → `card` → `common`, and the payment use cases read and change cards only through the `CardStore` port. That's also where I'd draw the lines if this were split into services.

I left out inbound port interfaces. Each controller calls one use case class, so an interface in between would add a layer without separating anything.

### Other patterns

- **Domain events, for reactions only.** When a card is created or a payment is recorded, the use case publishes an event through Spring's `ApplicationEventPublisher`. `OutboxWriter` handles it inside the same transaction, and `ActivityListener` records metrics only after commit with `@TransactionalEventListener`. This is why nothing depends on `audit` or `observability`: `card` and `transaction` don't even know they exist.
- **Ports for required steps.** A new card's balance has to reach the ledger in the same transaction, or the books stop balancing. That's a step of card creation, not a reaction to it, so `CardService` calls it explicitly through the `CardLedger` port, which `transaction` implements (`InitialLoadRecorder`). The call is visible where the card is created, a missing implementation stops the app at startup rather than silently skipping the row, and `card` still doesn't depend on the ledger.
- **Transactional outbox.** Events are written to an `outbox_event` table in the business transaction and published to Kafka separately by `OutboxPublisher`. An event exists only if its change committed, and payments don't depend on Kafka being up.
- **Composable rules for card types.** `CardType` is an enum where each constant is a list of `CardRule`s, such as `NoTopUps` and `ClosesAfterSpend`. A rule only overrides the hooks it cares about, and sees both the card and the payment. I chose composition over a class per card type so a rule is written once and any type can reuse it: a new type made of existing rules is one enum constant, and a new rule is one record.
- **Results instead of exceptions.** `BalanceChange` and `PaymentResult` are sealed interfaces with `Approved` and `Declined` records. A decline is a normal outcome that has to be committed (the ledger row, the idempotency record and the event), so it can't be an exception that rolls the transaction back. Because they're sealed, the `switch` statements in `PaymentService` and `TransactionController` are checked by the compiler to cover both cases.
- **Value objects.** `Money` is an immutable record with a fixed scale of two and a currency. Amounts with more decimals are rejected rather than rounded, and it refuses to mix currencies, so neither mistake can happen anywhere in the code.
- **State machine for card status.** `CardStatus.canTransitionTo` holds the allowed transitions in one place (closed is final), and `Card.changeStatus` enforces it on the locked card.
- **Execute-around for idempotency.** `IdempotencyService.execute` takes the action as a lambda, runs it and stores its result in one transaction, and replays the stored result if the key has been seen before. The use cases don't repeat any of that logic.

## Design choices

**Every change to a card happens with the card locked.** A payment or status change reads the card with `SELECT … FOR UPDATE`, lets `Card` decide, and saves the result in the same transaction:

```java
Card card = cards.findByIdForUpdate(cardId).orElseThrow(...);  // other requests for this card wait here
switch (card.debit(amount, now)) {
    case Approved approved -> cards.update(approved.card());   // then record the ledger row
    case Declined declined -> ...                               // record the decline; the card is unchanged
}
```

A second request for the same card waits at the lock, then reads the card as the first one left it, so two spends can never both pass a check that only one should. All the rules live in one place, `Card` and its type's `CardRule`s, which can use anything stored on the card. I considered the alternatives:

- **A single conditional UPDATE** (`UPDATE card ... WHERE status = 'ACTIVE' AND balance >= :amount`). It saves a round trip and holds the lock slightly less long, but every rule then has to fit in a `WHERE` clause, and the rules end up written twice: in SQL to decide and in Java to name the decline reason. The service used this before; I switched to `FOR UPDATE` to keep the rules in one place and free to grow.
- **Optimistic locking** with a version column keeps retrying exactly when a card is busiest.
- **Locks in the application** don't work across instances.

The `CHECK (balance >= 0)` constraint stays as a last line of defence.

A few other decisions:

- The ledger (`card_transaction`) is append-only. A trigger blocks updates and deletes.
- The idempotency record is saved in the same transaction as the change it protects, so money can't move without the key being recorded.
- I went with jOOQ over JPA because the statements that matter are plain SQL (`FOR UPDATE`, `SKIP LOCKED`, `ON CONFLICT`), and jOOQ checks them against the schema at compile time. 

## Scaling

### Load test

I load-tested the service with k6 (`monitoring/load.js`) on my laptop, with the rate limits raised and PostgreSQL, Kafka and k6 on the same machine. Each simulated user sends a request, waits about a second, and repeats. The table shows the most users each scenario handled with 95% of requests under 500 ms and fewer than 1% failing:

| Scenario | Users | Requests/s | What limited it |
|---|---|---|---|
| Mixed reads and payments, 1,000 cards | 8,775 | 8,200 | Tomcat's default cap of 8,192 connections |
| Payments only, 1,000 cards | 6,400 | 5,100 | Database connections: each payment holds one until it commits |
| Payments on a single card | about 300 | about 270 | The card's row lock: its payments run one at a time |

- **Pool size.** I set the connection pool to 40. Going from 20 to 40 raised payments from 3,700/s to 5,100/s, but 60 only reached 5,600/s. A pool of 40 also leaves room for a second instance within PostgreSQL's default limit of 100 connections.
- **The ledger.** After about 2 million payments, every balance still matched its ledger.
- **The cost of the lock.** `SELECT … FOR UPDATE` costs about 10% across many cards and about a quarter on a single card, compared with the conditional UPDATE I used before. I kept it for the reasons in [Design choices](#design-choices).
- **Audit events.** Under full load, audit events fall behind, because the publisher sends one event per card per batch to keep each card's events in order. Nothing is lost and payments aren't slowed down.

The runs were short, on one machine and with no real network, so treat the numbers as rough. To repeat one: `docker run --rm -i --network host -e SCENARIO=payments -e USERS=6400 grafana/k6:2.4.0 run - < monitoring/load.js`.

### Scaling out

The app keeps no state in memory apart from the rate limits, so more instances can run behind a load balancer. The database is what runs out first. I'd deal with these in order:

1. **Connections.** Put PgBouncer in front of PostgreSQL, so many instances can share a few database connections.
2. **Table growth.** Delete idempotency keys after a day or so, and partition the ledger by card id.
3. **History reads.** Serve them from a read replica, with keyset paging instead of `OFFSET`.
4. **Sharding by card id**, once one primary can't take all the writes.

**How sharding would work.** Every request works on one card, and everything a payment touches belongs to that card: the card row, its ledger rows, its outbox events and the idempotency record. So the card id is the natural shard key. A payment then runs entirely on one shard, in one local transaction, with the same row lock as today. Nothing needs a transaction across shards.

- **Routing.** The card id is in the URL of every request except card creation. A router maps it to a shard, for example by hashing it into one of 256 logical shards and mapping those to a few physical databases. Moving a logical shard to another database then only means changing the mapping.
- **Card creation.** There's no card id yet, and a retried request with the same idempotency key must reach the same shard. So the router picks the shard from the idempotency key, and the new card's id is generated to map to that shard.
- **Idempotency keys.** They become unique per shard, not globally. That's fine for payments, because the key already only matters together with the card.
- **Background work.** The outbox publisher, the expiry job and reconciliation run once per shard. Kafka is keyed by card id already, so events stay in order per card. The audit log has its own database and isn't sharded.
- **Doing it.** [Citus](https://www.citusdata.com) would let PostgreSQL do most of this: `card_id` becomes the distribution column, and the card's tables are co-located on the same node. The alternative is routing in the application, which takes more work but needs no extension.

Sharding doesn't help a single busy card: its payments still queue on one row lock, at about 270 per second here. A card that needs more, such as a company card shared by many people, would need its balance split into several sub-balances, at the cost of more complex balance checks.

## Evolution

**External systems.** A card processor, fraud scoring, a card data vault or a funding source would each sit behind a port that the application owns. None of them would be called inside the payment transaction, and every call would have a timeout and a fallback. Incoming calls would reuse the idempotency table to catch duplicates.

**Moving to services and events.** I'd start by moving the audit consumer into its own service, since it only reads the topic and writes its own table. Next would come new consumers such as notifications or fraud, which means the event format needs versioning. After that, cards could be split from the ledger, at the cost of either eventual consistency or a synchronous call between them. Payments through a real processor would become a saga built on the `PENDING` status, and once money moves between cards, merchants and fees, the ledger needs to be double-entry.

**Product features.** Per-card spending controls, authorise-and-capture, refunds and currency conversion.

## Time trade-offs

I spent most of the time on the parts that are hardest to fix later: balances, concurrency, idempotency, the ledger, and the tests around them. Here's what I left out, roughly in the order I'd add it:

1. Authentication. Right now anyone who can reach the API can use any card, so it shouldn't be exposed as it is.
2. Expiring old idempotency keys, and running the ledger reconciliation in production with an alert. At the moment it only runs in the tests.
3. Audit events for status changes, and something that reads the dead-letter topic.
4. Rate limits shared across instances.
5. A container image, a CI pipeline, tracing and alerting.

## Learning strategy

For each new library, I compared it with the alternatives first and only added it in the step that needed it. Then I tested it against the real thing with Testcontainers and tried to break it: stopping Kafka, rolling back transactions, racing requests against each other. Anything that surprised me became a test. For example, `KafkaOutageIT` caught that closing the Kafka admin client waits a full minute during an outage. `ObservabilityIT` makes sure PostgreSQL error messages, which quote the whole failing row, never end up logging cardholder names.
