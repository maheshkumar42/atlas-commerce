# Atlas Commerce

[![CI](https://github.com/maheshkumar42/atlas-commerce/actions/workflows/ci.yml/badge.svg)](https://github.com/maheshkumar42/atlas-commerce/actions/workflows/ci.yml)

The backend of an online retailer with several warehouses. Stock is never oversold, customers are never
charged twice, and no order gets lost, even when systems fail in the middle of a purchase.

That is easy to promise, so Atlas proves it: its tests stop services before and after every saved step of an
order, freeze the payment provider, lose the disk of the databases, and then check whether the books balance.

## See it work

With Java 25, Python 3.12 and Docker, this needs no settings:

```bash
./mvnw package -DskipTests && scripts/demo.py
```

In 3 minutes, 100 customers fight for the last item, the answer of the payment provider gets lost, the order
service crashes, and Kafka stops. [Scenarios](docs/scenarios.md) explains what happens, and why.

To watch the same in Grafana, add `--dashboards`:

![The dashboard during the demonstration: requests, orders and payments](docs/images/dashboard-1.png)

![Further down: events, emails, and the inside of the services](docs/images/dashboard-2.png)

Every order can be followed through all services:

![The trace of one order: 32 steps in 7 services](docs/images/trace-1.png)

![The same order as a graph](docs/images/trace-2.png)

## What it can do

| Area | Capabilities |
|---|---|
| Customers | Accounts, product search, cart with promotions, orders, tracking, cancellation, emails |
| Warehouses | Stock in several warehouses with a full history, reservations, picking, packing, shipping |
| Money | Hold, take, release and refund payments, and a daily comparison with the payment provider |
| Staff | Roles and permissions, audit log, sales and stock reports, tools to repair stuck orders |
| Operations | Metrics, traces, tested alerts with runbooks, updates without downtime, backups |

There is no user interface. The payment provider is [simulated](payment-simulator/PaymentSimulator.java), as a
separate program that can be slow, fail or lose answers.

## Architecture

```mermaid
flowchart LR
    client[Clients] --> gateway[Gateway]
    gateway --> core[Core<br/>cart, orders, reports]
    gateway --> others[All other services]
    core --> catalog[Catalog]
    core --> inventory[Inventory]
    core --> payment[Payment]
    core --> fulfillment[Fulfillment]
    payment --> provider[Payment provider]
    core & payment & fulfillment -- events --> kafka[[Kafka]]
    kafka -- events --> notification[Notification]
    identity[Identity<br/>signs all access tokens]
```

Atlas started as one application, and became eight programs step by step, each for a
[reason](docs/services.md#which-modules-leave-and-when). Each service owns its
[database](docs/database.md). [Architecture](docs/architecture.md) is the best place to continue.

Three decisions shape everything else:

- **An order is a saga.** It saves each step, and any server can continue it. Nothing is rolled back across
  services. Instead, every step can be repeated and undone. See the [order process](docs/order-process.md).
- **A missing answer is not a "no".** After a timeout, Atlas asks again with the same key, and never guesses.
- **Events are saved with the change.** A job sends them to Kafka afterwards, so none can get lost.

All [65 decisions](docs/decisions.md) are written down, with what we did not choose, and why.

**Built with** Java 25, Spring Boot 4, Spring Modulith, Spring Cloud Gateway, PostgreSQL, Redis, Kafka, Flyway,
Resilience4j, OpenTelemetry, Prometheus, Grafana, Testcontainers, k6, Docker, Kubernetes and GitHub Actions.

## Run it

You only need Docker, with about 6 GB of memory. The first start takes some minutes:

```bash
scripts/create-env.sh
docker compose --profile app up -d --build --wait
```

- **API:** http://localhost:8080/swagger-ui.html has the documentation of every service. Choose one at the top
  right. Sign in as administrator with `ADMIN_EMAIL` and `ADMIN_PASSWORD` from `.env`.
- **Emails** are not really sent. Read them at http://localhost:8025.
- **Payments:** the token of an order decides what happens, for example `tok_approved`, `tok_declined` or
  `tok_lost_response`. The [simulator](payment-simulator/PaymentSimulator.java) lists all of them, and shows the
  money it holds at http://localhost:8090/v1/authorizations.

Add 200,000 products to search:

```bash
docker compose exec -T postgres psql -q -U atlas -d catalog < scripts/sample-products.sql
```

Stop everything. With `--volumes`, this also deletes all data:

```bash
docker compose --profile app down
```

### Change the code

Start only the databases in Docker, and the services from your IDE or from a terminal each:

```bash
docker compose up -d --wait
./mvnw -pl core -am spring-boot:run
```

The others are `gateway`, `identity-service`, `catalog-service`, `inventory-service`, `payment-service`,
`fulfillment-service` and `notification-service`. [Development standards](CONTRIBUTING.md) has the rules.

### More to try

| What | How |
|---|---|
| Dashboards, and an order as it goes through all services | `docker compose --profile monitoring up -d`, see [observability](docs/observability.md) |
| Practise an incident: something breaks, and you find out what | `scripts/incident.sh start`, see [runbooks](docs/runbooks.md) |
| A Kubernetes cluster in one container, and updates without downtime | `scripts/cluster.py start`, see [deployment](docs/deployment.md) |
| Backups, and going back to any moment of the last week | `docker compose --profile backup up -d`, see [backup](docs/backup.md) |
| Images that CI has built, instead of your own | See [published images](docs/services.md#published-images) |

Watch the events of orders arrive:

```bash
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server kafka:19092 --topic atlas.orders --from-beginning --formatter-property print.headers=true
```

## Test it

| What | How |
|---|---|
| More than 750 tests of the single services, with real databases and Kafka | `./mvnw verify` |
| All services together, with crashes, outages and a restore, in about 10 minutes | `./mvnw package -DskipTests && system-tests/test_atlas.py` |
| How much load Atlas can take | `./mvnw package -DskipTests && load-test/run.py` |
| What customers notice while a part does not answer | `load-test/outages.py` |
| Code that no test runs | `scripts/coverage.py --lines core` |

CI runs the first one for the services that a push changes, in a few minutes. Every Monday, and before a release, a
full run also does the second one, publishes images, and updates a real cluster while customers order. [Testing](docs/testing.md) explains which kind of test is for what.

## Results

Measured on one Mac, on which all services, the databases and the customers of the test ran together. So these
numbers compare versions, and do not predict a real server. [Performance](docs/performance.md) has all of them,
also what did not work.

| | Before | After |
|---|---|---|
| Place an order, at 10 orders and 240 other requests per second | 2.2 s | 0.6 to 1.0 s |
| Look at the cart, at the same time | 200 ms | 12 to 37 ms |
| Look at a product while the core does not answer | 9.3 s | 0.01 s |
| Failed requests after one of two copies is killed, of 840 | 230 | 1 |
| Sell one popular item, with an atomic update instead of locks | 2,300 per second | 17,400 per second |

## Limits

- One currency, one warehouse per order, and no returns. The [requirements](docs/prd.md) list what is left out on
  purpose.
- On one Mac, Atlas usually keeps up with 5 orders per second, and only sometimes with 10. The database is the
  limit.
- There is no permanent environment, because it costs money. A full run of CI tests the update in a
  cluster that it deletes afterwards.
- PostgreSQL and Kafka have one copy here. In production, they need several.
- [Security](docs/security.md#known-limits) has its own list.

What I would do next: archive old audit entries and events, read products from a copy of the database, and give
refunds keys that survive a restore, as payments have.

## License

[MIT](LICENSE). The [changelog](CHANGELOG.md) tells how Atlas grew.

## Documentation

| Topic | Documents |
|---|---|
| What and why | [Requirements](docs/prd.md), [use cases](docs/use-cases.md), [domain model](docs/domain-model.md), [state machines](docs/state-machines.md) |
| How it is built | [Architecture](docs/architecture.md), [services](docs/services.md), [order process](docs/order-process.md), [events](docs/events.md), [contracts](contracts/README.md), [database](docs/database.md), [emails and reports](docs/emails-and-reports.md) |
| Does it work? | [Scenarios](docs/scenarios.md), [testing](docs/testing.md), [performance](docs/performance.md) |
| How it runs | [Deployment](docs/deployment.md), [observability](docs/observability.md), [runbooks](docs/runbooks.md), [backup](docs/backup.md), [security](docs/security.md) |
| Why it is so | [Decisions](docs/decisions.md) |
