# Architecture

## Overview

Atlas started as a modular monolith: one application with strict internal
boundaries, which publishes events to Kafka. Modules now become [services](services.md),
one at a time. The core contains all that have not left yet:

```mermaid
flowchart LR
    client[API client] --> gateway[Gateway] --> app
    subgraph app[Core]
        api[REST controllers] --> modules[Business modules]
    end
    modules --> db[(PostgreSQL<br/>one schema per module)]
    app -- events from the outbox --> kafka[[Kafka]]
    kafka -- events for reports --> app
    modules -- internal API --> payments[Payment service]
    modules -- internal API --> fulfillment[Fulfillment service]
    modules -- internal API --> catalog[Catalog service]
    modules -- internal API --> inventory[Inventory service]
    app -- signs in --> identity[Identity service]
    fulfillment -- events --> kafka
    payments --> provider[Payment provider simulator<br/>separate process]
```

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
- Spring Modulith checks this in an automated test.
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
[Order process](order-process.md) explains how a failed order is undone.

## Failure behavior

| Failure                      | Behavior                                                |
| ---------------------------- | ------------------------------------------------------- |
| PostgreSQL unavailable       | Requests fail. Nothing is accepted without being saved. |
| Payment provider unavailable | Orders wait up to 24 hours. Then they are cancelled.    |
| Kafka unavailable            | Orders continue. Events wait in the outbox.             |
| An event cannot be handled   | It becomes a dead letter. The next events continue.     |
| Redis unavailable            | Reads fall back to PostgreSQL.                          |
| Application restarts         | Recovery jobs resume unfinished work.                   |
