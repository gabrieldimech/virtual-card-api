# CLAUDE.md

Virtual card issuance API. The step-by-step plan and settled design decisions are in `docs/PLAN.md`.

## Workflow

- Implement only the step the user names from `docs/PLAN.md`. Do not start later steps or add their dependencies early.
- Never commit. Leave changes in the working tree for the user to review and commit, even though the plan lists a commit message for each step.
- After each step, update `README.md` so its run and test instructions match the current state of the repo.

## Stack

- Java 21, Spring Boot, Maven via the wrapper (`./mvnw`, not a system `mvn`)
- jOOQ for data access (no JPA); Flyway migrations are the single source of truth for the schema
- jOOQ classes are generated from the migrations into `target/generated-sources/jooq` (package `com.virtualcard.jooq`). Never edit them; change the migration and rebuild.
- PostgreSQL: Docker Compose for local runs, Testcontainers for tests (no H2)

## Package structure

Package by feature: `card`, `transaction`, `idempotency`, `audit`, `common`, `observability`.

Each feature follows ports and adapters (hexagonal). Sub-packages, created only when needed:

- `domain`: domain model and business rules. Never imports Spring, jOOQ, Kafka or an outer layer.
- `application`: use cases and transaction boundaries. Depends on `domain` and on its own ports, never on an adapter.
- `application/port/out`: interfaces the use cases need from outside, such as `CardStore`. A port's Javadoc states its contract, including any atomicity the use cases rely on.
- `adapter/in/<technology>`: drives the application, such as `adapter/in/web` (controllers, DTOs, filters) or `adapter/in/kafka`.
- `adapter/out/<technology>`: implements a port, such as `adapter/out/persistence` (`Jooq*Store`, jOOQ and record mapping) or `adapter/out/kafka`.

No inbound port interfaces: an inbound adapter calls the use case class directly. Another feature is used through its `application` classes and ports, never its adapters.

Dependencies between features point one way: `transaction` → `card` → `common`; `audit` and `observability` only consume events. `common` never imports a feature.

## Tests

- Unit tests are named `*Test` and run by Surefire: `./mvnw test`
- Integration tests are named `*IT` and run by Failsafe: `./mvnw verify` (runs both)
- Every build needs Docker, including `./mvnw test`, because jOOQ code generation starts a PostgreSQL container.
- Any test that uses Testcontainers is an integration test, so name it `*IT`.

## Domain rules

- Money is the `Money` value object in the domain: a `BigDecimal` amount, always at scale 2, and a `CurrencyCode`. In PostgreSQL it is `NUMERIC(19,2)` plus a `CHAR(3)` currency. Never use `double` or `float`. A bare `BigDecimal` is compared with `compareTo`, not `equals`; `Money.equals` is safe because the scale is fixed.
- A card holds one currency. Never add or compare amounts in different currencies; there are no exchange rates.
- A declined payment is a returned result, never an exception inside a transaction. Throwing would roll back the DECLINED transaction row and the idempotency record, which must be persisted.
