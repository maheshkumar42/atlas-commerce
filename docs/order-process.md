# Order Process

Placing an order changes four modules and a payment company. No transaction can cover
all of them, so the order is a **saga**: a chain of small transactions. If one step
fails for good, we undo the steps before it.

`orders` leads the process and calls the others. It saves its state after each step, so
any server can continue where another one stopped.

## Steps and how they are undone

| Step | Saved state | Undone by |
|---|---|---|
| Save the order and `order.placed.v1` | `CREATED` | Nothing to undo |
| Reserve the stock | `INVENTORY_RESERVED` | Release the stock |
| Hold the money | `PAYMENT_AUTHORIZED` | Void the payment |
| Confirm the reservation, empty the cart, confirm the order | `CONFIRMED` | The customer or a manager cancels |

Undoing has its own state, `CANCELLING`. From there, the only way is forward: we try
until the stock is released and the provider says that no money is held. Only then does
the order become `CANCELLED`.

## Rules that make it safe

| Danger | Rule |
|---|---|
| A step runs twice | Every step can be repeated. A payment uses the same key each time |
| The provider's answer gets lost | Ask again with the same key. We never guess the result |
| Two servers continue the same order | Before saving, each checks under a lock that the state is still the expected one |
| The order is cancelled during a step | The step notices it when saving, and gives back what it just took |
| The reservation expires while we wait for the money | Reserve again. If the stock is gone, return the money |

## When something fails

| Problem | What happens |
|---|---|
| Not enough stock | The order becomes `REJECTED`. No payment starts |
| The card is declined | The stock is released, and the customer keeps the cart |
| No answer, an error or a crash | A job tries again after 1 minute, and then less and less often, up to every hour |
| Not confirmed after 24 hours | We give up and cancel. Set the time with `atlas.orders.finish-within` |
| An order over an hour old has a problem | The log has an error every 5 minutes |

Order managers see orders with a problem at `GET /api/v1/managed-orders/stuck`. They can
retry one at once with `POST /api/v1/managed-orders/{id}/retry`, or cancel it.

## What customers see

The answer to "place order" is usually `CONFIRMED`. After a problem it can be an earlier
state, and the client asks again later. Repeating the request with the same
`Idempotency-Key` is always safe: it returns the same order and also continues it.

Reports and other consumers of events follow a moment later.

## How we test it

`OrderCrashTests` stops the process just before and just after every commit and every
call to the payment provider, one at a time, in seven different stories. Another test
crashes again and again at random. After each crash there are only two good ends:

1. The order is confirmed, and we hold its stock and its money exactly once.
2. The order is cancelled or rejected, and we hold nothing.