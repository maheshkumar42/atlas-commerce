# Performance

## Product search, December 2026

**Setup:** PostgreSQL 18 in Docker on a development Mac, with the 200,000
products from `scripts/sample-products.sql`, which belongs into the database `catalog`. Times come from
`EXPLAIN ANALYZE` with the data already in memory. They compare designs and do
not predict production speed.

| Query | Before | After | Reason |
|---|---|---|---|
| Specific text search | 45 ms | 1.6 ms | Trigram indexes on name and SKU |
| Newest products | 24 ms | 0.03 ms | Partial index on creation time |
| Highest price first | 23 ms | 0.12 ms | Partial index on price |
| One category by price | 4 ms | 0.13 ms | Partial index on category and price |
| Count active products | 15 ms | 10 ms | Reads the index instead of the table |
| Skip 180,000 products | 198 ms | 39 ms | Index order, no sorting on disk |

Before the change, a text search read the whole table using three database
processes. Under load, that would limit how many customers can search at once.

## Full application

100 requests, one at a time, to the application container:

| Request | Median | p95 |
|---|---|---|
| One product, cached | 3 ms | 4 ms |
| Specific text search | 15 ms | 17 ms |
| Newest products | 18 ms | 21 ms |
| Search for a common word | 26 ms | 28 ms |
| Deepest allowed page | 29 ms | 34 ms |

## The cart, before and after the catalog became a service

December 2026, a cart with 9 products, 100 requests at a time, all containers on one Mac. The core
now asks another service for the prices.

| Request | Before | After |
|---|---|---|
| Cart with products | 7 ms | 14 ms |
| Empty cart, which needs no prices | 6 ms | 6 ms |

Just after a start, both are several times slower, until Java has compiled the code.

## The whole of Atlas under load, December 2026

`load-test/run.py` starts its own copy of Atlas with 200,000 products and 400 customers. Then it sends
more and more customers with k6. For each order, there are 4 looks at a cart and 20 looks at products.
Atlas keeps up if fewer than 1% of the requests fail, and 95% are faster than a limit for each kind
of request, for example 1.5 seconds for an order.

```bash
./mvnw package -DskipTests && load-test/run.py
```

**Setup:** a Mac with an M1 processor and 16 GB of memory, on which the services, the databases, k6
and the usual programs of a developer all run. So these numbers compare versions, and say little about
a real server. We ran both versions in turns.

| Middle value at 10 orders per second | Before, two runs | After, two runs |
|---|---|---|
| Search | 133 and 189 ms | 44 and 131 ms |
| Look at the cart | 294 and 225 ms | 16 and 58 ms |
| Change the cart | 472 and 542 ms | 67 and 204 ms |
| Place an order | 2,414 and 2,286 ms | 628 and 1,200 ms |
| Atlas keeps up | never | in one of the two |

In two more runs, the old version was too slow with only 5 orders per second. That also happened to the
new version twice, though by less: 95% of the orders took up to 1.5 and 1.9 seconds.

What we found, and what we did:

1. **Search counted every match.** Each page of products needed a second query, which counted up to
   190,000 products. Now it stops at 1,000. With 10 customers at a time, PostgreSQL answers 23 times
   more of these queries (measured with a limit of 10,000).
2. **PostgreSQL chose the wrong index for rare words.** It expected 1,940 products for "kettle 77", but
   there are 150. With better statistics, the query takes 0.7 instead of 70 ms.
3. **Reading a cart needed 7 trips to the database,** 3 of them only to change the isolation level.
   Now it is one query. Every order reads the cart too.
4. **More database connections did not help.** Up to 128 requests waited for the 10 connections of the
   core, so we tried 20. The results were not reliably better, and at 20 orders per second the requests
   waited in the catalog instead. We kept 10.

At 20 orders per second, all versions are too slow. PostgreSQL then uses 2 processors, and the services
wait for it.

**Not explained:** in some runs, 1 to 4 of about 2,000 requests got no answer within 25 seconds, in both
versions. It did not happen in the runs in which we recorded every request.

## When a part does not answer, December 2026

`load-test/outages.py` freezes one part after the other for about 20 seconds. Here are the middle values
before and after we added circuit breakers, bulkheads and time limits:

| Frozen | Request | Before | After |
|---|---|---|---|
| Redis | One product | 0.77 s | 0.01 s |
| Redis | The list of orders | 0.27 s | 0.01 s |
| Catalog service | The cart, which fails without it | 2.01 s | 0.01 s |
| Core | One product, which does not need the core | 9.33 s | 0.01 s |
| Payment provider | Place an order, which then waits for its payment | 3.08 s | 0.07 s |
| Database | The cart, which fails without it | 3.02 s | 3.02 s |

- **Why the core made products slow:** 100 requests per second for carts occupied all 200 threads of the
  gateway. Now at most 100 can wait for one service.
- **The first requests still wait.** A circuit breaker needs 10 answers or timeouts to notice a problem.
  When the core froze, about 100 requests waited 20 seconds.
- **Database:** most requests wait 3 seconds for a connection. New is that a running query ends after
  10 seconds. Before, the longest request took 20 seconds, until the gateway gave up.
- **After the repair,** all requests worked again within 10 seconds.

## Known limits

- **Number of products found:** `totalItems` stops at 1,000, which means "1,000 or more".
- **Deep pages:** skipped products must still be read, so pages stop at 500.
- **Write cost:** every index makes product changes slightly slower. This suits
  a catalog, which is read far more often than it is changed.



## Selling one popular item, December 2026

**Setup:** 4,000 units, 5,000 requests and 10 buyers at a time, against
PostgreSQL 18 in Docker. Repeat it with
`./mvnw -pl inventory-service -am test -Dtest=StockLockingBenchmark -Dsurefire.failIfNoSpecifiedTests=false`.

| Method | Units sold | Requests per second | Retries |
|---|---|---|---|
| No protection | 5,000 (oversold) | 8,264 | 0 |
| Optimistic locking | 4,000 | 2,318 | 19,910 |
| Pessimistic locking | 4,000 | 2,328 | 0 |
| Atomic update | 4,000 | 17,361 | 0 |

This measures only the stock update. A full reservation also saves the
reservation and its ledger entries, so it is slower.

## Placing an order, before and after the inventory became a service

One customer, everything in Docker on one computer, middle value of 15 orders: 330 ms before and
331 ms after. Most of the time goes to the simulated payment provider. The three requests to the
inventory service are too fast to notice.