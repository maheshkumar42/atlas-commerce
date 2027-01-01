# Runbooks

What to do about each alert. They arrive by email: read them at http://localhost:8025.

| Severity | Meaning |
|---|---|
| Critical | Customers notice it, or money is wrong. Look now |
| Warning | Atlas repairs itself, or it can wait. Look today |

## First, for every alert

1. Open the [dashboard](http://localhost:3000). When did it start, and what else changed then?
2. Look at **What the services need**. If something there is down, start with that. The rest is often
   a result of it.
3. Find an example. [Observability](observability.md) shows how to search for a trace.
4. Read the logs of the service that the trace points to. Search for the trace ID.

Rather wait than repeat things by hand. Every step of an order is safe to repeat, and jobs do that by
themselves.

After an outage, orders do not continue all at once. Each waits for its next attempt, which can take
up to an hour. `POST /api/v1/managed-orders/{id}/retry` continues one now.

## ServiceSilent

**What customers notice:** it depends on the service. Without `atlas-gateway`, `atlas-core` or
`atlas-identity-service`, soon nothing works. Without the notification service, only emails are late.

1. Does it still run? `docker compose ps`
2. If not, why did it stop? Read the last lines: `docker compose logs --tail 100 <service>`. Exit code
   137 means that it needed too much memory.
3. Start it again: `docker compose up -d <service>`.
4. If it runs, it cannot reach Prometheus. Its log says "Failed to publish metrics".

If all services are silent at the same moment, Prometheus was probably restarted, or the computer
was asleep.

## RequestsFail

**What customers notice:** errors.

1. The chart **Failed requests** shows which services fail. The one that is deepest is the cause: the
   gateway and the core only pass on errors of others.
2. Find examples in Grafana with `{ status = error }`.
3. The panel **Systems that we do not call**, at the bottom, shows who stopped calling whom. That system
   is the problem. After the repair, calls start again by themselves within about 5 seconds.
4. 503 means that a service is down, 504 that it is too slow, and 500 that we have a bug.
5. If it started with a new version, go back to the old one first, and look for the bug later.

## RequestsSlow

**What customers notice:** long waiting times.

1. The chart **95% of requests are faster than** shows which service is slow.
2. Look at a slow example with `{ kind = server && duration > 2s }`. The longest step without a longer
   step inside is the cause.
3. Compare with **Database connections in use** and **Payment provider: slowest 5%**.

## DependencyDown

**What customers notice:**

| Down | Effect | What happens afterwards |
|---|---|---|
| `db` | Everything that needs this service fails | It works again at once |
| `kafka` | Nothing. Emails and reports are late | Events wait in the outbox, and are sent |
| `redis` | Almost nothing. The gateway does not limit requests | It works again at once |
| `mail` | Emails are late | They are sent for up to a day |

1. If only one service complains, its network or password is wrong. If all complain, the system itself
   is down.
2. Is it running? `docker compose ps`
3. Start it again, for example `docker compose up -d kafka`. It keeps its data.

## PaymentProviderFails

**What customers notice:** they can order, but the order is not confirmed.

1. Does the provider have a known outage? Here, look at `docker compose logs payment-simulator`.
2. Is it all requests or only some? See the traces of `atlas-payment-service`.
3. Do not cancel orders, and never pay by hand. We do not know whether the money is held, and Atlas
   asks the provider with the same key. So nobody pays twice.
4. Orders that are not confirmed after 24 hours are cancelled, and the money is given back. For a
   longer outage, increase `atlas.orders.finish-within`.
5. Afterwards, continue the waiting orders. See [OrdersStuck](#ordersstuck).

## OrdersStuck

**What customers notice:** their order is not confirmed, or their parcel does not leave.

1. As an order manager, open `GET /api/v1/managed-orders/stuck`. It shows the last problem of each
   order.
2. If another alert is active, solve that one first.
3. Then continue the orders with `POST /api/v1/managed-orders/{id}/retry`, or wait up to an hour.
4. If one order stays, search its trace with `{ .order.id = "<id>" }`.

## EventsDoNotReachKafka

**What customers notice:** nothing. Emails and reports are late.

1. If Kafka is down, see [DependencyDown](#dependencydown).
2. If not, the job of this service does not work. Search its log for `EventRelay`.
3. Is one event the problem? It holds back only the events of the same order. See
   `GET /api/v1/events/status`, or `/api/v1/services/<name>/events/status` for the other services.

Never delete events from the outbox. Other services would not hear about what happened.

## ConsumerIsBehind

**What customers notice:** emails are late, or an order does not show that the parcel has left.

1. In the chart **Events waiting for a consumer**, does the number fall? Then it catches up, and you
   only have to wait.
2. If it stays the same, the consumer waits for something, usually its database. Read its log.
3. If it rises, it is too slow. Start another copy of the service. Each topic has 3 partitions, so more
   than 3 copies do not help.

## DeadLetters

**What customers notice:** one of them may miss an email, or a report has a wrong number.

1. As a system admin, open `GET /api/v1/events/dead-letters`, or
   `/api/v1/services/notifications/events/dead-letters`. It shows the error.
2. Repair the cause first, which is usually a bug.
3. Then handle the event again with `POST .../dead-letters/{id}/retry`.
4. Give up with `DELETE .../dead-letters/{id}` only if you know what is lost.

## PaymentDiscrepancies

**What customers notice:** perhaps they paid too much, or got something without paying.

1. As a payment manager, open `GET /api/v1/payment-reconciliations`, and then the newest one.
2. The type says where to start:

| Type | Meaning |
|---|---|
| `UNKNOWN_TO_US` | The provider holds money, but we have no such payment |
| `MISSING_AT_PROVIDER` | We have a payment that the provider does not know |
| `DIFFERENT` | The amount or the state differs |
| `UNRESOLVED` | We have been waiting for an answer for over an hour |

3. Compare with the audit log and with the trace of the order.
4. Correct it only when you know the cause, and never directly in the database.

On your computer, this also happens after a restart of the payment simulator, because it forgets
everything.

The alert ends when the next comparison, at 4:00 UTC, finds nothing.
`POST /api/v1/payment-reconciliations` starts one now.

## EmailsWait

**What customers notice:** no email about their order.

1. If the mail server is down, see [DependencyDown](#dependencydown).
2. If not, the notification service cannot get the address or the parcel. Its log says "Could not send
   email". Check the identity and the fulfillment service.

## EmailsGivenUp

**What customers notice:** they never got an email.

1. Look at `GET /api/v1/notifications?state=FAILED`.
2. If there was a long outage, send them again with `POST /api/v1/notifications/{id}/send-again`.
3. If it is only one customer, the address is probably wrong.

## BackupsFail

**What customers notice:** nothing. But if the databases get lost now, so do the newest orders.

1. Is it running? `docker compose ps backup`. Start it with `docker compose --profile backup up -d backup`.
2. What does it say? `docker compose logs --tail 50 backup`. Often, the disk is full.
3. Make a backup now: `docker compose exec backup backup now`. It says whether that works.

If you no longer want backups, the alert ends a day after you have stopped them.
[Backup](backup.md) explains how it works.

## DatabaseConnectionsBusy

**What customers notice:** slow answers, and then errors.

1. Which queries are running? `docker compose exec postgres sh -c 'psql -U "$POSTGRES_USER" -c "SELECT datname, state, now() - query_start AS time, left(query, 80) FROM pg_stat_activity WHERE state <> '"'idle'"' ORDER BY time DESC"'`
2. Many short ones: there are more requests than usual. One long one: it probably blocks the others.
3. Restarting the service frees its connections, and is safe.

## When data is lost or wrong

This is not an alert, because Atlas cannot know it. If the databases are gone, or a mistake changed a lot of
them, go back to an earlier moment with [scripts/restore.py](backup.md#restore). For a few wrong rows, this is
too much: everything that happened since then would be lost.

## Practise

`scripts/incident.sh start` breaks something and does not say what. Find it with this page, and end it
with `scripts/incident.sh end`. No data gets lost.

After a real incident, write down what happened, how we noticed it, and what would have made it
shorter. If an alert was missing, add it. If one was useless, remove it.

## What no alert notices

- Prometheus, Alertmanager or the mail server for alerts being down. In production, something outside
  has to check them.
- A service that has never sent metrics, because `METRICS_ENABLED` is off.
