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

## Topics

Each module has one topic. The order ID is the key, so Kafka puts all events of an
order in the same partition, which keeps them in order. There is no order between
the two topics.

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

## Format

The value is JSON. The headers follow [CloudEvents](https://cloudevents.io):

| Header | Meaning |
|---|---|
| `ce_id` | Identifies the event. It stays the same when the event is sent again |
| `ce_type` | The name and version |
| `ce_time` | When it happened |
| `ce_source`, `ce_specversion` | Always `/atlas-commerce` and `1.0` |
| `ce_correlationid` | Finds the logs of the request that caused it. It can be missing |

## Changing an event

- Adding a field is allowed. Consumers ignore fields they do not know.
- For any other change, publish a new version, such as `order.placed.v2`, next to
  the old one until nobody reads the old one.
- Events never contain names, addresses, emails or payment tokens, because they are
  copied to many places and cannot be deleted one by one.

`EventContractTests` fails when the form of an event changes.