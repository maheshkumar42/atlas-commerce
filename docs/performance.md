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

## Known limits

- **Total counts:** counting the matches for a common word (27,000 products)
  takes about 58 ms in the database.
- **Deep pages:** skipped products must still be read, so pages stop at 500.
- **Redis outage:** each product read takes about 0.5 seconds because it waits
  for two Redis timeouts. A circuit breaker will fix this in Phase 13.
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