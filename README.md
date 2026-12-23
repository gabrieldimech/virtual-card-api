# Virtual card API

A REST service for issuing virtual cards. You can create a card, top it up, spend from it, block or close it, and see its transaction history. It's built with Java 21, Spring Boot, jOOQ, Flyway, PostgreSQL and Kafka.

[Run](#run) · [API](#api) · [Behaviour](#behaviour) · [Testing](#testing) · [Code structure](#code-structure) · [Design choices](#design-choices) · [Scaling](#scaling) · [Evolution](#evolution) · [Time trade-offs](#time-trade-offs) · [Learning strategy](#learning-strategy)

## Run

You need JDK 21 and Docker. Docker has to be running for any build, even `./mvnw test`, because the jOOQ classes are generated from the Flyway migrations against a real PostgreSQL.

```bash
docker compose up -d --wait   # PostgreSQL, Kafka, Prometheus, Grafana, Kafka UI
./mvnw spring-boot:run        # starts the app with the local profile

# Optional: a light, steady load so the Grafana dashboards have something to show
docker run --rm -i --network host grafana/k6:2.4.0 run - < monitoring/smoke.js
```

Once it's up:

- Swagger UI: http://localhost:8080/swagger-ui/index.html
- Grafana: http://localhost:3000
- Prometheus: http://localhost:9090
- Kafka UI: http://localhost:8081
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
| 413 | Body over 16 KB |
| 422 | Payment declined: `INSUFFICIENT_FUNDS`, `CARD_NOT_ACTIVE`, `CARD_EXPIRED`, `CURRENCY_MISMATCH` or `TOP_UP_NOT_ALLOWED`. The declined transaction still shows up in the history |
| 429 | Rate limited, with a `Retry-After` header |

Amount limits and page sizes can be changed in `application.yml`.

## Behaviour

**Idempotency.** Sending the same key with the same request gives back the original result, even if it was a decline. The same key with a different request, or on a different card, gets a 409. If a request fails, the key isn't used up and can be retried.

**Currency.** Each card holds a single currency (`EUR`, `USD` or `GBP`). A payment in any other currency is declined. There's no currency conversion.

**Card types.** Cards are `STANDARD` by default. A `SINGLE_USE` card has to be funded when it's created, can't be topped up, and closes on its first approved spend. Each type is made up of `CardRule`s, and `JooqCardStore` turns those rules into conditions on the payment UPDATE, so they still hold when requests race each other.

**Expiry.** Cards expire three years after creation. Payments are declined from that moment, and an hourly job closes expired cards, using `SKIP LOCKED` so several instances don't trip over each other.

**Rate limiting.** Limits apply per `X-Api-Key`, or per IP when there's no key. All keys from one IP also share a higher limit. Oversized bodies and slow connections are rejected.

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
- **Only active cards can be used.** Blocked, closed and expired cards are declined, and the UPDATE leaves them untouched.
- **Single-use cards really are single use.** Out of 20 simultaneous spends, exactly one is approved.
- **The books balance.** After every concurrency test, `LedgerReconciler` checks that each card's balance equals the sum of its ledger. A failure halfway through a payment rolls back everything.
- **Audit events.** An event is saved only if its change commits, and events reach Kafka in order. Payments keep working through a Kafka outage, and the events are sent once it's back. Kafka can deliver the same event twice, so the consumer ignores an event id it has already stored.
- **Expiry.** The tests move the clock forward rather than waiting.

What isn't tested: repeatable load or endurance runs, multiple running instances, database failover, and code coverage.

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
- **The concurrency guarantee is written into a contract.** `CardStore`'s `...IfAllowed` methods promise to check and change a card in one atomic step. The use cases rely on that promise, `JooqCardStore` keeps it with a conditional UPDATE, and `JooqCardStoreIT` proves it. Another implementation would know exactly what it has to guarantee.
- **External systems have an obvious place to go.** A card processor or fraud service would be a new port in `application/port/out` and a new adapter, without touching the domain.
- **Features stay apart.** Dependencies only go one way, `transaction` → `card` → `common`, and the payment use cases read and change cards only through the `CardStore` port. That's also where I'd draw the lines if this were split into services.

I left out inbound port interfaces. Each controller calls one use case class, so an interface in between would add a layer without separating anything.

### Other patterns

- **Domain events.** When a card is created or a payment is recorded, the use case publishes an event through Spring's `ApplicationEventPublisher`. `OutboxWriter` and `InitialLoadRecorder` handle them inside the same transaction, and `ActivityListener` records metrics only after commit with `@TransactionalEventListener`. This is why nothing depends on `audit` or `observability`: `card` and `transaction` don't even know they exist.
- **Transactional outbox.** Events are written to an `outbox_event` table in the business transaction and published to Kafka separately by `OutboxPublisher`. An event exists only if its change committed, and payments don't depend on Kafka being up.
- **Composable rules for card types.** `CardType` is an enum where each constant is a list of `CardRule`s, such as `NoTopUps` and `ClosesAfterSpend`. A rule only overrides the hooks it cares about. I chose this over a class per card type because the rules have to become part of the SQL UPDATE, and a class hierarchy could only run its checks in Java after the card was read. A new type made of existing rules is one enum constant.
- **Results instead of exceptions.** `BalanceChange` and `PaymentResult` are sealed interfaces with `Approved` and `Declined` records. A decline is a normal outcome that has to be committed (the ledger row, the idempotency record and the event), so it can't be an exception that rolls the transaction back. Because they're sealed, the `switch` statements in `PaymentService` and `TransactionController` are checked by the compiler to cover both cases.
- **Value objects.** `Money` is an immutable record with a fixed scale of two and a currency. Amounts with more decimals are rejected rather than rounded, and it refuses to mix currencies, so neither mistake can happen anywhere in the code.
- **State machine for card status.** `CardStatus.canTransitionTo` holds the allowed transitions in one place (closed is final), and the store checks it in the same atomic update as the change.
- **Execute-around for idempotency.** `IdempotencyService.execute` takes the action as a lambda, runs it and stores its result in one transaction, and replays the stored result if the key has been seen before. The use cases don't repeat any of that logic.

## Design choices

**Every balance change is a single conditional UPDATE.** For a spend, that's:

```sql
UPDATE card SET balance = balance - :amount
WHERE id = :id AND status = 'ACTIVE' AND expires_at > :now AND currency = :currency AND balance >= :amount
RETURNING balance
```

Because the check and the change are one statement, no other request can sneak in between them. I considered the alternatives. `SELECT … FOR UPDATE` works, but it adds a round trip while holding the lock. Optimistic locking would keep retrying exactly when a card is busiest. Locks in the application don't work across instances. The downside is that the rules live in two places: in the SQL, which makes the decision, and in `Card`, which works out the decline reason afterwards.

A few other decisions:

- The ledger (`card_transaction`) is append-only. A trigger blocks updates and deletes.
- The idempotency record is saved in the same transaction as the change it protects, so money can't move without the key being recorded.
- I went with jOOQ over JPA because the statements that matter are plain SQL (`RETURNING`, `SKIP LOCKED`, `ON CONFLICT`), and jOOQ checks them against the schema at compile time. The tests use PostgreSQL rather than H2, because H2 doesn't behave the same way with locks and triggers.

## Scaling

I ran a k6 load test in December 2026 on my laptop (i7-13700H, 30 GB RAM), with PostgreSQL, Kafka and k6 all on the same machine and the rate limits raised. The scripts aren't in the repo. Each simulated user sent a request, waited 0.5 to 1.5 seconds, and repeated. "Users" below is the most the service handled with 95% of requests under 500 ms and fewer than 1% failing:

| Scenario | Users | Requests/s | p95 | What limited it |
|---|---|---|---|---|
| Mixed reads and payments, 1,000 cards | 8,775 | 8,215 | 9 ms | Tomcat's default cap of 8,192 connections |
| Payments only, 1,000 cards | 7,500 | 5,645 | 451 ms | How long each payment holds a database connection |
| Payments on a single card | 450 | 361 | 484 ms | The card's row lock, since its payments run one at a time |

What I took from it:

- I set the connection pool to 40. Throughput grew almost in step with the pool up to 40 connections, but only about 10% more at 60, and 40 still leaves room for a second instance within PostgreSQL's default limit of 100.
- After about 1.9 million payments, every balance still matched its ledger.
- Audit events fall behind under heavy load. To keep each card's events in order, the publisher sends only one event per card per batch. After a minute at full load there were hundreds of thousands of events waiting, and they took a few minutes to clear. Nothing was lost and payments weren't slowed down, but the numbers above are for payments, not for events.
- Take the numbers with a pinch of salt. The runs were short, the database started empty, everything was on one machine with no real network, and results varied by up to 10% between runs.

The app doesn't keep state in memory (apart from rate limits, which are per instance), so you can run more instances behind a load balancer. The database is what runs out first. I'd expect to deal with these in order: connections (PgBouncer), table growth (expiring idempotency keys, partitioning the ledger by card id), history reads (a read replica and keyset paging), and finally sharding by card id.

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
