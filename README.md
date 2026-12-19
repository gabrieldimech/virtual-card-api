# Virtual card API

REST service for issuing virtual cards. Built with Java 21, Spring Boot, jOOQ, Flyway and PostgreSQL.

The project is at the skeleton stage: it starts and connects to PostgreSQL, but has no card endpoints yet. See [docs/PLAN.md](docs/PLAN.md) for the roadmap.

## Prerequisites

- JDK 21
- Docker with Docker Compose (the integration tests need Docker too)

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
./mvnw verify   # unit and integration tests (*IT); needs Docker
```

Integration tests start their own PostgreSQL with Testcontainers, so Docker Compose does not need to be running.
