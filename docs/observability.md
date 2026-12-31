# Observability

How to see whether Atlas is well, and to find out what happened to a request or an order.

| Question | Where to look |
|---|---|
| Should somebody look now? | [Alerts](#alerts) arrive by email |
| Is something wrong, and since when? | Metrics: the dashboard in Grafana |
| What does a service need, and is it down? | `/actuator/health` of the service |
| Where did this request spend its time or fail? | Traces |
| Why did it fail? | Logs |

## Metrics

Start Prometheus, which stores numbers, together with Tempo and Grafana:

```bash
docker compose --profile monitoring up -d
```

Set `METRICS_ENABLED=true` in `.env` and restart the services. Then open http://localhost:3000. The
dashboard starts with the question whether everything is all right:

| If this looks wrong | It means |
|---|---|
| Failed requests, or slow ones | The charts below show which service it is |
| Stuck orders | A job tries again, but it does not work. See `GET /api/v1/managed-orders/stuck` |
| Dead letters | A consumer has a bug, or an event is broken. See [events](events.md) |
| Payment discrepancies | We and the payment provider disagree about money |
| Events waiting in the outbox | Kafka is down, or no server sends events |
| Orders are placed but not confirmed | Inventory, payments or the provider do not answer |

A dot in a chart of response times is one request. Click on it to open its trace.

Metrics are for noticing problems. After a crash, a few orders can be missing in them. The reports
are exact.

### Adding a metric

- **How often something happens:** publish an event. `EventOutbox` counts all of them.
- **How much of something there is:** add a bean that implements `Measured`.
- Never use an ID, an email or anything else with many values as a tag. Each value costs memory
  forever. IDs belong in traces.

## Alerts

Prometheus checks the rules in `monitoring/alerts.yaml` every 15 seconds. Alertmanager combines alerts
with the same cause and sends an email, and another one when the problem is solved. Read them at
http://localhost:8025. [Runbooks](runbooks.md) say what to do about each.

An alert must mean that somebody has to do something. So there is none for a busy processor or a
single error in a log.

To add one:

1. Write the rule in `monitoring/alerts.yaml`.
2. Write in `monitoring/alerts.test.yaml` when it must come, and when not.
3. Write in `docs/runbooks.md` what to do.

`scripts/check-alerts.sh` fails if one of them is missing. CI runs it on every change.

## Health

| Path | Question | If the answer is no |
|---|---|---|
| `/actuator/health/liveness` | Does the process work? | Restart it |
| `/actuator/health/readiness` | Can it take requests? | Send none until it can |
| `/actuator/health` | Does everything work that it needs? | Somebody should look |

Only the last one checks the database, Kafka, Redis and the mail server. A restart does not repair
them, and without Redis or Kafka, customers can still order.

## Traces

A trace shows every step of one request, in all services, and how long each took. It includes the
events that the request caused and what their consumers did.

Start Tempo, which stores traces, and Grafana, which shows them:

```bash
docker compose --profile monitoring up -d
```

Set `TRACING_ENABLED=true` in `.env` and restart the services. Then open http://localhost:3000,
choose **Explore**, and search with TraceQL:

| To find | Search for |
|---|---|
| An order | `{ .order.id = "<id>" }` |
| The events of an order, a payment or a shipment | `{ .event.key = "<order id>" }` |
| The request that a customer complains about | `{ .correlation.id = "<X-Correlation-Id>" }` |
| Slow requests | `{ kind = server && duration > 1s }` |
| Failed steps | `{ status = error }` |

A new trace appears in the search after about half a minute. With its trace ID, you find it at once.

An order often has more than one trace. If a service is down, a job continues the order later, and
the job starts a new trace. The search for the order ID finds all of them.

## Logs

Every line that belongs to a request has two IDs:

| ID | Where it comes from |
|---|---|
| Correlation ID | The client can send it. Every answer has it in `X-Correlation-Id` |
| Trace ID | Atlas creates it, also when Tempo is not running |

## How a trace gets from one service to the next

- **HTTP:** in the header `traceparent`, which `ServiceClients` adds.
- **Events:** the outbox saves the `traceparent` with the event, because a job sends it later. The
  consumer continues from there.
- **Background work:** `AsyncConfiguration` passes it on to the other thread.

The gateway ignores traces that clients send, and the payment provider does not see ours.

## What is not in a trace

- Health checks and runs of jobs that find nothing to do.
- Access tokens, passwords, emails and addresses. Never add them.

## Settings

| Variable | Meaning |
|---|---|
| `METRICS_ENABLED` | Sends metrics to Prometheus every 15 seconds. Off by default |
| `METRICS_URL` | The address of Prometheus, or of any other tool that understands OpenTelemetry |
| `TRACING_ENABLED` | Sends traces to Tempo. Off by default |
| `TRACING_SAMPLE` | Which part of the requests is recorded, from 0 to 1. The default is 1 |
| `TRACING_URL` | The address of Tempo, or of any other tool that understands OpenTelemetry |

While Tempo or Prometheus is down, Atlas works as usual. Those traces and numbers are lost, and
each service logs a warning every 15 seconds.
