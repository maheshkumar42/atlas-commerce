# Changelog

The story of Atlas in five versions. [Decisions](docs/decisions.md) explains why it went this way.

## 1.0.0: ready to run

- Everything in Kubernetes, and updates while customers order
- Tested images for every release, and checked production settings
- Backups of all databases, and a way back to any moment of the last week
- Tests with all services together, during crashes, outages and a restore
- A demonstration, and a start with two commands

## 0.4.0: fast, and hard to break

- Eight programs instead of one: gateway, core, identity, catalog, inventory, payment, fulfillment, notification
- Traces, metrics, and alerts with runbooks
- Load tests, circuit breakers, and several copies of a service

## 0.3.0: events

- Kafka with a transactional outbox, and consumers that ignore repeated events
- Shipping, emails and sales reports

## 0.2.0: orders and money

- Accounts, roles and an audit log
- Cart, promotions and orders
- Payments and refunds that survive lost answers, and a daily comparison with the provider

## 0.1.0: products and stock

- Catalog with search
- Warehouses, a history of every stock change, and reservations that never oversell
