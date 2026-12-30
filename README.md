# Atlas Commerce

[![CI](https://github.com/maheshkumar42/atlas-commerce/actions/workflows/ci.yml/badge.svg)](https://github.com/maheshkumar42/atlas-commerce/actions/workflows/ci.yml)

The backend of a multi-warehouse online retailer, designed so that stock is
never oversold and customers are never charged twice, even when systems fail.

**Status:** in development. The catalog, inventory, security, cart and orders are ready.
So are payments, refunds and the daily comparison with the payment provider. Orders and
payments publish events to Kafka, and the reports are built from them. Warehouses
pick, pack and ship orders. Customers follow their parcels and get an email about every
important step.

## Technology

Java 25, Spring Boot 4, Spring Modulith, PostgreSQL, Redis, Kafka, Flyway,
Testcontainers and Docker.

## Run locally

You need Java 25 and Docker.

```bash
cp .env.example .env
```

Fill in `JWT_SECRET` and the administrator settings in `.env`, and then run:

```bash
docker compose up -d --wait
./mvnw spring-boot:run
```

Then open http://localhost:8080/swagger-ui.html. Emails are not really sent. Read
them at http://localhost:8025.

Payments go to a simulated payment company, which also runs in Docker. The payment
token of an order decides what happens:

| Token | Result |
|---|---|
| `tok_approved` | The payment works |
| `tok_declined` | The bank says no |
| `tok_lost_response` | The money is held, but the answer gets lost |
| `tok_unavailable` | The first request fails |
| `tok_capture_declined` | The money is held, but taking it fails once |

The [simulator](payment-simulator/PaymentSimulator.java) lists the other tokens.

See the money it holds at http://localhost:8090/v1/authorizations.

Watch the events of orders arrive:

```bash
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server kafka:19092 --topic atlas.orders --from-beginning --formatter-property print.headers=true
```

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
- [Order process](docs/order-process.md)
- [Events](docs/events.md)
- [Emails and reports](docs/emails-and-reports.md)
- [Decisions](docs/decisions.md)
- [Development standards](CONTRIBUTING.md)
- [Performance](docs/performance.md)
- [Security](docs/security.md)