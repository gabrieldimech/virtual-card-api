# Virtual card API

REST service for issuing virtual cards. Built with Java 21, Spring Boot, jOOQ, Flyway and PostgreSQL.

The database schema, domain model, repositories and card service are in place, but there are no card endpoints yet. See [docs/PLAN.md](docs/PLAN.md) for the roadmap.

## Prerequisites

- JDK 21
- Docker with Docker Compose. Docker must be running for every build, not only for the integration tests (see [Database schema and jOOQ](#database-schema-and-jooq))

Maven is not required; use the included wrapper, `./mvnw`.

## Run

```bash
docker compose up -d --wait
./mvnw spring-boot:run
```

`spring-boot:run` uses the `local` profile by default, which connects to the PostgreSQL instance from `docker-compose.yml`. The packaged jar has no default profile or database, so configure a datasource when running it.

Check that it is running:

```bash
curl http://localhost:8080/actuator/health
curl http://localhost:8080/actuator/prometheus
```

Stop the database with `docker compose down`. Add `-v` to delete its data as well.

## Test

```bash
./mvnw test     # unit tests (*Test)
./mvnw verify   # unit and integration tests (*IT)
```

Both need Docker. The build and the integration tests start their own PostgreSQL containers with Testcontainers, so Docker Compose does not need to be running.

## Database schema and jOOQ

Flyway migrations in `src/main/resources/db/migration` define the schema and run when the application starts.

The same scripts drive jOOQ code generation. On each build, `testcontainers-jooq-codegen-maven-plugin` starts a temporary PostgreSQL container, applies the migrations and generates classes into `target/generated-sources/jooq`. After adding a migration, run `./mvnw compile` to regenerate them. The generated code is not committed.

Generating from a real PostgreSQL means the classes match the database the application runs on. The alternative, jOOQ's `DDLDatabase`, needs no Docker but simulates the schema in H2, which is a poor fit for PostgreSQL features such as the trigger that keeps `card_transaction` append-only.
