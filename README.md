# Atlas Commerce

[![CI](https://github.com/maheshkumar42/atlas-commerce/actions/workflows/ci.yml/badge.svg)](https://github.com/maheshkumar42/atlas-commerce/actions/workflows/ci.yml)

The backend of a multi-warehouse online retailer, designed so that stock is
never oversold and customers are never charged twice, even when systems fail.

**Status:** in development. The catalog, inventory, security, cart and orders are ready.
So are payments, refunds and the daily comparison with the payment provider. Orders and
payments publish events to Kafka, and the reports are built from them. Warehouses
pick, pack and ship orders. Customers follow their parcels and get an email about every
important step.

Atlas started as one application, and became a set of [services](docs/services.md) step by step:
identity, catalog, inventory, payments, fulfillment and notifications. What stayed in the core are
the cart, the orders and the reports.

## Technology

Java 25, Spring Boot 4, Spring Modulith, PostgreSQL, Redis, Kafka, Flyway,
OpenTelemetry, Prometheus, Grafana, Testcontainers and Docker.

## Run locally

You need Java 25 and Docker.

```bash
cp .env.example .env
```

Fill in the keys and the administrator settings in `.env`, as described there. Then start the
databases and the core:

```bash
docker compose up -d --wait
./mvnw -pl core -am spring-boot:run
```

Start the others in their own terminals:

```bash
./mvnw -pl notification-service -am spring-boot:run
```

```bash
./mvnw -pl payment-service -am spring-boot:run
```

```bash
./mvnw -pl fulfillment-service -am spring-boot:run
```

```bash
./mvnw -pl catalog-service -am spring-boot:run
```

```bash
./mvnw -pl inventory-service -am spring-boot:run
```

```bash
./mvnw -pl identity-service -am spring-boot:run
```

```bash
./mvnw -pl gateway -am spring-boot:run
```

Then open http://localhost:8080/swagger-ui.html. Choose the service at the top right. Emails are
not really sent. Read them at http://localhost:8025.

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

See how Atlas is doing at http://localhost:3000, and follow an order through all services, as
[observability](docs/observability.md) describes:

```bash
docker compose --profile monitoring up -d
```

Practise an incident. This breaks something, and you find out what:

```bash
scripts/incident.sh start
```

Measure how much load Atlas can take, with a separate copy that is deleted afterwards:

```bash
./mvnw package -DskipTests && load-test/run.py
```

See what customers notice while a part of Atlas does not answer:

```bash
load-test/outages.py
```

The same if only one of two copies of the core and the catalog breaks:

```bash
load-test/outages.py --copies 2
```

To run everything in containers instead:

```bash
docker compose --profile app up -d --build
```

Save the databases all the time, and [go back](docs/backup.md) to any moment of the last week:

```bash
docker compose --profile backup up -d
```

[Published images](docs/services.md#published-images) also work, without building anything.

[Deployment](docs/deployment.md) explains how to run it in Kubernetes, and to update it without downtime.

To try two copies of the core and the catalog, add `--scale core=2 --scale catalog-service=2`.

## Test

```bash
./mvnw verify
```

Test all services together, also while parts of Atlas crash or a database is restored. This takes about 10 minutes:

```bash
./mvnw package -DskipTests && system-tests/test_atlas.py
```

See which code the tests never run:

```bash
scripts/coverage.py --lines core
```

[Testing](docs/testing.md) explains which kind of test is for what.

## Documentation

- [Product requirements](docs/prd.md)
- [Use cases](docs/use-cases.md)
- [State machines](docs/state-machines.md)
- [Deployment](docs/deployment.md)
- [Domain model](docs/domain-model.md)
- [Architecture](docs/architecture.md)
- [Services](docs/services.md)
- [Order process](docs/order-process.md)
- [Events](docs/events.md)
- [Emails and reports](docs/emails-and-reports.md)
- [Observability](docs/observability.md)
- [Runbooks](docs/runbooks.md)
- [Backup](docs/backup.md)
- [Decisions](docs/decisions.md)
- [Development standards](CONTRIBUTING.md)
- [Performance](docs/performance.md)
- [Security](docs/security.md)