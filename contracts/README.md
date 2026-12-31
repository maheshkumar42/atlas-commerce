# Contracts

Examples of everything that services send to each other. Nobody shares classes, so these files
are the only agreement.

| Folder | What it describes | Sender |
|---|---|---|
| `events` | Every event in Kafka. The file name is its type | `payment.*` come from the payment service, `shipment.*` from the fulfillment service, and all others from the core |
| `http` | The internal API. `permission` is what the caller needs | `payment-*` are answered by the payment service, `*shipment*` by the fulfillment service, `products` by the catalog service, `*reservation*` and `stock-levels` by the inventory service, and `service-token*` and `customer-email` by the identity service |

Both sides test the same file. The sender's tests fail if it sends something else. The
receiver's tests use the example as input, so they fail if it cannot read it.

## Changing a contract

- **Adding a field** to an event or an answer is always safe, because receivers ignore what they do
  not know. Change the sender and the file together.
- **Every other change** needs a new version, such as `order.placed.v2` or `/internal/v2`. Send
  both until every receiver reads the new one, and then remove the old one.

CI runs `scripts/check-contracts.py`, which fails if a change breaks this rule. For a deleted file,
it only prints a warning, because it cannot know whether someone still needs it.
