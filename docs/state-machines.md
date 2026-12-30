# State Machines

Any transition not shown here is invalid and must be rejected (BR-10).
Repeating a request that has already taken effect returns the current state.

## Order

```mermaid
stateDiagram-v2
    [*] --> CREATED
    CREATED --> INVENTORY_RESERVED: stock reserved
    CREATED --> REJECTED: not enough stock
    INVENTORY_RESERVED --> PAYMENT_AUTHORIZED: payment authorized
    PAYMENT_AUTHORIZED --> CONFIRMED: reservation confirmed
    CONFIRMED --> FULFILLMENT_PENDING: fulfillment requested
    FULFILLMENT_PENDING --> READY_TO_SHIP: packed, capture starts
    READY_TO_SHIP --> SHIPPED: captured and handed over
    SHIPPED --> DELIVERED: delivery confirmed
    SHIPPED --> DELIVERY_FAILED: delivery abandoned

    CREATED --> CANCELLING: too late or cancel
    INVENTORY_RESERVED --> CANCELLING: declined, too late or cancel
    PAYMENT_AUTHORIZED --> CANCELLING: no stock, too late or cancel
    CONFIRMED --> CANCELLING: cancel
    FULFILLMENT_PENDING --> CANCELLING: cancel
    READY_TO_SHIP --> CANCELLING: capture declined, then cancel
    CANCELLING --> CANCELLED: stock and payment released

    REJECTED --> [*]
    CANCELLED --> [*]
    DELIVERED --> [*]
    DELIVERY_FAILED --> [*]
```

- `CANCELLING` is a saved state because voiding a payment can take time or fail.
- `READY_TO_SHIP` closes the race between cancelling and capturing payment.
- `DELIVERY_FAILED` triggers a full refund. Refunds do not change order state.
- The order state shows progress. The reservation has its own state and may
  expire while the order is still `INVENTORY_RESERVED`. When the payment
  succeeds later, the stock is reserved again.

## Shipment

```mermaid
stateDiagram-v2
    [*] --> REQUESTED
    [*] --> CANCELLED: cancelled before it was requested
    REQUESTED --> PICKING: someone collects the items
    PICKING --> PACKED: parcel closed
    PACKED --> READY_TO_SHIP: payment captured
    READY_TO_SHIP --> SHIPPED: handed to the carrier
    SHIPPED --> DELIVERED: delivery confirmed
    SHIPPED --> DELIVERY_FAILED: carrier gave up

    REQUESTED --> CANCELLED: order cancelled
    PICKING --> CANCELLED: order cancelled
    PACKED --> CANCELLED: order cancelled
    DELIVERED --> [*]
    DELIVERY_FAILED --> [*]
    CANCELLED --> [*]
```

- Only one person can pick a shipment.
- A failed attempt that the carrier repeats is a note, not a new state.

## Inventory reservation

```mermaid
stateDiagram-v2
    [*] --> ACTIVE
    ACTIVE --> CONFIRMED: order can be confirmed
    ACTIVE --> EXPIRED: time limit reached
    ACTIVE --> RELEASED: order cancelled
    CONFIRMED --> RELEASED: order cancelled
    CONFIRMED --> CONSUMED: order shipped
    EXPIRED --> [*]
    RELEASED --> [*]
    CONSUMED --> [*]
```

`available = on hand - reserved`

| Change             | On hand    | Reserved   |
| ------------------ | ---------- | ---------- |
| Create reservation | No change  | + quantity |
| Confirm            | No change  | No change  |
| Expire or release  | No change  | - quantity |
| Consume            | - quantity | - quantity |

- `ACTIVE` and `CONFIRMED` reservations both hold stock. BR-02 covers both.
- A `CONFIRMED` reservation never expires.
- A second attempt after expiry creates a new reservation.

## Payment

```mermaid
stateDiagram-v2
    [*] --> AUTHORIZATION_PENDING
    [*] --> VOIDED: cancelled before it started
    AUTHORIZATION_PENDING --> AUTHORIZED: approved
    AUTHORIZATION_PENDING --> DECLINED: declined
    AUTHORIZED --> CAPTURE_PENDING: order packed
    AUTHORIZED --> VOID_PENDING: order cancelled
    CAPTURE_PENDING --> CAPTURED: capture succeeded
    CAPTURE_PENDING --> CAPTURE_FAILED: capture declined
    CAPTURE_FAILED --> CAPTURE_PENDING: retry with a new key
    CAPTURE_FAILED --> VOID_PENDING: order cancelled
    VOID_PENDING --> VOIDED: no money held
    CAPTURED --> PARTIALLY_REFUNDED: part refunded
    CAPTURED --> REFUNDED: fully refunded
    PARTIALLY_REFUNDED --> REFUNDED: remainder refunded
    DECLINED --> [*]
    VOIDED --> [*]
    REFUNDED --> [*]
```

- A `PENDING` state is saved before the provider is called. After a timeout or
  crash it means "outcome unknown", and a job asks the provider again.
- Repeating an unknown operation reuses its key. A new attempt after a definite
  decline uses a new key.

## Refund

Each refund is its own record because a payment can have several.

```mermaid
stateDiagram-v2
    [*] --> PENDING
    PENDING --> SUCCEEDED: provider refunded
    PENDING --> FAILED: provider rejected
    SUCCEEDED --> [*]
    FAILED --> [*]
```

Pending and succeeded refunds both count towards the limit in BR-08, so two
simultaneous refunds cannot exceed the captured amount.
