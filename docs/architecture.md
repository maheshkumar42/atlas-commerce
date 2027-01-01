# Architecture

## Overview

Atlas started as one application with strict internal boundaries. Six modules then became
[services](services.md), one at a time, each for a reason. The core keeps what belongs together: the cart,
the orders and the reports.

```mermaid
flowchart TB
    client[Clients] --> gateway[Gateway]
    gateway --> core[Core<br/>cart, orders, reports]
    gateway --> others[All other services]

    core -- asks for prices --> catalog[Catalog]
    core -- reserves stock --> inventory[Inventory]
    core -- holds and takes money --> payment[Payment]
    core -- requests parcels --> fulfillment[Fulfillment]
    payment --> provider[Payment provider]

    core -- events --> kafka[[Kafka]]
    payment -- events --> kafka
    fulfillment -- events --> kafka
    kafka -- events --> core
    kafka -- events --> notification[Notification]
    notification --> mail[Mail server]

    identity[Identity<br/>signs all access tokens]
```

Each service has its own PostgreSQL database, which no other service can read. The catalog also has a
cache in Redis, and the gateway counts requests there. Every service checks access tokens itself, with the
public key of the identity service. [Services](services.md) has a diagram with every connection.

## The ideas that hold it together

| Problem | Answer | Decision |
|---|---|---|
| An order needs five services, and no transaction covers them | A saga: small steps, each saved, repeatable and undoable. The order leads | [ADR-008](decisions.md#adr-008-let-orders-coordinate-the-purchase), [ADR-021](decisions.md#adr-021-finish-orders-from-their-saved-state) |
| Two customers want the same item | One atomic update in the database decides | [ADR-011](decisions.md#adr-011-prevent-overselling-with-atomic-updates) |
| The answer of the provider gets lost | Save the intent first, and ask again with the same key | [ADR-007](decisions.md#adr-007-treat-payments-as-a-remote-system) |
| A change is saved, but its event gets lost | Save both in one transaction, and send the event afterwards | [ADR-026](decisions.md#adr-026-write-our-own-transactional-outbox) |
| An event arrives twice | Remember the IDs of events | [ADR-028](decisions.md#adr-028-remember-event-ids-to-handle-each-event-once) |
| One slow service makes all of them slow | Time limits, circuit breakers and a limit of waiting calls | [ADR-058](decisions.md#adr-058-one-broken-part-must-not-make-the-others-slow) |

## Module structure

```text
com.atlascommerce
  inventory/            public: service interface, events, request/result types
    internal/           private: everything below
      domain/           business rules and state
      application/      use cases and transactions
      persistence/      repositories
      web/              controllers
```

- Other modules may use only types in a module's root package.
- Spring Modulith checks this in an automated test. A service with one module has the same structure.
- Dependencies follow the context map and never form a cycle.
- JPA entities are never returned from controllers or shared between modules.

## Communication

| Situation                                     | Method                                   |
| --------------------------------------------- | ---------------------------------------- |
| The caller needs an answer now                | Call the module's public interface       |
| Something happened that others may care about | Publish an event, see [events](events.md) |
| Calling the payment provider                  | HTTP with a timeout and an operation key |
| Another service needs an answer now           | Internal API, see [services](services.md) |

## Transactions

1. One transaction changes data in one module only.
2. A state change and its event are saved in the same transaction.
3. No transaction stays open during a remote call.
4. Every step can be repeated safely.

Reserving stock updates several `StockItem` rows in one transaction, because an
order reserves everything or nothing. Rows are always updated in SKU order to
avoid deadlocks.

## Placing an order

```mermaid
sequenceDiagram
    actor C as Customer
    participant O as orders
    participant I as inventory
    participant P as payments
    participant X as Payment provider

    C->>O: Place order (idempotency key)
    O->>O: Save order CREATED
    O->>I: Reserve stock
    I-->>O: Reserved
    O->>O: Save INVENTORY_RESERVED
    O->>P: Authorize payment
    P->>P: Save AUTHORIZATION_PENDING
    P->>X: Authorize (operation key)
    X-->>P: Approved
    P->>P: Save AUTHORIZED
    P-->>O: Authorized
    O->>O: Save PAYMENT_AUTHORIZED
    O->>I: Confirm reservation
    I-->>O: Confirmed
    O->>O: Save CONFIRMED
    O-->>C: Order confirmed
```

Each save is a separate transaction. If the application stops at any point, a
recovery job finds the unfinished order and continues from its saved state.
[Order process](order-process.md) explains how a failed order is undone, and [scenarios](scenarios.md) shows what
happens when an answer gets lost.

## Failure behavior

| Failure                      | Behavior                                                |
| ---------------------------- | ------------------------------------------------------- |
| PostgreSQL unavailable       | Requests fail. Nothing is accepted without being saved. |
| Payment provider unavailable | Orders wait up to 24 hours. Then they are cancelled.    |
| Kafka unavailable            | Orders continue. Events wait in the outbox.             |
| An event cannot be handled   | It becomes a dead letter. The next events continue.     |
| Redis unavailable            | Reads fall back to PostgreSQL.                          |
| Application restarts         | Recovery jobs resume unfinished work.                   |

[Services](services.md#if-something-is-down) has the same for each service.
