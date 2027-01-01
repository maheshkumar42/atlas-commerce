# Architecture Decision Records

Add new decisions at the end. Do not rewrite an old one: mark it as superseded
and link to its replacement.

If you read only a few, take these:

| Question | Decisions |
|---|---|
| Why did one application become eight? | 001, 037, 038, 042 |
| How does an order survive every failure? | 008, 021, 022, 031, 032 |
| How is money safe? | 007, 024, 025, 034, 065 |
| How is stock never oversold? | 010, 011 |
| How do services tell each other what happened? | 026, 027, 028, 029 |
| What if a part is slow or down? | 049, 052, 058, 059 |
| How does a new version reach customers? | 043, 062, 064, 066 |

## ADR-001: Start with a modular monolith

- **Status:** Accepted, and done. ADR-037 began to split it into services
- **Context:** The module boundaries are unproven, and one developer runs it.
- **Decision:** Build one application with enforced module boundaries.
- **Alternatives:** Microservices from the start; an unstructured monolith.
- **Consequences:** Simple to run, test and change. Modules cannot scale or
  deploy independently until they are extracted.

## ADR-002: Use PostgreSQL

- **Status:** Accepted
- **Context:** Stock and payments need strong transactions and constraints.
- **Decision:** Use one PostgreSQL database with one schema per module, and no
  foreign keys between modules.
- **Alternatives:** MySQL; MongoDB; one database per module.
- **Consequences:** The database can enforce key rules. References between
  modules must be checked by the application.

## ADR-003: Use JPA, with SQL where it matters

- **Status:** Accepted
- **Context:** Most operations load, change and save one aggregate. Stock
  updates need precise control under concurrency.
- **Decision:** Use JPA/Hibernate by default, and explicit SQL for critical
  stock updates and reports. Flyway owns the database schema.
- **Alternatives:** jOOQ or JDBC everywhere; JPA only.
- **Consequences:** Less repetitive code, but two styles of data access and a
  need to watch for N+1 queries.

## ADR-004: Organize code by business module

- **Status:** Accepted
- **Context:** Packages grouped by technical layer hide business boundaries.
- **Decision:** Group code by module first and by layer inside it. Verify the
  boundaries with Spring Modulith.
- **Alternatives:** Layer-first packages; one Maven module per domain.
- **Consequences:** Modules are easier to extract. Some small types are
  duplicated between modules on purpose.

## ADR-005: Add Kafka after the core flow works

- **Status:** Accepted, and done: ADR-026 added Kafka
- **Context:** Messaging adds duplicates, ordering problems and operating cost.
- **Decision:** Start with in-process events. Add Kafka with an outbox in
  Phase 8.
- **Alternatives:** Kafka from the start; direct calls only.
- **Consequences:** The core flow is easier to build. Event handlers must be
  safe to repeat from the start.

## ADR-006: Use Docker for local infrastructure

- **Status:** Accepted
- **Context:** Setup must be repeatable, and tests need a real database.
- **Decision:** Use Docker Compose for local services and Testcontainers for
  integration tests.
- **Alternatives:** Local installations; an in-memory database such as H2.
- **Consequences:** Tests match production behavior more closely, but they need
  Docker and run more slowly.

## ADR-007: Treat payments as a remote system

- **Status:** Accepted
- **Context:** A real provider can be slow, fail or lose a response.
- **Decision:** Run the simulator as a separate process. Save the intent, call
  the provider, then save the result.
- **Alternatives:** A fake Java class inside the application.
- **Consequences:** Failure handling is real and testable. Pending states and
  reconciliation are required.

## ADR-008: Let orders coordinate the purchase

- **Status:** Accepted
- **Context:** A purchase spans inventory, payments and fulfillment, which must
  not share a transaction.
- **Decision:** The `orders` module saves its progress and coordinates each
  step. A recovery job continues unfinished orders.
- **Alternatives:** One large transaction; modules reacting to each other's
  events with no coordinator.
- **Consequences:** The flow is visible in one place and survives extraction.
  `orders` depends on several modules, and compensation must be written.


## ADR-009: Cache single products in Redis

- **Status:** Accepted
- **Context:** Product pages are read often and change rarely.
- **Decision:** Cache products by ID for five minutes. Remove an entry after
  each committed change. If Redis fails, read from PostgreSQL.
- **Alternatives:** No cache; a cache in each application's memory, which would
  show different values on different servers.
- **Consequences:** Repeat reads skip the database. If Redis cannot be reached
  during a change, or a read overlaps with it, an old value can remain for up to
  five minutes. Placing an order must therefore always read prices from
  PostgreSQL.


## ADR-010: Keep stock totals and a ledger

- **Status:** Accepted
- **Context:** Checking stock must be fast, every change must be explainable,
  and clients retry requests after timeouts.
- **Decision:** Save the current totals and an append-only ledger entry in the
  same transaction. Every change carries an idempotency key, and repeating it
  returns the first result.
- **Alternatives:** Totals only, which cannot explain a wrong number; a ledger
  only, which must be added up for every check.
- **Consequences:** The totals can always be checked against the ledger.
  Mistakes are corrected with a new entry, never by editing an old one.
  Inventory does not check that a SKU exists in the catalog.

  
## ADR-011: Prevent overselling with atomic updates

- **Status:** Accepted
- **Context:** Many customers can try to buy the same last item at once.
- **Decision:** Check and change stock in one SQL statement. Update several
  items in SKU order, in one transaction. Lock a reservation while its state
  changes.
- **Alternatives:** Optimistic locking, which retried about 20,000 times for
  5,000 requests; pessimistic locking, which was seven times slower; a Redis
  lock, which adds a system that can fail while PostgreSQL already protects the
  row.
- **Consequences:** Overselling is impossible, and popular items stay fast. The
  stock rules live in SQL, so they are tested against a real database.

## ADR-012: Report wrong stock totals, but repair them by hand

- **Status:** Accepted
- **Context:** A bug or a manual database change could make totals wrong.
- **Decision:** Compare totals, ledger and reservations every night and log any
  difference. A manager can rebuild one item from the ledger.
- **Alternatives:** Automatic repair, which would hide the cause.
- **Consequences:** Problems become visible, but someone must act on them. The
  check reads the whole ledger, so it will need a starting point as it grows.



## ADR-013: Use short access tokens and one-time refresh tokens

- **Status:** Accepted
- **Context:** Checking the database on every request is slow, but a signed
  token cannot be taken back once it is issued.
- **Decision:** Use signed access tokens (HS256) that last 10 minutes, and
  refresh tokens that work once and are stored only as hashes.
- **Alternatives:** Server sessions; long-lived tokens; an external identity
  provider such as Keycloak.
- **Consequences:** Most requests need no lookup, and stolen refresh tokens are
  detected. Removing access can take up to 10 minutes. ADR-040 replaced HS256 with
  a public and a private key.

## ADR-014: Check permissions, not roles

- **Status:** Accepted
- **Context:** Responsibilities move between roles over time.
- **Decision:** Endpoints check permissions such as `stock:manage`. Roles and
  their permissions are defined in code.
- **Alternatives:** Checking roles directly; editing permissions in the
  database.
- **Consequences:** Changing a role is a small, reviewed code change, but it
  needs a deployment.

## ADR-015: Count password checks in PostgreSQL and requests in Redis

- **Status:** Accepted
- **Context:** Attackers guess passwords, sometimes from many IP addresses. Redis
  is only a cache here, and may lose data.
- **Decision:** Limit password checks per account in PostgreSQL, and requests per
  IP address in Redis. If Redis fails, requests are allowed.
- **Alternatives:** Both in Redis, which would allow unlimited guessing while it
  is down; locking the account until an administrator unlocks it.
- **Consequences:** Password protection never depends on Redis. An attacker can
  block a login for 15 minutes, but a password reset removes the block.

## ADR-016: Save audit entries in the same transaction as the change

- **Status:** Accepted
- **Context:** An audit log is only useful if it is complete.
- **Decision:** Services write audit entries explicitly, in the transaction of
  the change. The table belongs to the platform, not to a business module.
- **Alternatives:** Logging every HTTP request, which misses the meaning of a
  change; events, which could be lost before Phase 8.
- **Consequences:** A change and its entry are saved together, or not at all.
  Developers must remember to add the call for new features.

## ADR-017: Identity sends its own security emails

- **Status:** Accepted
- **Context:** The notifications module will store its messages so it can send
  them again. A stored reset code could be stolen.
- **Decision:** Identity sends reset codes itself and stores only their hashes.
- **Alternatives:** Sending them through the notifications module.
- **Consequences:** If the mail server fails, the email is lost and the user must
  ask for another code.

## ADR-018: Keep prices out of the cart

- **Status:** Accepted
- **Context:** Prices, promotions and products can change while a cart is open.
- **Decision:** A cart stores only SKUs, quantities and a promotion code. Totals
  are calculated on every request from the prices in PostgreSQL. Tax is rounded
  once per order.
- **Alternatives:** Saving the price when an item is added, which would need a
  rule for how long an old price stays valid.
- **Consequences:** A cart always shows what the customer would pay now. The
  total can change before checkout, so placing an order must compare it with the
  total the customer saw.

## ADR-019: Promotions cannot be edited

- **Status:** Accepted
- **Context:** Changing a running promotion would break a promise to customers
  and make old discounts hard to explain.
- **Decision:** A promotion can only be created and deactivated.
- **Alternatives:** Editing with a history of versions.
- **Consequences:** A correction needs a new code. Limits on how often a code can
  be used are not supported yet.

## ADR-020: Recognize a cart that was already ordered

- **Status:** Accepted
- **Context:** An idempotency key stops a repeated request, but two browser tabs
  send different keys for the same cart.
- **Decision:** Every change gives the cart a new revision. An order stores the
  revision, and a unique index allows one open order per revision. Emptying the
  cart also needs the same revision, so it never removes a later change.
- **Alternatives:** Locking the cart while an order is placed, which would keep a
  transaction open across modules.
- **Consequences:** After a rejection or cancellation, the same cart can be
  ordered again.

## ADR-021: Finish orders from their saved state

- **Status:** Accepted. ADR-023 changed when the job runs
- **Context:** Placing or cancelling an order changes several modules, and the
  application can stop between two steps.
- **Decision:** Each step is saved on its own and is safe to repeat. The request
  runs the steps at once. A job every few seconds continues orders that were left
  unfinished for a minute, and cancels orders that were not paid in time.
- **Alternatives:** One transaction across all modules, which breaks as soon as a
  module or the payment provider is remote.
- **Consequences:** After an error, the customer may see `CREATED` or
  `CANCELLING` for a short time. Clients must check the state of an order.

## ADR-022: Remember payments that were cancelled before they started

- **Status:** Accepted
- **Context:** An order can be cancelled just before its payment starts. The
  payment would then hold money for an order that is already cancelled.
- **Decision:** Cancelling creates the payment as `VOIDED` if there is none. Each
  order can have only one payment, so a late request finds it and stops.
- **Alternatives:** Checking the order again after the payment, which fails if
  the application stops in between.
- **Consequences:** The payments table also has rows for payments that never
  reached the provider.

## ADR-023: Wait longer between attempts

- **Status:** Accepted. Changes when the job of ADR-021 runs. ADR-031 adds a time limit.
- **Context:** While the payment provider is down, every new order stays
  unfinished. Asking for all of them every few seconds would make things worse.
- **Decision:** Each order stores the time of its next attempt. It waits half as
  long as it has been stuck, between a minute and an hour. An order is never
  cancelled only because its payment has no result yet.
- **Alternatives:** A fixed waiting time; cancelling after 15 minutes, although
  the payment may have worked.
- **Consequences:** After a long outage, an order can wait up to an hour more.
  The customer can cancel it at any time.

## ADR-024: Reserve the money of a refund before asking the provider

- **Status:** Accepted
- **Context:** Two refunds at the same time, or a refund without an answer, could
  together return more than the customer paid.
- **Decision:** A refund is saved as `PENDING` and counts towards the limit before
  the provider is called. If the provider refuses it, the money becomes available
  again. The database also checks the total.
- **Alternatives:** Counting only successful refunds, which misses the ones that
  are still running; relying on the provider's own check.
- **Consequences:** While a refund has no answer, its money cannot be used for
  another refund. A job repeats the request with the same key.

## ADR-025: Reconciliation reports differences and never repairs them

- **Status:** Accepted
- **Context:** A software error or a change made directly at the provider can make
  our payments differ from the provider's records.
- **Decision:** Every night we compare the last two days in both directions, save
  the result and log an error for differences. A payment admin decides what to do.
- **Alternatives:** Copying the provider's state automatically, which could hide
  an error or ship an order that is not paid.
- **Consequences:** Payments without a result are normally finished by repeating
  the request. Reconciliation reports them only after an hour.

## ADR-026: Write our own transactional outbox

- **Status:** Accepted
- **Context:** An event must never be lost, and never be sent for a change that was
  not saved. Spring Modulith has an event publication registry that can do this.
- **Decision:** We save events in our own table and send them with our own job. One
  server at a time sends, in the order the events were saved.
- **Alternatives:** The registry of Spring Modulith, which is less code. But it
  tracks each listener on its own and does not promise the order when it sends
  events again after an outage. Debezium reads the database log and needs no job,
  but adds a system to operate.
- **Consequences:** We maintain about 200 lines. Events arrive up to a second later.
  They can arrive twice, so consumers must check the event ID.

## ADR-027: One topic for each module, with versioned types

- **Status:** Accepted
- **Context:** Consumers need the events of one order in the right order, and must
  survive changes to our events.
- **Decision:** Each module has one topic with the order ID as key. The type has a
  version. The headers follow CloudEvents. Contract tests protect the JSON.
- **Alternatives:** One topic for each type, which loses the order between "placed"
  and "cancelled"; Avro with a schema registry, which is stricter but another system
  to run, and not needed while one team owns all consumers.
- **Consequences:** Consumers read types they do not need, and skip them.

## ADR-028: Remember event IDs to handle each event once

- **Status:** Accepted
- **Context:** Kafka can deliver an event twice. Adding the same refund twice would
  make a report wrong.
- **Decision:** Each consumer saves the event ID in the transaction that makes its
  changes. We never delete these IDs, because Kafka could deliver old events again.
- **Alternatives:** Transactions of Kafka, which do not include our database; changes
  that are harmless when repeated, which is not possible for sums.
- **Consequences:** One more row for each event and consumer. It does not cover
  calls to other systems, such as sending an email.

## ADR-029: Keep dead letters in the database

- **Status:** Accepted
- **Context:** An event that always fails must not block the events behind it, and
  must not get lost. Usually it is moved to a separate Kafka topic.
- **Decision:** We save it in a table with the error. An admin retries or discards it.
  If the database is down, no event becomes a dead letter. We wait instead.
- **Alternatives:** A dead-letter topic, which needs no database. But one event cannot
  be removed from a topic, and showing or retrying a single one needs extra tools.
- **Consequences:** Dead letters are easy to list, count and audit. Each service that
  we extract later needs its own table.

## ADR-030: Rebuild read models in one transaction

- **Status:** Accepted
- **Context:** After a bug in a report, its data must be built again from all events,
  while new events keep arriving.
- **Decision:** One transaction locks the consumer, deletes its data and handles every
  event again. It calls Kafka during the transaction, which we avoid elsewhere. Here it
  locks nothing that customers need.
- **Alternatives:** Moving the consumer back to the first event, which needs all servers
  to stop and shows incomplete reports in the meantime; building a second copy and
  switching, which is better for huge amounts of data but much more code.
- **Consequences:** Reports are always complete. New events wait until the rebuild ends.

## ADR-031: Give up on orders after a day

- **Status:** Accepted. Changes ADR-023, which waited without a limit.
- **Context:** If the payment provider never answers, an order stays unfinished forever.
  The customer does not expect to be charged days later.
- **Decision:** An order that is not confirmed after 24 hours is cancelled. This is safe,
  because a cancellation first finds out whether money is held. A cancellation itself
  never gives up. Instead, managers see it in a list of stuck orders.
- **Alternatives:** A short limit such as 15 minutes, which would cancel many good orders
  during an outage; asking a manager to decide about every order.
- **Consequences:** If Atlas was down for more than a day, it cancels the orders that
  were waiting.

## ADR-032: Test a crash at every commit

- **Status:** Accepted
- **Context:** Recovery code runs rarely, so its bugs stay hidden. Tests for a few chosen
  crashes only cover the cases we thought of.
- **Decision:** A test counts the commits and provider calls of a purchase, and repeats
  the purchase with a crash at each one. Then it checks the stock, the money, the cart
  and the events. Between these points nothing is saved, so no other crash is different.
- **Alternatives:** Killing real servers at random times, which is slow and hard to
  repeat. We do that by hand before a release.
- **Consequences:** A new step is tested without a new test. The tests take up to a
  minute.

## ADR-033: Calls start the shipping, events report its progress

- **Status:** Accepted
- **Context:** `orders` needs an answer when it requests or cancels a shipment. Packing and
  delivery take hours or days, so nobody can wait for them.
- **Decision:** `orders` calls `fulfillment` directly, and `fulfillment` answers later with
  events. The consumer only saves the new state of the order. A job then takes the payment
  or corrects the stock.
- **Alternatives:** Only events, where a cancellation could arrive after the parcel has left;
  calling the payment provider in the consumer, where one slow payment stops all orders.
- **Consequences:** After packing, it takes some seconds until the parcel may leave. While
  Kafka is down, packed parcels wait.

## ADR-034: One ID for each attempt to take the money

- **Status:** Accepted. Since ADR-065, the first ID follows from the order
- **Context:** After a refusal, a manager can try again or cancel. An older attempt that is
  still running must not take the money after the cancellation.
- **Decision:** The order saves an ID before each attempt. Repeating the same ID never starts
  a new attempt. A refusal deletes the ID, and only then the order can be cancelled.
- **Alternatives:** Trying again automatically, which annoys the customer's bank and usually
  fails again.
- **Consequences:** Every refused payment needs a decision by a manager.

## ADR-035: Save every email first, and send it at least once

- **Status:** Accepted
- **Context:** The mail server can be down or slow. BR-13 says that an email never changes or
  blocks an order.
- **Decision:** The consumer only saves the email, with the event ID as its key. A job sends it
  and tries again for 24 hours. Emails about one order go out one after another. We store no
  address, but ask `identity` for it when we send.
- **Alternatives:** Sending in the consumer, where a slow mail server stops all events; saving
  "sent" before sending, which loses emails after a crash.
- **Consequences:** A crash right after sending can cause a second copy of an email. An email
  that waits holds back the later ones about the same order.

## ADR-036: Reports read a copy of the stock

- **Status:** Accepted
- **Context:** Reports about the stock read every product, but must not slow down orders.
- **Decision:** A job copies the stock numbers every 5 minutes, in small steps, and writes only
  the changes.
- **Alternatives:** An event for every stock change, which doubles the writes of the busiest
  table for a report; reading the real table, which competes with orders.
- **Consequences:** The reports are up to 5 minutes old. `GET /api/v1/stock/{sku}` is always exact.

## ADR-037: Notifications leave the core first

- **Status:** Accepted
- **Context:** We want to split the monolith without a big rewrite. The first service also has to
  teach us how to do it.
- **Decision:** Start with notifications. No module depends on it, so nothing breaks if we make a
  mistake. It also has a real reason: it waits for a slow mail server.
  [Services](services.md) lists the order of the others.
- **Alternatives:** Starting with inventory, which would give the most, but every order needs it;
  staying with one application, which is enough for a small shop, but does not show how to grow.
- **Consequences:** Two programs to run and watch. Emails need the core to be up.

## ADR-038: Services share technical code and examples, but no business classes

- **Status:** Accepted
- **Context:** If two services share the class of an event, a change forces both to be deployed
  together.
- **Decision:** All services are in one repository and use the library `platform` for security,
  errors, events and the audit log. Each service declares only the fields it needs. The examples
  in `contracts` are tested on both sides.
- **Alternatives:** A shared library with all events; Pact or Spring Cloud Contract, which need a
  server or plugins for what a few JSON files can do here.
- **Consequences:** A change in `platform` reaches every service with its next build. Some small
  classes exist twice.

## ADR-039: One database and one user for each service

- **Status:** Accepted
- **Context:** Services that read each other's tables cannot change them.
- **Decision:** Each service has its own database and user on the same PostgreSQL server, and
  cannot connect to the others. `scripts/create-databases.sh` creates them.
- **Alternatives:** One server for each service, which costs more and can come later without a
  change in the code; one schema for each service, where a wrong permission is easily missed.
- **Consequences:** If the server fails, all services fail. Data that moves needs a script, such as
  `scripts/move-notifications.sh`. The consumer kept its name, so Kafka continued exactly where the
  old version had stopped.

## ADR-040: The core signs tokens with a private key

- **Status:** Accepted. ADR-051 moved the signing to the identity service
- **Context:** With HS256, everyone who can check a token can also create one. With several
  services, one stolen secret would open everything.
- **Decision:** The core signs with a private RSA key (RS256) and publishes the public key. Each
  service has a secret of its own, which it exchanges for a token with only its permissions.
- **Alternatives:** Keycloak, which brings user management that we already have; mutual TLS,
  which needs certificates for every service.
- **Consequences:** Changing the key ends all access tokens. Clients get a new one with their
  refresh token, so nobody has to sign in again.

## ADR-041: Clients use one gateway

- **Status:** Accepted
- **Context:** Every module that leaves the core would give clients another address, and each
  service would have to limit requests itself.
- **Decision:** Spring Cloud Gateway, in the version for Spring MVC, is the only way in. It holds no
  business rules and does not check tokens. It has its own small classes instead of using
  `platform`, because it has no database and no events.
- **Alternatives:** Nginx or Envoy, which are faster, but need another language for our error format
  and limits; the reactive version of Spring Cloud Gateway, which virtual threads make less useful
  and which would be the only reactive code here.
- **Consequences:** One more step for each request, and one more program that must run. The
  correlation filter exists twice.

## ADR-042: No server for configuration or discovery

- **Status:** Accepted
- **Context:** Spring Cloud offers a configuration server and Eureka. Both must run before anything
  else can start.
- **Decision:** Settings are in the code, and environment variables and secret files change them.
  Services find each other by name, which Docker and Kubernetes already support.
- **Alternatives:** Spring Cloud Config and Eureka; Consul; Vault, which would be a good next step
  for secrets that change by themselves.
- **Consequences:** A changed setting needs a restart of the service. Whoever deploys Atlas can see
  every setting in one place.

## ADR-043: One repository, but each service is deployed alone

- **Status:** Accepted. ADR-062 changed what CI compares with, so a service that failed is tested again
- **Context:** If services must be deployed together, we pay for microservices and get none of the
  benefit.
- **Decision:** All services stay in one repository. CI finds out which ones a change affects, and
  tests and builds only those. It rejects contracts that no longer fit the running services.
- **Alternatives:** One repository for each service, which needs published versions of `platform` and
  `contracts`; always building everything, which gets slower with each service.
- **Consequences:** A change in `platform` still builds every service that uses it. If CI fails for a
  service, a later change elsewhere does not test it again. Start CI by hand for that.

## ADR-044: Orders ask the payment service directly

- **Status:** Accepted
- **Context:** A customer wants to know at once whether the card was accepted. But a request to
  another service can fail in more ways than a method call.
- **Decision:** The core calls the payment service over HTTP, with the same operations that the
  module had. No answer, a timeout or an error of the service means "unknown", and the order asks
  again. A refused request is a bug, so it is saved as a problem of the order and never ignored.
- **Alternatives:** Commands and answers through Kafka, which would survive every outage by itself,
  but the customer would have to wait for the result in another way; a workflow engine such as
  Temporal, which is a lot to run for five steps.
- **Consequences:** An order needs both services at once to be confirmed at once. If the payment
  service is down, customers can still order, and their orders are confirmed later.

## ADR-045: The core does not start before its payments have moved

- **Status:** Accepted
- **Context:** If the core asked a payment service that does not know the old payments, it would hold
  the money of open orders a second time, and never release the first.
- **Decision:** A script copies the payments, compares the numbers and renames the old tables. A
  migration of the core fails as long as the old tables still have payments. The script refuses to
  work while the old core is running.
- **Alternatives:** Writing to both databases for some time, which avoids the interruption but is
  hard to get right with money; a warning in the instructions, which is easy to miss.
- **Consequences:** The shop stops for about a minute during this upgrade.

## ADR-046: A missing answer from the warehouse is an error, not a state

- **Status:** Accepted
- **Context:** Orders ask the fulfillment service to send, release or stop a parcel. As with
  payments, an answer can get lost.
- **Decision:** Every call either succeeds or throws `UnavailableException`. The order then keeps
  its state, and a job tries again. Unlike a payment, a parcel needs no result "unknown", because
  no customer waits for it, and no decision depends on it.
- **Alternatives:** Commands through Kafka, which would wait for the service by themselves. But a
  cancellation needs a clear answer before we return the money.
- **Consequences:** While the service is down, orders are confirmed as usual, and cancellations stay
  in `CANCELLING`. After an outage, it can take a minute or more until an order continues.

## ADR-047: One script moves the tables of every module

- **Status:** Accepted, extends ADR-045
- **Context:** Each module that leaves the core has to take its data with it, without losing or
  repeating anything.
- **Decision:** `scripts/move-service.sh` does it for every module. It also waits until the old core
  has sent all events of the module. Otherwise, the new service could publish a later event of the
  same order first.
- **Alternatives:** A script for each module, which would repeat the same checks; letting the new
  service read the old database, which would keep both tied together.
- **Consequences:** The names of the tables must stay the same during the move. They can change
  afterwards.

## ADR-048: The cart asks the catalog service for prices each time

- **Status:** Accepted
- **Context:** The cart needs names and prices, which now belong to another service. Customers pay
  these prices.
- **Decision:** The core asks for all products of a cart in one request, whenever it calculates the
  cart. It keeps no copy. It first reads the saved cart, closes the transaction, and then asks.
- **Alternatives:** Events with every change of a product, and a copy in the core. Then customers
  could order while the catalog is down, but possibly at an old price, and every product would have
  to be copied and kept in step. If the catalog fails too often, this is the next step.
- **Consequences:** Without the catalog service there is no cart and no new order. Each cart takes a
  few milliseconds longer. Only the catalog service still needs Redis for products.

## ADR-049: Only a clear answer can reject an order

- **Status:** Accepted
- **Context:** Every order needs stock, which now belongs to another service. That service can be
  down, or its answer can get lost.
- **Decision:** The answer says whether the stock is held. "Sold out" is a normal answer and not an
  error. After anything else, the order keeps its state, and a job asks again with the same order ID.
  The service holds the stock of an order only once.
- **Alternatives:** Answering with 409 when something is sold out. A wrong address or an old version
  can also give an error, and then we would reject orders that we could deliver.
- **Consequences:** Customers can order while the inventory service is down, and learn a little later
  whether everything is in stock. If an answer gets lost and the customer then cancels, the units can
  stay held for up to 15 minutes.

## ADR-050: The reports copy the stock numbers through the internal API

- **Status:** Accepted
- **Context:** The stock reports need all numbers, and the core can no longer read the tables.
- **Decision:** The core asks for up to 1,000 stock levels at a time, every 5 minutes. This needs its
  own permission, `stock:copy`, which cannot change anything.
- **Alternatives:** An event for each change. Every sale changes the stock at least twice, and the
  reports only need the newest numbers.
- **Consequences:** The reports stay up to 5 minutes old, as before. While the inventory service is
  down, they keep the last numbers.

## ADR-051: The core signs in like every other service

- **Status:** Accepted. Replaces the part of ADR-040 that says the core signs tokens
- **Context:** The core had the private key and created its own tokens. Whoever has this key can
  pretend to be any user.
- **Decision:** Only the identity service has the key. The core has a name and a secret. When it
  signs in, it says which permissions it needs, and it has one token for each service it calls.
- **Alternatives:** One token with all permissions of the core. Then a broken catalog service could
  take that token and capture payments.
- **Consequences:** One more secret, `CORE_SERVICE_SECRET`. A stolen secret of the core cannot create
  tokens for people.

## ADR-052: A short outage of the identity service must not matter

- **Status:** Accepted
- **Context:** Every request needs a token that somebody checks, and every call between services
  needs one too. Without care, one restart would stop everything.
- **Decision:** Services renew their tokens when half of the time is over, and use the old one if
  that fails. They keep the last public key for an hour while they cannot load it.
- **Alternatives:** Asking the identity service about each token. Roles would change at once, but
  every request would be slower and would need it.
- **Consequences:** A key that was taken back during an outage still works for up to an hour. After
  4 minutes without the identity service, calls between services can start to fail, and orders wait.

## ADR-053: Traces with OpenTelemetry, also through the outbox

- **Status:** Accepted
- **Context:** One order now passes through seven services. Logs show what each of them did, but not
  the order of the steps, or which one was slow.
- **Decision:** Every service records traces with OpenTelemetry and sends them to Tempo. An event is
  sent by a job, long after its request. So the outbox saves the trace together with the event.
- **Alternatives:** The Java agent of OpenTelemetry needs no code, but it cannot see that a row in
  the outbox belongs to a request, and it records every SQL statement. Only correlation IDs: they
  find the logs, but show no times.
- **Consequences:** One more column in the outbox. Recording every request is fine for development.
  With many customers, `TRACING_SAMPLE` must be much lower, and then some requests have no trace.

## ADR-054: Services send their metrics, instead of being asked for them

- **Status:** Accepted
- **Context:** Prometheus usually asks every service for its numbers. Then it needs a list of all
  services, and each of them, also the gateway, has a page with internal numbers to protect.
- **Decision:** Services send their metrics with OpenTelemetry, as they do with traces.
- **Alternatives:** The page `/actuator/prometheus` on a second port. It is more common, and
  Prometheus notices when a service does not answer.
- **Consequences:** Nothing new can be reached from outside. A service that stops only becomes
  silent, so an alert must look for missing numbers.

## ADR-055: Only `/actuator/health` checks other systems

- **Status:** Accepted
- **Context:** If the readiness of a service included Kafka, an outage of Kafka would take all
  services away from customers, although orders still work without it.
- **Decision:** Liveness and readiness look only at the service itself. `/actuator/health` and the
  dashboard show the database, Kafka, Redis and the mail server.
- **Alternatives:** Including only the database in the readiness. All copies of a service share one
  database, so there would be no other copy to send requests to. Clients get a clear 503 this way.
- **Consequences:** `/actuator/health` can answer with 503 while the service works. Load balancers
  must use the readiness.

## ADR-056: Alerts are about what customers notice, and are tested like code

- **Status:** Accepted
- **Context:** Alerts that come too often are ignored, and a rule with a typing error never comes.
  Nobody notices that before the first real incident.
- **Decision:** An alert exists only if somebody has to act on it. Critical ones are about customers
  and money. Every rule has a test and a runbook, and CI checks both.
- **Alternatives:** Alerts in Grafana. They are easier to click together, but harder to test and to
  review. Alerts about processors and memory: they often come when no customer has a problem.
- **Consequences:** Most problems need a few minutes until the email comes, because short ones solve
  themselves. Nothing checks the monitoring itself yet.

## ADR-057: Measure the whole system before tuning it

- **Status:** Accepted
- **Context:** We want Atlas to be faster, but guesses about slow parts are often wrong.
- **Decision:** A script starts a separate copy of Atlas and sends customers with k6 at a fixed rate,
  whether or not Atlas keeps up. We compare versions in turns, and keep a change only if the numbers are
  better in every round. The first results: search counts only up to 1,000 products, and a cart is one query.
- **Alternatives:** A fixed number of virtual customers who wait for each answer. When Atlas gets
  slow, they send less, which hides the problem. Running this in CI: its computers are too different
  from each other. Keeping the exact number of products: nobody needs to know that there are 27,143 shirts.
- **Consequences:** Clients cannot show the exact number of a large result. Everything runs on one
  computer, so the numbers only compare versions. We tried a larger connection pool, and dropped it.

## ADR-058: One broken part must not make the others slow

- **Status:** Accepted. ADR-059 changed the circuit breaker
- **Context:** A part that is frozen is worse than one that has stopped. Every request waits for it until
  the timeout, and soon all threads wait, also those that customers need for something else.
- **Decision:** Every call to another service, the payment provider or Redis has a timeout, a circuit
  breaker and a bulkhead. After 5 failures in 10 calls, we do not call the system for 10 seconds. At
  most 40 requests of a service can wait for one system, and 100 in the gateway. We repeat a call once
  if the connection fails, but never after a timeout. A query may take 9 seconds.
- **Alternatives:** Resilience4j annotations on each method. They are easy to forget and invisible in
  tests; ours is part of every HTTP client. More retries: they give a slow system even more work, and
  the jobs already repeat what matters. A service mesh, which would need Kubernetes.
- **Consequences:** After an outage, it takes up to 10 seconds longer until requests work again. Each copy
  of a service learns about an outage by itself. The breaker knows only the system, not the request: if
  one slow kind of request fails often enough, the others to the same system stop too. Rebuilding a
  read model fails if a single one of its queries takes longer than 9 seconds.

## ADR-059: Callers share their calls among the copies of a service

- **Status:** Accepted. Changes the circuit breaker of ADR-058
- **Context:** With one copy of each service, every restart is an outage. With several, somebody must
  decide which copy gets a call. The HTTP client of Java always uses the first address.
- **Decision:** The caller looks up all addresses of a service and takes the copy for which the fewest of
  its calls are waiting. Each copy has its own circuit breaker and bulkhead. If a copy cannot be reached,
  the call goes to another one, once. A breaker now opens if half of the calls in 10 seconds fail, and
  at least 5, for 5 seconds. Before, it looked at the last 10 calls, and a hiccup of a moment was enough.
  Jobs that must not run twice at once use a lease or lock their row.
- **Alternatives:** A load balancer in front of each service: one more part to run, and it does not know
  which copy is slow for us. Taking turns: a frozen copy then still gets half of the calls until its
  breaker opens. Spring Cloud LoadBalancer: it needs a registry or a fixed list of addresses.
- **Consequences:** Each caller knows only its own calls. The first calls to a frozen copy still wait for
  the timeout. In Kubernetes, the services must be headless. A call over HTTPS always uses the name, so
  something else must share it. The gateway itself still has one copy.

## ADR-060: Coverage finds forgotten code, but is not a goal

- **Status:** Accepted
- **Context:** After 13 phases, nobody could say which code no test runs. A measurement showed that 96% of
  the lines run. Among the others was SQL that had never run anywhere, such as the hourly cleanup of
  login attempts, and the email about a rejected order.
- **Decision:** `scripts/coverage.py` measures all services when somebody wants to know. We read the list
  of lines, and write a test where a mistake would hurt. We check new tests by breaking the code.
- **Alternatives:** A minimum in CI: it is easy to reach with tests that check nothing, and it blocks good
  changes. Mutation testing in CI, which breaks the code automatically: with real databases, it
  would take hours.
- **Consequences:** Coverage can go down without anybody noticing. Then the next look at the list finds it.

## ADR-061: A few tests run all services together

- **Status:** Accepted. ADR-066 changed when CI runs them
- **Context:** Every service is tested well, but alone. Nothing proved that they fit together, for example that
  one listens to the topic to which another one sends. The tests of outages needed somebody to read
  their results.
- **Decision:** Eight tests start all services, and use Atlas like people do. They cover the way of an order,
  a rush for the last items, repeated clicks, a crash of each service with a part in orders, an outage of
  Kafka and of the payment provider, and the speed. After each one, the books must balance. They are
  written in Python, because they share the private copy of Atlas with the load test.
- **Alternatives:** JUnit with Testcontainers: the code that starts and configures Atlas would exist twice. A
  shared test environment: tests disturb each other, and nobody can crash a service there. Many such
  tests: each takes seconds to minutes, and a failure can have many causes.
- **Consequences:** CI takes several minutes longer after a change of code. The limits for the speed are
  generous, so they find only big mistakes.

## ADR-062: CI publishes only what passed every test

- **Status:** Accepted. ADR-066 changed when CI publishes. Replaces a part of ADR-043: a service that failed is now tested again with the next change.
- **Context:** CI built images and threw them away. To deploy, somebody had to build them again, and could not
  know whether those files had passed the tests.
- **Decision:** After all tests, CI publishes images to the registry of GitHub. Each commit has a full set, with
  its ID as the tag, so one name describes the whole of Atlas. Services that did not change keep their
  image. CI compares with the last commit that passed, and not with the one before.
- **Alternatives:** Version numbers for each service: somebody must write down which versions fit together. Always
  building everything: unchanged services would restart with every update. Only the tag `latest`: nobody
  knows what runs, and there is no way back.
- **Consequences:** The system tests start the programs directly, and not in these images. A security problem
  in Java or Linux can stop an update until there is a new base image.

## ADR-063: In production, a missing setting stops the service

- **Status:** Accepted
- **Context:** Our settings have defaults, so that developers can start without any work. In production, a
  forgotten address would mean "this computer", and customers would find out.
- **Decision:** With the profile `prod`, a service first looks at all of its settings. It stops if a value means
  this computer, or if a secret is empty, and lists all missing names at once. Monitoring is not checked.
- **Alternatives:** A second file without defaults: it must be kept the same as the first one, and Spring Boot
  uses "${DB_URL}" as the address if the variable is missing. Checks in the deployment: everybody who
  deploys needs them again.
- **Consequences:** Somebody who really wants a service next to its database on one computer must write
  `127.0.0.1` instead of `localhost`. Our load test does this.

## ADR-064: Kubernetes replaces one service after the other

- **Status:** Accepted. ADR-066 changed when CI tries updates
- **Context:** With Docker Compose, customers get errors for some seconds during every update, and a mistake in a
  new version stays until somebody notices it.
- **Decision:** Atlas runs in Kubernetes. A small program replaces the services one by one, waits until each is
  ready, and takes everything back if one is not. Images are named by their content, so unchanged services do not
  restart. Settings belong to a version like the program does. CI tries every update in a real cluster
  while customers order, before a version becomes `main`.
- **Alternatives:** Helm: a language of templates, for files that are almost the same everywhere. Argo CD, which
  installs what is in Git by itself: better with many teams, but one more system to run. Two complete copies of
  Atlas (blue and green): simple to switch, but needs twice the computers, and both share the databases anyway.
- **Consequences:** An update of all services takes a few minutes. Every change of a database must also work with
  the version before. We have no permanent cluster, because it costs money, so a person starts the last step.

## ADR-065: All databases go back to the same moment

- **Status:** Accepted
- **Context:** Each service has its own database, but an order needs several of them. If one went back alone, a
  parcel could exist without an order. Kafka and the payment provider cannot go back at all, so they know more
  than we do after a restore.
- **Decision:** One backup contains all databases, and every change after it, so they go back to the same
  moment. We use only what PostgreSQL brings along. Each backup is restored once to test it. After a restore,
  services skip all events in Kafka, and get those of the last day again from the databases. The keys for
  holding, taking and releasing money follow from the order and are no longer random. So we ask the provider with
  the same key as before, and it does nothing twice.
- **Alternatives:** One `pg_dump` for each database every night: simple, but a day of orders would be lost, and the
  databases would not fit together. Tools such as WAL-G: they can store backups in a cloud, which we do not
  need here, but are one more thing to learn. Going back in Kafka as well: it cannot delete only its newest events.
- **Consequences:** The databases must stay on one server, or must go back to the same time together. A
  provider remembers keys only for a while, often a day. After that, the daily comparison with the
  provider finds what was done twice. A second attempt to take money after a refusal, and refunds, still
  have random keys. There, the provider refuses to return more than it took.

## ADR-066: Quick tests for every push, all tests every week

- **Status:** Accepted
- **Context:** With all tests, images and an update in a cluster, CI took up to 29 minutes for a push. Nobody waits that
  long, so a failure is noticed late anyway.
- **Decision:** A push or pull request runs only the tests of the services that changed, and checks contracts and
  alerts. That takes about 4 minutes. Everything else is a full run: every Monday, and by hand before a release.
- **Alternatives:** Everything for every push, as before; a second workflow, which would repeat the same steps; running the
  slow tests in parallel, which still takes as long as the slowest one.
- **Consequences:** A problem between services can stay unnoticed for days. Contracts and the crash tests of each
  service still find many of them at once. Published images are as old as the last full run. GitHub turns off the Monday run
  if nothing happens in the repository for 60 days.
