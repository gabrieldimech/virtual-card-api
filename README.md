# Virtual card API

REST service for issuing virtual cards. Built with Java 21, Spring Boot, jOOQ, Flyway and PostgreSQL.

Cards can be created, topped up, spent from, blocked and closed, with a full transaction history. See [docs/PLAN.md](docs/PLAN.md) for the roadmap.

## Prerequisites

- JDK 21
- Docker with Docker Compose. Docker must be running for every build, not only for the integration tests (see [Database schema and jOOQ](#database-schema-and-jooq))

Maven is not required; use the included wrapper, `./mvnw`.

## Run

```bash
docker compose up -d --wait
./mvnw spring-boot:run
```

`spring-boot:run` uses the `local` profile by default, which connects to PostgreSQL and Kafka from `docker-compose.yml`. The packaged jar has no default profile, so configure a datasource and `spring.kafka.bootstrap-servers` when running it.

Check that it is running:

```bash
curl http://localhost:8080/actuator/health
curl http://localhost:8080/actuator/prometheus
```

Stop PostgreSQL and Kafka with `docker compose down`. Add `-v` to delete the database as well.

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
  -d '{"cardholderName": "Jane Doe", "initialBalance": 100.00}'

CARD=<id from the response>

curl -i http://localhost:8080/api/v1/cards/$CARD/spend \
  -H 'Content-Type: application/json' -H "Idempotency-Key: $(uuidgen)" \
  -d '{"amount": 30.25}'

curl -i -X PATCH http://localhost:8080/api/v1/cards/$CARD/status \
  -H 'Content-Type: application/json' -d '{"status": "BLOCKED"}'

curl http://localhost:8080/api/v1/cards/$CARD/transactions
```

Repeating a request with the same key returns the original response without moving money again.

Errors use the RFC 9457 problem format:

| Status | Meaning |
|---|---|
| 400 | Invalid request or missing `Idempotency-Key` |
| 404 | Unknown card |
| 409 | Key already used for a different request, or status change not allowed |
| 422 | Payment declined: `INSUFFICIENT_FUNDS`, `CARD_NOT_ACTIVE` or `CARD_EXPIRED` |
| 413 | Request body over 16 KB |
| 429 | Too many requests; `Retry-After` says how many seconds to wait |

Amounts have at most two decimal places. The largest amount per request is set by `virtual-card.limits` in `application.yml`, 10,000 by default.

## Rate limiting

Each client can send 100 requests at once and 50 per second after that. A client is identified by its `X-Api-Key` header, or by its IP address if it sends none. Beyond the limit it gets a 429. The request was not processed, so it can be repeated with the same `Idempotency-Key`.

API keys are not checked, so anyone could send a new one each time. All keys from one IP address therefore also share a limit, ten times higher. `/actuator/health` is not limited, so health probes keep working.

The limits are under `virtual-card.rate-limit` in `application.yml`.

- **Behind a proxy or load balancer,** add its address to `server.tomcat.remoteip.internal-proxies`. `X-Forwarded-For` is believed only from those addresses, because anyone can send that header. Without it, all clients behind the proxy share one IP address. By default, only the local machine is trusted.
- **With several application instances,** each one counts separately, so the real limit is higher. An API gateway or buckets in Redis, which Bucket4j supports, would share the count.
- **In production,** limits should be tied to authenticated clients. IP addresses can be shared by many users, or changed by an attacker.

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

Cards and payments are counted only after their database transaction commits, and replays are not counted again. `card.transactions` covers spends and top-ups, not initial balances. The timer includes replays and failed calls.

## Audit events

Every new card, spend and top-up, including declined ones, also writes an event to the `outbox_event` table in the same database transaction, so an event exists exactly when the change was committed. `OutboxPublisher` then sends it to the Kafka topic `card-events`, with the card id as the key, and sets `published_at` once Kafka has acknowledged it. Events contain no cardholder name.

- **Delivery is at least once.** A crash at the wrong moment can send an event twice, with the same `eventId`.
- **Events of one card are sent in order,** also with several application instances.
- **Payments do not depend on Kafka.** If it is down, the application starts and works normally, events wait in the outbox, and publishing is retried with growing pauses of up to a minute.
- **Cleanup:** published events are deleted after 7 days, every night at 03:00.

Settings are under `audit` in `application.yml`. Set `audit.kafka.enabled` to `false` to run without Kafka; events then stay in the outbox.

To watch the events locally:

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

Both need Docker. The build and the integration tests start their own PostgreSQL and Kafka containers with Testcontainers, so Docker Compose does not need to be running.

## Database schema and jOOQ

Flyway migrations in `src/main/resources/db/migration` define the schema and run when the application starts.

The same scripts drive jOOQ code generation. On each build, `testcontainers-jooq-codegen-maven-plugin` starts a temporary PostgreSQL container, applies the migrations and generates classes into `target/generated-sources/jooq`. After adding a migration, run `./mvnw compile` to regenerate them. The generated code is not committed.

Generating from a real PostgreSQL means the classes match the database the application runs on. The alternative, jOOQ's `DDLDatabase`, needs no Docker but simulates the schema in H2, which is a poor fit for PostgreSQL features such as the trigger that keeps `card_transaction` append-only.
