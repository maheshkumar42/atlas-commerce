# Testing

`./mvnw verify` runs all tests. They need Docker, but no running Atlas.

## Which test for what

| Kind | Use it for | Example |
|---|---|---|
| Plain Java | Rules without a database or network | `OrderTests`, `PricingTests` |
| With Mockito | What a class does when something behind it fails | `OrderJobsTests` |
| Spring with real PostgreSQL, Kafka or Redis | SQL, transactions, permissions and the API | `OrderApiTests` |
| Contract | What services send each other, see [contracts](../contracts/README.md) | `PaymentContractTests` |
| Crash | A service stops between any two steps | `OrderCrashTests` |
| Several threads | Two people or servers do the same at the same moment | `StockApiTests` |
| Load and outages | Speed, and what customers notice, see [performance](performance.md) | `load-test/run.py` |

Take the first kind in the list that can find the mistake. We use Mockito only when the real thing is
hard to break, because a mock always does what its author expects.

No automated test runs all services together yet.

## Rules

- **A test must be able to fail.** Break the code on purpose, and see whether the test notices.
- **Tests share one database**, so each one creates its own data with new IDs, and never counts all rows.
- **Never wait for a fixed time.** Wait until something happens, with a time limit.
- **Scheduled jobs are off in tests.** A test calls the job itself.
- **Go through a list instead of naming one case** if the list can grow. For example, the readers of
  events try every file in `contracts/events`, so nobody can forget a new event.

## Coverage

`scripts/coverage.py` shows which lines no test runs. We use it to find forgotten code, and not as a
goal: a line that runs is not a line that is checked. So CI does not require a number.

What is left are mostly guards against bugs, such as an order without lines, and the `main` methods.
