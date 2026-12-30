# Core Use Cases

Other use cases are written at the start of the phase that builds them.
BR numbers refer to `prd.md`.

## UC-01: Place an order

- **Primary actor:** Customer
- **Preconditions:** The customer is logged in and has a non-empty cart.

**Main flow**

1. The customer submits the cart with a shipping address, a payment token, the
   total they were shown and an idempotency key.
2. The system validates the products and calculates the current total.
3. The system saves the order with a snapshot of its items, prices, tax and
   shipping (BR-09).
4. The system reserves the stock (UC-02).
5. The system authorizes the payment (UC-03).
6. The system confirms the reservation and then the order (BR-07).
7. The system requests fulfillment and a confirmation notification.

**Alternative flows**

- **Same key, same request:** return the existing order (BR-04).
- **Same key, different request:** reject the request.
- **Total has changed:** reject the request and return the new total.
- **Cart was already ordered in another window:** reject the request.

**Failure scenarios**

| Failure                                 | Result                                                         |
| --------------------------------------- | -------------------------------------------------------------- |
| Not enough stock                        | Order becomes `REJECTED`. Payment is never attempted.          |
| Payment declined                        | Stock is released. Order becomes `CANCELLED`. The cart stays.  |
| Payment outcome unknown                 | The order is returned as pending. A job asks the provider again. |
| Not confirmed within 24 hours           | Stock and payment are released. Order becomes `CANCELLED`.     |
| Reservation expired before confirmation | Reserve once more. If that fails, void the payment and cancel. |
| Application crashes                     | Processing resumes from the last saved state.                  |

**Outcome:** The order is confirmed, or it ends with no stock or money held.

## UC-02: Reserve inventory

- **Primary actor:** System, on behalf of an order
- **Preconditions:** The order is saved and has valid items.

**Main flow**

1. The system finds a warehouse that has every item available.
2. In one transaction, it increases the reserved quantity of every item, only
   where enough stock is available.
3. In the same transaction, it saves the reservation, its expiry time and the
   ledger entries (BR-03).

**Alternative flows**

- **Order already has an active reservation:** return that reservation.
- **Stock was taken by another buyer:** try the next suitable warehouse.

**Failure scenarios**

| Failure                                 | Result                                      |
| --------------------------------------- | ------------------------------------------- |
| No warehouse has every item             | Nothing is reserved. The order is rejected. |
| One item cannot be reserved             | The whole transaction rolls back.           |
| Expiry and confirmation happen together | Exactly one succeeds.                       |

**Outcome:** Every item is reserved in one warehouse, or nothing is.

## UC-03: Process a payment

- **Primary actor:** System, on behalf of an order
- **External actor:** Payment provider
- **Preconditions:** The order has a reservation and no completed payment.

**Main flow: authorization**

1. The system saves the payment as `AUTHORIZATION_PENDING` with a unique
   operation key, and commits.
2. With no database transaction open, it calls the provider using that key.
3. In a new transaction, it saves the provider's result.

**Main flow: capture**

1. When the order is packed, the system saves the payment as `CAPTURE_PENDING`
   with a new operation key, and commits.
2. It calls the provider and saves the result in the same way.
3. The order can ship only after the capture succeeds.

**Failure scenarios**

| Failure                                 | Result                                                                          |
| --------------------------------------- | ------------------------------------------------------------------------------- |
| Authorization declined                  | Payment becomes `DECLINED`. The order is cancelled.                             |
| Timeout or crash during a call          | Payment stays pending (BR-06). A job asks again with the same key.              |
| Provider has no record of the operation | Send it again with the same key (BR-05).                                        |
| Capture declined                        | The order does not ship. An order manager retries or cancels.                   |

**Outcome:** Every operation reaches a known result with one financial effect.

## UC-04: Cancel an order

- **Primary actor:** Customer or order manager
- **Preconditions:** The actor may access the order, and its state allows
  cancellation.

**Main flow**

1. The actor requests cancellation.
2. The system changes the order to `CANCELLING`. From here it cannot ship.
3. The system stops any fulfillment work.
4. The system releases the stock, if it is still reserved.
5. The system voids the payment authorization, if there is one.
6. The order becomes `CANCELLED`, and the customer is notified.

**Alternative flows**

- **Already cancelling or cancelled:** return the current order.
- **Capture has started or the order has shipped:** reject the request.

**Failure scenarios**

| Failure                               | Result                                                       |
| ------------------------------------- | ------------------------------------------------------------ |
| Payment authorization outcome unknown | Stay in `CANCELLING` until it is known, then void if needed. |
| Void times out                        | Stay in `CANCELLING` and reconcile.                          |
| Application crashes                   | Resume the remaining steps. Each one is safe to repeat.      |

**Outcome:** The order is cancelled with no stock or money held.

## UC-05: Ship an order

- **Primary actor:** Warehouse manager
- **Preconditions:** The order is confirmed.

**Main flow**

1. The system asks the warehouse that holds the stock to pack the order.
2. The warehouse manager picks the items and packs them.
3. The system captures the payment (UC-03) and allows the parcel to leave.
4. The warehouse manager hands it to the carrier and enters the tracking number.
5. The system removes the units from the stock.
6. The warehouse manager enters news from the carrier until the parcel is delivered.
   The customer can follow it.

**Failure scenarios**

| Failure                          | Result                                                       |
| -------------------------------- | ------------------------------------------------------------ |
| Order cancelled before packing   | The shipment becomes `CANCELLED`, and every further step is refused. |
| An item is missing on the shelf  | An order manager cancels the order.                          |
| Capture declined                 | The parcel stays. An order manager retries or cancels.       |
| Carrier gives up                 | Order becomes `DELIVERY_FAILED`, and all the money goes back. |

**Outcome:** The customer has the parcel and paid once, or got the money back.
