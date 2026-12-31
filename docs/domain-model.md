# Domain Model

## Modules

Each module is a bounded context: it owns its data, rules and language.

| Module        | Owns                                      | Aggregates                        |
| ------------- | ----------------------------------------- | --------------------------------- |
| identity      | Accounts, roles, permissions, tokens      | User, Role                        |
| catalog       | Products, categories, prices              | Product, Category                 |
| inventory     | Warehouses, stock, reservations, ledger   | Warehouse, StockItem, Reservation |
| cart          | Items a customer may buy, promotions      | Cart, Promotion                   |
| orders        | Order lifecycle and its coordination      | Order                             |
| payments      | Payments, refunds, provider communication | Payment, Refund                   |
| fulfillment   | Picking, packing, shipments               | Shipment                          |
| notifications | Customer messages and delivery attempts   | Notification                      |
| reporting     | Read models built from events             | None                              |

An aggregate is a group of objects that is changed and kept valid as one unit.
Each aggregate has one repository, used only inside its module.

## Context map

An arrow means "depends on". There are no cycles.

```mermaid
flowchart TD
    cart --> catalog
    orders --> cart
    orders --> inventory
    orders --> payments
    orders --> fulfillment
    notifications -. events .-> orders
    notifications -. events .-> payments
    notifications -. events .-> fulfillment
    notifications --> fulfillment
    reporting -. events .-> orders
    reporting -. events .-> payments
    reporting -. events .-> fulfillment
    reporting --> inventory
    notifications --> identity
```

- `orders` coordinates the purchase. Inventory, payments and fulfillment do not
  know about `orders`; they only store an order ID.
- `orders` learns about progress by listening to their events.
- `payments` and `fulfillment` are services of their own, which `orders` calls.
- `catalog` is also a service of its own. The cart asks it for prices, and an order copies them from
  the cart.
- `inventory` is also a service of its own. An order asks it to hold, confirm, release and remove
  units.
- `notifications` is also a service of its own. It asks `identity` for the email address and `fulfillment` for the tracking
  number when it sends an email, so it stores neither.
- `reporting` copies the stock numbers every 5 minutes instead of reading events.
- `identity` is also a service of its own. It signs the access tokens, and every other service checks
  them with its public key.

## Important aggregates

| Aggregate   | Contains                                   | Protects                     |
| ----------- | ------------------------------------------ | ---------------------------- |
| Shipment    | Order ID, address, items, tracking, state  | BR-10                        |
| StockItem   | SKU, warehouse, on hand, reserved          | BR-01, BR-02                 |
| Reservation | Order ID, warehouse, items, expiry, state  | BR-10                        |
| Order       | Customer ID, items, address, totals, state | BR-04, BR-09, BR-10          |
| Payment     | Order ID, amount, state, operations        | BR-05, BR-06, BR-10          |
| Refund      | Payment ID, amount, state                  | BR-08, together with Payment |

Every stock change also adds a `StockMovement`, which is never updated or
deleted (BR-03).

## Value objects

Value objects have no identity, never change and validate themselves.

- `Money`: exact amount and currency
- `Sku`: valid product code
- `Quantity`: positive whole number
- `Address`: snapshot of a shipping address
- `IdempotencyKey`: identifies a repeated request

## Domain events

An event is a fact that has already happened. `orders`, `payments` and `fulfillment` publish theirs,
as described in [events](events.md). The others follow when something needs them.

| Module      | Events                                                                                                    |
| ----------- | --------------------------------------------------------------------------------------------------------- |
| catalog     | ProductPriceChanged, ProductDeactivated                                                                   |
| inventory   | StockReserved, ReservationExpired, ReservationReleased, StockAdjusted                                     |
| orders      | OrderPlaced, OrderRejected, OrderConfirmed, OrderCancelled                                                |
| payments    | PaymentAuthorized, PaymentDeclined, PaymentCaptured, PaymentCaptureFailed, PaymentVoided, PaymentRefunded |
| fulfillment | ShipmentPacked, ShipmentShipped, ShipmentDelivered, DeliveryFailed                                        |

## Language

| Term      | Meaning                                               |
| --------- | ----------------------------------------------------- |
| On hand   | Units physically in a warehouse                       |
| Reserved  | Units held for orders that have not shipped           |
| Available | On hand minus reserved                                |
| Authorize | Hold money on the customer's card                     |
| Capture   | Take the money that was held                          |
| Void      | Release the hold without taking money                 |
| Refund    | Return money that was captured                        |
| Reconcile | Compare our record with the provider and correct ours |
