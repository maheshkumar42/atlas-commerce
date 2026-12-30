# Emails and reports

Both follow the orders from a distance. If they fail, customers can still buy.

## Emails to customers

| Event | Email |
|---|---|
| `order.confirmed.v1` | We received your order |
| `order.rejected.v1` | We cannot accept your order |
| `order.cancelled.v1` | Your order was cancelled |
| `shipment.shipped.v1` | Your order is on its way, with the tracking number |
| `shipment.delivered.v1` | Your order was delivered |
| `shipment.delivery-failed.v1` | We could not deliver your order |
| `payment.refunded.v1` | We sent you a refund |

The notification service saves an email for each event, and a job sends it a few seconds later. It
asks the core for the email address and the tracking number just before that.

| Problem | What happens |
|---|---|
| The event arrives twice | Its ID is the key of the email, so there is only one |
| The mail server or the core is down | We try again after a minute, and then less and less often |
| It is down for more than 24 hours | We give up on that email. A manager can still send it again |
| Several servers run the job | Each email is locked by one of them, and the others skip it |
| The server crashes while sending | The email is sent again, maybe for the second time |
| An email waits for over an hour | The log has an error every 5 minutes |

Emails about the same order go out in the order in which their events arrived. Events that
are older than 24 hours cause no emails, for example when the service reads all events again.

Order managers use these endpoints of the notification service:

| Endpoint | Purpose |
|---|---|
| `GET /api/v1/notifications?orderId=...` | Shows the emails about an order |
| `GET /api/v1/notifications?state=FAILED` | Shows the emails that we gave up on |
| `POST /api/v1/notifications/{id}/send-again` | Sends one again |

Password emails work differently, see ADR-017 in the [decisions](decisions.md).

## Reports

| Endpoint | Shows | Built from | Who |
|---|---|---|---|
| `GET /api/v1/reports/sales` | Orders and money by day | Events | `reports:read` |
| `GET /api/v1/reports/best-sellers` | What sells best | Events | `reports:read` |
| `GET /api/v1/reports/payments` | How many payments fail | Events | `reports:read` |
| `GET /api/v1/reports/shipping` | How fast parcels leave and arrive | Events | `reports:read` |
| `GET /api/v1/reports/stock` | Units of each product and warehouse | Copy | `stock:read` |
| `GET /api/v1/reports/warehouses` | Totals of each warehouse | Copy | `stock:read` |
| `GET /api/v1/reports/low-stock` | What to order next | Copy and events | `stock:read` |

- Reports from events are about a second old. A system admin can [rebuild](events.md) them.
- Reports from the copy are up to 5 minutes old.
- Times are medians: half of the parcels were faster. One lost parcel does not change them much.
- Opening a report never reads the tables that orders use.