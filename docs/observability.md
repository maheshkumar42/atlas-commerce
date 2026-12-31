# Observability

How to find out what happened to a request or an order.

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
| `TRACING_ENABLED` | Sends traces to Tempo. Off by default |
| `TRACING_SAMPLE` | Which part of the requests is recorded, from 0 to 1. The default is 1 |
| `TRACING_URL` | The address of Tempo, or of any other tool that understands OpenTelemetry |

While Tempo is down, Atlas works as usual, and those traces are lost.
