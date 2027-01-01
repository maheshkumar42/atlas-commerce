# Scenarios

What happens when it gets difficult, and where the proof is. `scripts/demo.py` plays most of them:

```bash
./mvnw package -DskipTests && scripts/demo.py
```

It starts its own copy of Atlas, needs no settings, and takes about 3 minutes.

| Scenario | What Atlas does | Proof |
|---|---|---|
| A customer buys something | Reserves the stock, holds the money, and takes it when the parcel is packed | Demo 1, `test_from_the_cart_to_the_door` |
| 100 customers want the last item | One gets it, 99 are rejected before they pay | Demo 2, `oneHundredCustomersCannotBuyTheSameLastItem` |
| The same order or payment is sent several times | It has its effect once | Demo 3, `test_ten_clicks_are_one_order` |
| The money is held, but the order is not confirmed | A job asks the provider again with the same key, and continues the order | Demo 4, `OrderCrashTests` |
| The payment provider does not answer | The order is saved and waits. After 24 hours it is cancelled, and nothing is held | Demo 5, `test_the_payment_provider_is_down` |
| Kafka does not answer | Orders go on. Events wait in the database | Demo 6, `test_kafka_is_down` |
| An event arrives twice | The second one is ignored | Demo 7, `anEventThatArrivesTwiceIsHandledOnce` |
| A customer asks for the order of somebody else | 404, as if it did not exist | Demo 8, `OrderApiTests` |
| Another service is down or slow | Only what needs it fails, and quickly | `load-test/outages.py`, [results](performance.md#when-a-part-does-not-answer-december-2026) |
| A service crashes at any moment | Another one, or the same after its restart, continues from the saved state | `OrderCrashTests`, `test_any_service_can_crash_while_customers_order` |
| The disk of the databases is lost | They come back from the [backup](backup.md) with the last change | `test_the_disk_of_the_databases_is_lost` |
| Somebody destroys data by mistake | All databases go back to the moment before | `test_back_to_the_moment_before_a_mistake` |
| A new version is installed | Customers keep ordering. If it does not start, the old one stays | `system-tests/test_deployment.py` |
| More and more customers | Measured until Atlas is too slow | `load-test/run.py`, [results](performance.md#the-whole-of-atlas-under-load-december-2026) |

## The lost answer, step by step

This is the most dangerous one, because both simple reactions are wrong. Cancelling could leave money held
for nothing, and trying again could hold it twice.

```mermaid
sequenceDiagram
    actor C as Customer
    participant O as Core
    participant P as Payment service
    participant X as Payment provider

    C->>O: Place order
    O->>P: Hold the money
    P->>P: Save "pending" with a key
    P->>X: Authorize (key)
    X->>X: Hold the money
    X--xP: The answer gets lost
    P-->>O: Unknown
    O-->>C: Order saved, not confirmed yet
    Note over O: Crash and restart
    O->>O: A job finds the unfinished order
    O->>P: Hold the money
    P->>X: Authorize (same key)
    X-->>P: Already done: approved
    P-->>O: Authorized
    O->>O: Confirm the order
```

The key follows from the order. So it is the same even if the payment service has forgotten that it asked,
for example after a [restore](backup.md).

## What can still go wrong

- **The provider forgets our key** before we ask again, which often happens after a day. Then the daily comparison
  with the provider finds the second hold, and a person releases it.
- **An email can arrive twice,** if the notification service crashes after sending it, but before saving that.
  We prefer this to an email that never arrives.
- **Reports are a moment late.** They are built from events.
