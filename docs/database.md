# Database

Each module owns one schema. Foreign keys never cross schemas.

## catalog

These tables are in their own database, `catalog`. Only the catalog service can read it. It also
has its own `platform` tables. If you upgraded from an older version, the schema `catalog_moved` in
the database of the core is the old copy. Nothing uses it.

```mermaid
erDiagram
    CATEGORY ||--o{ PRODUCT : contains
    CATEGORY {
        uuid id PK
        varchar name UK "case-insensitive"
        bigint version
    }
    PRODUCT {
        uuid id PK
        varchar sku UK
        varchar name
        varchar description
        numeric price_amount "greater than 0"
        varchar price_currency "USD"
        uuid category_id FK
        boolean active
        bigint version
    }
    PRODUCT ||--o{ PRICE_CHANGE : has
    PRICE_CHANGE {
        uuid id PK
        uuid product_id FK
        numeric old_amount
        numeric new_amount
        varchar currency
        timestamptz changed_at
    }
```

Both tables also have `created_at` and `updated_at`. Products are deactivated,
never deleted, because orders refer to them.


## inventory

These tables are in their own database, `inventory`. Only the inventory service can read it. It also
has its own `platform` tables. If you upgraded from an older version, the schema `inventory_moved`
in the database of the core is the old copy. Nothing uses it.

```mermaid
erDiagram
    WAREHOUSE ||--o{ STOCK_ITEM : holds
    STOCK_ITEM ||--o{ STOCK_MOVEMENT : "is explained by"
    WAREHOUSE {
        uuid id PK
        varchar code UK
        varchar name
        boolean active
        bigint version
    }
    STOCK_ITEM {
        varchar sku PK
        uuid warehouse_id PK
        bigint on_hand "never below reserved"
        bigint reserved "never below 0"
    }
    STOCK_MOVEMENT {
        bigint id PK
        uuid operation_id UK "prevents duplicates"
        varchar sku FK
        uuid warehouse_id FK
        varchar type
        bigint on_hand_change
        bigint reserved_change
        bigint on_hand_after
        bigint reserved_after
        varchar reason
        timestamptz created_at
    }
```

`stock_movement` is append-only: a trigger rejects updates and deletes. The SKU
is not a foreign key to the catalog, because modules do not share tables.



```mermaid
erDiagram
    WAREHOUSE ||--o{ RESERVATION : holds
    RESERVATION ||--|{ RESERVATION_ITEM : contains
    RESERVATION ||--o{ STOCK_MOVEMENT : causes
    RESERVATION {
        uuid id PK
        uuid order_id "one current reservation per order"
        uuid warehouse_id FK
        varchar state
        timestamptz expires_at
        bigint version
    }
    RESERVATION_ITEM {
        uuid reservation_id PK
        varchar sku PK
        integer quantity "greater than 0"
    }
```

Every ledger entry has either an `operation_id` (a manual change) or a
`reservation_id`, never both.

## identity

These tables are in their own database, `identity`. Only the identity service can read it. It also
has its own `platform` tables. If you upgraded from an older version, the schema `identity_moved` in
the database of the core is the old copy. Nothing uses it, but it contains password hashes, so
delete it soon, as described in [services](services.md).

```mermaid
erDiagram
    USER_ACCOUNT ||--|{ USER_ROLE : has
    USER_ACCOUNT ||--o{ LOGIN_SESSION : "is signed in with"
    USER_ACCOUNT ||--o| PASSWORD_RESET : requests
    USER_ACCOUNT {
        uuid id PK
        varchar email UK "lowercase"
        varchar password_hash
        boolean active
        bigint version
    }
    USER_ROLE {
        uuid user_id PK
        varchar role PK
    }
    LOGIN_SESSION {
        uuid id PK
        uuid user_id FK
        bytea token_hash
        timestamptz expires_at
    }
    PASSWORD_RESET {
        uuid user_id PK
        bytea token_hash
        timestamptz created_at
        timestamptz expires_at
    }
    LOGIN_ATTEMPT {
        bytea email_hash PK
        integer attempts
        timestamptz started_at
    }
```

`login_attempt` is not linked to an account, because it also counts emails that
have none.

## platform

`audit_entry` records who did what. Like the stock ledger, it is append-only.

`outbox_event` keeps events until Kafka has them, and a week longer. Its `trace_parent` connects an
event with the request that caused it. `job_lease` says
which server may do a job, and until when.

`processed_event` remembers which events each consumer has handled. `dead_letter` keeps
the events that a consumer could not handle.

## reporting

```mermaid
erDiagram
    SALE ||--o{ SALE_LINE : contains
    SALE {
        uuid order_id PK
        timestamptz placed_at "empty until the event arrives"
        varchar state
        numeric total
        numeric captured
        numeric refunded
        timestamptz confirmed_at
        timestamptz shipped_at
        timestamptz delivered_at
        timestamptz delivery_failed_at
    }
    SALE_LINE {
        uuid order_id PK
        integer position PK
        varchar sku
        varchar name
        integer quantity
        numeric unit_price
    }
    PAYMENT_DAY {
        date day PK
        bigint authorized
        bigint declined
        bigint capture_refused
    }
    STOCK {
        varchar sku PK
        uuid warehouse_id PK "belongs to inventory"
        varchar warehouse_code
        varchar warehouse_name
        bigint on_hand
        bigint reserved
    }
```

Only events change these tables, so they can be deleted and built again. `STOCK` is
different: a job copies it from `inventory`.

## cart

```mermaid
erDiagram
    CART ||--o{ CART_ITEM : contains
    PROMOTION |o--o{ CART : "is used in"
    CART {
        uuid customer_id PK
        uuid promotion_id FK
        uuid revision "new after every change"
        timestamptz updated_at "empty after 30 days"
    }
    CART_ITEM {
        uuid customer_id PK
        varchar sku PK
        integer quantity "1 to 99"
    }
    PROMOTION {
        uuid id PK
        varchar code UK
        varchar type "PERCENT or AMOUNT"
        numeric value
        numeric minimum_subtotal
        timestamptz starts_at
        timestamptz ends_at
        boolean active
        bigint version
    }
```

## orders

```mermaid
erDiagram
    CUSTOMER_ORDER ||--|{ ORDER_LINE : contains
    CUSTOMER_ORDER ||--|{ ORDER_STATE_CHANGE : "went through"
    CUSTOMER_ORDER {
        uuid id PK
        uuid customer_id
        uuid idempotency_key "unique per customer"
        uuid cart_revision "unique for open orders"
        varchar state
        numeric total "with subtotal, discount, tax and shipping"
        varchar recipient "with the rest of the address"
        uuid reservation_id "belongs to inventory"
        timestamptz reserved_until
        varchar payment_token "deleted after the payment"
        timestamptz next_attempt_at "when a job continues it, or empty"
        varchar last_problem "why it could not continue"
        uuid capture_attempt "empty after a refusal"
        bigint version
    }
    ORDER_LINE {
        uuid order_id PK
        integer position PK
        varchar sku
        varchar name
        numeric unit_price
        integer quantity
    }
    ORDER_STATE_CHANGE {
        uuid order_id PK
        integer position PK
        varchar state
        varchar reason
        timestamptz changed_at
    }
```

An order copies the names, prices and address, so later changes elsewhere never
affect it.

## fulfillment

These tables are in their own database, `fulfillment`. Only the fulfillment service can read it,
because it has the addresses of customers. It also has its own `platform` tables. If you upgraded
from an older version, the schema `fulfillment_moved` in the database of the core is the old copy.
Nothing uses it.

```mermaid
erDiagram
    SHIPMENT ||--o{ SHIPMENT_ITEM : contains
    SHIPMENT ||--|{ SHIPMENT_UPDATE : "went through"
    SHIPMENT {
        uuid id PK
        uuid order_id UK "belongs to orders"
        varchar state
        uuid warehouse_id "belongs to inventory"
        varchar recipient "with the rest of the address"
        uuid picker_id "belongs to identity"
        varchar carrier
        varchar tracking_number
        bigint version
    }
    SHIPMENT_ITEM {
        uuid shipment_id PK
        integer position PK
        varchar sku
        varchar name
        integer quantity
    }
    SHIPMENT_UPDATE {
        uuid shipment_id PK
        integer position PK
        varchar state
        varchar note "shown to the customer"
        timestamptz happened_at
    }
```

The database rejects a parcel that left without a tracking number.

## notifications

These tables are in their own database, `notifications`. Only the notification service can read
it. It also has its own `platform` tables.

```mermaid
erDiagram
    NOTIFICATION {
        uuid id PK "the ID of the event"
        bigint position "the order of the emails"
        uuid order_id "belongs to orders"
        varchar type
        varchar detail "a reason or an amount"
        varchar state "PENDING, SENT or FAILED"
        integer attempts
        timestamptz pending_since
        timestamptz next_attempt_at "empty unless PENDING"
        varchar last_problem
        timestamptz sent_at
    }
    ORDER_CUSTOMER {
        uuid order_id PK
        uuid customer_id "belongs to identity"
    }
```

There is no email address here. We look it up when we send.

If you upgraded from an older version, the schema `notifications` in the database of the core is the old
copy. Nothing uses it, and `scripts/delete-old-copies.sh` deletes it.

## payments

These tables are in their own database, `payments`. Only the payment service can read it. It also
has its own `platform` tables. If you upgraded from an older version, the schema `payments_moved` in
the database of the core is the old copy. Nothing uses it.

```mermaid
erDiagram
    PAYMENT ||--o{ PAYMENT_OPERATION : "asked the provider to"
    PAYMENT ||--o{ REFUND : "returned by"
    RECONCILIATION ||--o{ DISCREPANCY : found
    PAYMENT {
        uuid id PK
        uuid order_id UK "belongs to orders"
        numeric amount
        varchar state
        varchar token "deleted after the authorization"
        varchar authorization_id UK "belongs to the provider"
        numeric refund_total "pending and succeeded refunds"
        bigint version
    }
    PAYMENT_OPERATION {
        uuid payment_id PK
        integer position PK
        uuid key UK "sent to the provider"
        varchar type "AUTHORIZE, CAPTURE or VOID"
        varchar result "PENDING while unknown"
        varchar detail
        timestamptz started_at
        timestamptz finished_at
    }
    REFUND {
        uuid id PK "also the key sent to the provider"
        uuid payment_id FK
        uuid idempotency_key "unique for each payment"
        numeric amount
        varchar reason
        varchar state
        varchar failure
        timestamptz next_attempt_at "when a job asks again"
        bigint version
    }
    RECONCILIATION {
        uuid id PK
        timestamptz period_start
        integer compared
        integer discrepancy_count
        bigint version
    }
    DISCREPANCY {
        uuid reconciliation_id PK
        integer position PK
        varchar type
        varchar order_id "as the provider sent it"
        varchar authorization_id
        varchar details
    }
```

The database rejects a `refund_total` above the amount.
A payment has at most one `PENDING` operation.
