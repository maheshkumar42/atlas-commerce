# Services

A service has a cost: another program to run, and calls that can fail. So a module leaves the
core only for a reason, and one at a time.

## What runs today

```mermaid
flowchart LR
    client[API client] --> gateway[Gateway]
    gateway --> core
    gateway --> notification[Notification service]
    gateway --> payment[Payment service]
    core[Core<br/>orders, cart, reports] --> coredb[(atlas)]
    notification --> notificationdb[(notifications)]
    core -- events --> kafka[[Kafka]]
    kafka -- events --> notification
    core -- internal API --> payment
    payment --> paymentdb[(payments)]
    payment -- events --> kafka
    payment --> provider[Payment provider]
    gateway --> fulfillment[Fulfillment service]
    core -- internal API --> fulfillment
    notification -- internal API --> fulfillment
    fulfillment --> fulfillmentdb[(fulfillment)]
    gateway --> catalog[Catalog service]
    core -- internal API --> catalog
    catalog --> catalogdb[(catalog)]
    catalog --> redis[(Redis cache)]
    gateway --> inventory[Inventory service]
    core -- internal API --> inventory
    inventory --> inventorydb[(inventory)]
    gateway --> identity[Identity service]
    core -- signs in --> identity
    notification -- internal API --> identity
    identity --> identitydb[(identity)]
    identity --> mail
    fulfillment -- events --> kafka
    notification --> mail[Mail server]
```

| Part | Folder | Port |
|---|---|---|
| Gateway | `gateway` | 8080 |
| Core | `core` | 8082 |
| Notification service | `notification-service` | 8081 |
| Payment service | `payment-service` | 8083 |
| Fulfillment service | `fulfillment-service` | 8084 |
| Catalog service | `catalog-service` | 8085 |
| Inventory service | `inventory-service` | 8086 |
| Identity service | `identity-service` | 8087 |
| Technical code of every service | `platform` | |
| What they send to each other | `contracts` | |
| Helpers for tests | `test-support` | |

## Which modules leave, and when

| Order | Module | Reason to leave | What makes it hard |
|---|---|---|---|
| 1, done | notifications | Waits for a slow mail server. Nobody depends on it | Needs two answers from the core |
| 2, done | payments | Card payments need stricter rules and fewer people with access | Orders wait for its answer |
| 3, done | fulfillment | Warehouses work at other times than the shop | Orders request and cancel shipments |
| 4, done | catalog | Read far more often than everything else, so it needs more servers | The cart needs prices |
| 5, done | inventory | Must stay fast during big sales | Every order needs it at once |
| 6, done | identity | Everything trusts it, so it should change rarely | Every service needs its key |
| | orders, cart | Stay together. The core is now the order service | |
| | reporting | Stays with the orders until it needs more | |

## Rules

1. A service owns its database. No other service has the password.
2. Services share technical code (`platform`), but no business classes.
3. If nobody waits for the answer, use an event. Otherwise, use the internal API.
4. Every service must start and keep its data while the others are down.
5. A contract changes only as `contracts/README.md` describes.

## The gateway

Clients know only the gateway, so a module can leave the core without a change for them. It

- sends each request to the right service. The class `Routes` lists the paths, and everything else,
  such as `/internal`, cannot be reached from outside,
- limits the requests of each IP address,
- gives each request a correlation ID, which appears in the logs of all services, and starts its
  [trace](observability.md),
- answers with 503 if a service is down, and with 504 if it is too slow. It never repeats a
  request, because the service may already have done the work.

It does not check access tokens. Each service does that itself, so a request that finds a way
around the gateway gains nothing.

Every service has events and an audit log. Those of the core are at `/api/v1/events` and
`/api/v1/audit-entries`. Those of other services are at `/api/v1/services/<name>/...`.

## Configuration

| What | Where |
|---|---|
| Settings that all services share | `platform/src/main/resources/atlas-platform.yaml` |
| Settings of one service | Its `application.yaml` |
| What differs between environments, such as addresses | Environment variables |
| Secrets | Files in `/run/secrets`, or `.env` on your computer |

In production (the profile `prod`), a service that lacks a setting does not start, and says which
ones are missing. The defaults in the files are for development, and mean your own computer.

## Finding each other, and health

A service finds another one by its name, such as `http://core:8080`. Docker and Kubernetes turn the
name into an address.

`/actuator/health/readiness` tells whether a service can take requests. It does not ask other
services. Otherwise, one broken service would make all of them look broken. [Observability](observability.md)
explains the other health checks.

## Deploying one service

```bash
docker compose --profile app up -d --build --no-deps notification-service
```

CI tests and builds only the services that changed since the last commit that passed. It also compares the
contracts with the ones of that commit, and fails if a running service could no longer read them. With Docker
Compose, clients get a 503 for a few seconds while a service restarts. [Kubernetes](deployment.md) avoids this.

## Published images

A [full run](deployment.md#from-a-commit-to-production) of CI publishes an image of every service, for Intel and ARM computers:

| Tag | Meaning |
|---|---|
| The ID of a commit | The whole of Atlas as it was then. Only commits with a full run have one. Use this to deploy, and to go back |
| `main` | The newest one that passed a full run. It can be some days older than the code |

- **Only changed services are built.** The others get another tag for the image they already have.
- **Images with a known critical security problem do not become `main`**, if there is a fix.
- **Every Monday, everything is built again**, because Java and Linux get security updates too.

Run published images instead of your own files:

```bash
IMAGES=ghcr.io/maheshkumar42/atlas VERSION=main docker compose --profile app up -d --no-build --pull always
```

## Several copies of a service

```bash
docker compose --profile app up -d --scale core=2 --scale catalog-service=2
```

Every service can run in several copies. Several gateways need something in front that shares the requests,
such as the ingress of [Kubernetes](deployment.md). On your computer, two copies of the core and the catalog are enough to try it: each
copy needs a few hundred MB of memory.

| Question | Answer |
|---|---|
| Who gets a request? | The copy for which the fewest calls are waiting. The caller chooses, in `ServiceCopies` and `ProtectedCalls` |
| What if a copy stops? | A call that could not connect goes to another copy. Its circuit breaker then keeps further calls away |
| Where is shared state? | In PostgreSQL and Redis: carts, sign-ins, rate limits and the cache. No copy keeps any of its own |
| Who does the work of a job? | Every copy looks for it. A lock on the row or a lease (`JobLease`) makes sure that one does it |
| Who reads the events? | Kafka divides the 3 partitions of a topic among the copies. More than 3 would not be faster |
| How many are possible? | PostgreSQL allows 200 connections. Each copy uses up to 10 |

A caller looks up the addresses again after 5 seconds. So a new copy soon gets work.

## The internal API

Paths that start with `/internal` are for services only. A service signs in with its name and
secret at the identity service, and gets a token for 10 minutes. The class `ServiceAccount` lists
what each service may do.

A service that receives a token could use it itself. So a caller has one token for each service it
calls, with only the permissions that this service needs to see.

Everything depends on the identity service, so a short outage must not matter:

- A service gets a new token when half of the time is over. If that fails, the old one still works
  for 4 minutes.
- Every service remembers the public key for an hour.

A caller must never read a missing answer as a "no". If the payment service does not answer, the
money may be held or not. So the order keeps its state and asks again later, which is safe because
every request has its effect only once.

The same is true for the fulfillment service. An order that is being cancelled gives nothing back
until the service has confirmed that the parcel stays.

Prices are never guessed either. Without the catalog service, a cart has no total, and nobody can
order. That is better than an old price or an empty cart.

The inventory service says clearly whether it holds the stock of an order. Only that answer can
reject an order. Any other answer means that we do not know, so the order waits.

## Moving a module out of the core

`scripts/move-service.sh` copies the tables of a module into the database of its new service. It
refuses to work while the core is running, or while events of the module are not in Kafka yet. It
copies everything in one transaction, and compares the numbers before the new service can see them.
Then it renames the old tables. The new core does not start before that. If the script stops in
between, run it again: it never copies the same data twice.

The old tables stay as a copy, in schemas such as `payments_moved`. When everything works,
`scripts/delete-old-copies.sh` checks that the new services have every row, and shows what it would
delete. With `--delete`, it deletes the copies for good.

These scripts and the checks in the migrations stay in the repository, because version 0.3.0 still
has everything in one database, and needs them to upgrade.

## Calling a system that does not answer

| Rule | Value | Where |
|---|---|---|
| Timeout | 2 to 8 seconds. All of them together are shorter than the 20 seconds of the gateway | `application.yaml` of each service |
| Try again | Once, at another copy, or after about 0.1 seconds if there is only one. Only if the connection failed, and only if repeating is safe | `ProtectedCalls` |
| Circuit breaker | Per copy. If half of the calls in 10 seconds fail, and at least 5, no calls for 5 seconds. Then 3 calls test whether it answers again | `Protections` |
| Bulkhead | At most 40 requests wait for one copy, 100 in the gateway | `Protections` |
| Database queries | At most 9 seconds, but migrations have no limit | `atlas-platform.yaml` |

No answer, 502, 503 and 504 count as failures. A 500 does not, because it is usually a bug that affects
only one request. In the gateway, only a missing answer counts.

For callers, a call that we did not make looks like one without an answer. So an order simply waits,
and a job continues it.

## If something is down

| What | Effect |
|---|---|
| Gateway | Clients reach nothing. Work that has started continues |
| Redis | The gateway stops limiting requests, and the catalog service reads from its database |
| Notification service | Orders continue. Emails go out when it is back |
| Payment service | Customers can still order. The orders wait, and a job finishes them when it is back |
| Fulfillment service | Customers can still order, but they cannot see where a parcel is. Parcels are requested, released or cancelled when it is back |
| Catalog service | Nobody can see products, use the cart or place an order. Existing orders continue, and can be cancelled |
| Inventory service | Customers can still order. The orders wait, and a job finishes them when it is back. The stock reports keep their last numbers |
| Identity service | Nobody can sign in or register. People who are signed in continue until their access token ends, after 10 minutes at most. Orders wait if the outage is longer than 4 minutes. A service that starts now answers with 503 until it has the public key |
| Core | Nobody can use the cart, place an order or see reports. Signing in, products, stock, payments and shipments still work. Emails go on |
