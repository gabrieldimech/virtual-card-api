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

Sub-packages inside a feature, created only when needed:

- `api`: controllers and request/response DTOs
- `service`: use cases and transaction boundaries
- `domain`: domain model and business rules
- `persistence`: jOOQ repositories and record mapping

Dependencies between features point one way: `transaction` → `card` → `common`; `audit` and `observability` only consume events. `common` never imports a feature, and `domain` never imports Spring, jOOQ or an outer layer.

## Tests

- Unit tests are named `*Test` and run by Surefire: `./mvnw test`
- Integration tests are named `*IT` and run by Failsafe: `./mvnw verify` (runs both)
- Every build needs Docker, including `./mvnw test`, because jOOQ code generation starts a PostgreSQL container.
- Any test that uses Testcontainers is an integration test, so name it `*IT`.

## Domain rules

- Money is `BigDecimal` in Java and `NUMERIC(19,2)` in PostgreSQL. Never use `double` or `float`. Compare amounts with `compareTo`, not `equals`.
- A declined payment is a returned result, never an exception inside a transaction. Throwing would roll back the DECLINED transaction row and the idempotency record, which must be persisted.
