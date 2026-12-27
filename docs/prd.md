# Atlas Commerce: Product Requirements

## 1. Vision

Atlas Commerce is the backend of an online retailer that sells from multiple
warehouses. It takes an order from product search to delivery.

Its main promise is correctness under pressure: stock is never oversold,
customers are never charged twice, and no accepted order is silently lost,
even when requests are concurrent or systems fail.

## 2. Business objectives

- Sell available stock without overselling it.
- Collect and refund payments accurately.
- Give customers and staff a reliable view of every order.
- Recover from failures with little manual work.

## 3. Actors

| Actor                       | Main goal                                           |
| --------------------------- | --------------------------------------------------- |
| Customer                    | Find products, place orders, pay and track delivery |
| Inventory manager           | Manage the catalog and keep stock accurate          |
| Order manager               | Resolve order problems and cancellations            |
| Warehouse manager           | Pick, pack and ship orders                          |
| Payment admin               | Handle refunds and reconcile payments               |
| System admin                | Manage users, roles and access                      |
| Payment provider (external) | Authorize, capture, void and refund payments        |

## 4. Capabilities

Everything listed is in scope. Release shows the build order.

| Capability                                                                 | Release |
| -------------------------------------------------------------------------- | ------- |
| Catalog: products, categories, prices, search                              | v0.1    |
| Inventory: warehouses, stock ledger, reservations                          | v0.1    |
| Identity: accounts, login, roles, permissions, audit                       | v0.2    |
| Cart: items, totals, promotional discounts, expiry                         | v0.2    |
| Orders: creation, tracking, history, cancellation                          | v0.2    |
| Payments: authorize, capture, void, refund, reconcile                      | v0.2    |
| Fulfillment: picking, packing, shipping, delivery                          | v0.3    |
| Notifications: order, payment, shipment, delivery and cancellation updates | v0.3    |
| Reporting: sales, stock, payment and fulfillment reports                   | v0.3    |

## 5. Rules that must never break

| ID    | Rule                                                                                                     |
| ----- | -------------------------------------------------------------------------------------------------------- |
| BR-01 | Available and reserved stock can never be negative.                                                      |
| BR-02 | Active reservations can never exceed the stock on hand.                                                  |
| BR-03 | Every stock change is recorded in an append-only ledger.                                                 |
| BR-04 | Retrying an order request with the same idempotency key creates only one order.                          |
| BR-05 | Retrying a payment operation never repeats its financial effect.                                         |
| BR-06 | A payment timeout is an unknown outcome. It is resolved with the provider, never assumed to have failed. |
| BR-07 | An order is confirmed only with both an authorized payment and an active reservation.                    |
| BR-08 | Total refunds can never exceed the captured amount.                                                      |
| BR-09 | Prices, tax and shipping on a placed order never change when the catalog changes.                        |
| BR-10 | Orders, payments, reservations and shipments change state only through defined transitions.              |
| BR-11 | Customers can access only their own carts, orders and payments.                                          |
| BR-12 | Raw card details are never received, stored or logged.                                                   |
| BR-13 | A failed notification never changes or blocks an order.                                                  |

## 6. Key business decisions

- **Reservation time:** stock is reserved when an order is placed, not when an
  item is added to the cart. A reservation expires after 15 minutes
  (configurable) unless the order is confirmed.
- **Payment timing:** payment is authorized at checkout and captured when the
  order ships.
- **Late payment:** if authorization succeeds after the reservation expired,
  the system tries once to reserve the stock again. If that succeeds, the order
  is confirmed. Otherwise the authorization is voided, the order is cancelled
  and the customer is notified.
- **Cancellation:** a customer can cancel until the order is packed and payment
  capture starts. After delivery or failed delivery, the refund process applies.
- **One shipment per order:** an order is fulfilled from a single warehouse
  that has all its items.

## 7. Quality targets

Measured under a documented workload and environment.

| Area        | Target                                                                            |
| ----------- | --------------------------------------------------------------------------------- |
| Read APIs   | p95 under 300 ms                                                                  |
| Write APIs  | p95 under 500 ms, excluding payment provider time                                 |
| Concurrency | 100 buyers for 1 item produce exactly 1 successful reservation                    |
| Recovery    | After a restart, unfinished orders continue or are compensated without data edits |
| Events      | No committed business event is lost while Kafka is unavailable                    |
| Security    | Every non-public endpoint has tests for missing and insufficient access           |

## 8. Assumptions and constraints

- One currency (USD), stored as exact decimals.
- Tax and shipping use simple configurable rules.
- The payment provider is simulated, but runs as a separate remote system.
- The system starts as a modular monolith and evolves into microservices.

## 9. Out of scope

- Web or mobile user interface
- Real payment processing
- Real carrier integrations
- Multiple currencies or languages
- Marketplace sellers
- Split shipments and backorders
- Product recommendations
- Physical returns processing
