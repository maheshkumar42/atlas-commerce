# Services

A service has a cost: another program to run, and calls that can fail. So a module leaves the
core only for a reason, and one at a time.

## What runs today

```mermaid
flowchart LR
    client[API client] --> core
    client --> notification[Notification service]
    core[Core<br/>all other modules] --> coredb[(atlas)]
    notification --> notificationdb[(notifications)]
    core -- events --> kafka[[Kafka]]
    kafka -- events --> notification
    notification -- internal API --> core
    core --> provider[Payment provider]
    notification --> mail[Mail server]
```

| Part | Folder | Port |
|---|---|---|
| Core | `core` | 8080 |
| Notification service | `notification-service` | 8081 |
| Technical code of every service | `platform` | |
| What they send to each other | `contracts` | |
| Helpers for tests | `test-support` | |

## Which modules leave, and when

| Order | Module | Reason to leave | What makes it hard |
|---|---|---|---|
| 1 | notifications | Waits for a slow mail server. Nobody depends on it | Needs two answers from the core |
| 2 | payments | Card payments need stricter rules and fewer people with access | Orders wait for its answer |
| 3 | fulfillment | Warehouses work at other times than the shop | Orders request and cancel shipments |
| 4 | catalog | Read far more often than everything else, so it needs more servers | The cart and orders need prices |
| 5 | inventory | Must stay fast during big sales | Every order needs it at once |
| 6 | identity | Everything trusts it, so it should change rarely | Every service needs its key |
| | orders, cart | Stay together as the order service | |
| | reporting | Stays with the orders until it needs more | |

## Rules

1. A service owns its database. No other service has the password.
2. Services share technical code (`platform`), but no business classes.
3. If nobody waits for the answer, use an event. Otherwise, use the internal API.
4. Every service must start and keep its data while the others are down.
5. A contract changes only as `contracts/README.md` describes.

## The internal API

Paths that start with `/internal` are for services only. A service signs in with its name and
secret at `POST /internal/v1/service-tokens`, and gets a token for 10 minutes with exactly the
permissions it needs. The class `ServiceAccount` lists them.

## If something is down

| What | Effect |
|---|---|
| Notification service | Orders continue. Emails go out when it is back |
| Core | Emails wait. The notification service tries again after a minute |
| Core, for the check of tokens | The notification service still accepts tokens for some minutes, because it remembers the public key |
