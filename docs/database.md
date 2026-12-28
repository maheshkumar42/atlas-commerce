# Database

Each module owns one schema. Foreign keys never cross schemas.

## catalog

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
```

Both tables also have `created_at` and `updated_at`. Products are deactivated,
never deleted, because orders refer to them.