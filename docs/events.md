# Events

Modules tell others what happened by publishing events to Kafka. Nothing waits for
an event: when a caller needs an answer, it calls the other module directly.

## From a change to Kafka

```mermaid
flowchart LR
    change[Change an order] --> tx
    subgraph tx[One database transaction]
        row[(Order)]
        outbox[(Outbox)]
    end
    outbox --> relay[Event relay<br/>every 0.5 s]
    relay --> topic[[Kafka topic]]
    topic --> consumers[Consumers]
```

Saving to PostgreSQL and sending to Kafka cannot be one transaction. If we sent the
event ourselves after saving, a crash in between would lose it. So the event is saved
with the change, and a job sends it afterwards.

| Promise | How it is kept |
|---|---|
| No event is lost | It stays in the outbox until Kafka confirms it |
| No event without its change | Both are saved in the same transaction |
| Events of one order stay in order | The next one is sent only after the previous one arrived |
| An event can arrive twice | A crash can happen before we save that it was sent. Consumers ignore a `ce_id` they have already seen |

While Kafka is down, everything else keeps working and events wait. Only one server
at a time sends events. If it crashes, another one takes over within 30 seconds.

## Reading events

A consumer implements `EventConsumer` and passes each message to `EventInbox`, which
saves the event ID in the same transaction as the changes. If the event arrives again,
the ID is already there and nothing happens.

| Problem | What happens |
|---|---|
| The database is down | The event is tried again until it works, at most 30 seconds apart |
| The event itself fails | After 3 more tries it becomes a dead letter, and the next event continues |
| A server crashes | Kafka gives its partitions to another server after about 45 seconds |

Events of different topics arrive in any order, and so does a dead letter that is
retried later. Consumers must get the same result in every order.

Three consumers read events: `reporting` builds the reports, `orders` follows the shipments, and
the notification service saves the [emails](emails-and-reports.md) to customers. Only `reporting` can be
rebuilt, because rebuilding the others would repeat emails or old changes.

## Finding and fixing problems

System admins use these endpoints:

| Endpoint | Purpose |
|---|---|
| `GET /api/v1/events/status` | Shows events that wait for Kafka, wait for a consumer, or are dead letters |
| `GET /api/v1/events/dead-letters` | Shows what failed and why |
| `POST /api/v1/events/dead-letters/{id}/retry` | Handles it again, after the cause is fixed |
| `DELETE /api/v1/events/dead-letters/{id}` | Gives up on it |
| `POST /api/v1/events/read-models/reporting/rebuild` | Deletes the report data and builds it again from all events |

Each service has its own outbox and dead letters, and so its own copy of these endpoints. Those of
the other services start with `/api/v1/services/notifications/events` and
`/api/v1/services/payments/events`. The
folder `contracts/events` has an example of every event.

A job checks every 5 minutes and logs an error if events are stuck.

During a rebuild, users see the old report until the new one is complete. If it fails,
the old one stays. Dead letters are tried again, including those that were discarded.
Kafka keeps our events forever, because a rebuild needs all of them.

## Topics

Each module has one topic. The order ID is the key, so Kafka puts all events of an
order in the same partition, which keeps them in order. There is no order between
the topics.

| Topic | Type | When |
|---|---|---|
| `atlas.orders` | `order.placed.v1` | The customer placed the order, before it is paid |
| | `order.confirmed.v1` | It is paid and can be shipped |
| | `order.rejected.v1` | There was not enough stock |
| | `order.cancelled.v1` | The stock and the money were given back |
| `atlas.payments` | `payment.authorized.v1` | The money is held |
| | `payment.declined.v1` | The bank said no |
| | `payment.captured.v1` | We have the money |
| | `payment.capture-failed.v1` | The provider refused to take the money |
| | `payment.voided.v1` | The held money was released |
| | `payment.refunded.v1` | One refund reached the customer |
| `atlas.shipments` | `shipment.packed.v1` | The parcel is packed, but maybe not paid |
| | `shipment.shipped.v1` | The carrier has it |
| | `shipment.delivered.v1` | The customer has it |
| | `shipment.delivery-failed.v1` | The carrier gave up |

## Format

The value is JSON. The headers follow [CloudEvents](https://cloudevents.io):

| Header | Meaning |
|---|---|
| `ce_id` | Identifies the event. It stays the same when the event is sent again |
| `ce_type` | The name and version |
| `ce_time` | When it happened |
| `ce_source`, `ce_specversion` | Always `/atlas-commerce` and `1.0` |
| `ce_correlationid` | Finds the logs of the request that caused it. It can be missing |
| `traceparent` | Continues the [trace](observability.md) of that request. It can be missing |

## Changing an event

- Adding a field is allowed. Consumers ignore fields they do not know.
- For any other change, publish a new version, such as `order.placed.v2`, next to
  the old one until nobody reads the old one.
- Events never contain names, addresses, emails or payment tokens, because they are
  copied to many places and cannot be deleted one by one.

`EventContractTests` fails when the form of an event changes.