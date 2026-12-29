# Atlas Commerce

[![CI](https://github.com/maheshkumar42/atlas-commerce/actions/workflows/ci.yml/badge.svg)](https://github.com/maheshkumar42/atlas-commerce/actions/workflows/ci.yml)

The backend of a multi-warehouse online retailer, designed so that stock is
never oversold and customers are never charged twice, even when systems fail.

**Status:** in development. The catalog and inventory are ready, and security is next.
A [test](src/test/java/com/atlascommerce/inventory/internal/application/ReservationServiceTests.java)
proves that 100 simultaneous customers cannot buy the same last item.

## Technology

Java 25, Spring Boot 4, Spring Modulith, PostgreSQL, Redis, Flyway, Testcontainers
and Docker.

## Run locally

You need Java 25 and Docker.

```bash
cp .env.example .env
docker compose up -d --wait
./mvnw spring-boot:run
```

Then open http://localhost:8080/actuator/health.

To run the application in a container instead:

```bash
docker compose --profile app up -d --build
```

## Test

```bash
./mvnw verify
```

## Documentation

- [Product requirements](docs/prd.md)
- [Use cases](docs/use-cases.md)
- [State machines](docs/state-machines.md)
- [Domain model](docs/domain-model.md)
- [Architecture](docs/architecture.md)
- [Decisions](docs/decisions.md)
- [Development standards](CONTRIBUTING.md)
- [Performance](docs/performance.md)