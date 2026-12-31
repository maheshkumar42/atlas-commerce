-- Splits text into three-letter pieces, so LIKE '%text%' can use an index.
CREATE EXTENSION IF NOT EXISTS pg_trgm SCHEMA public;

CREATE SCHEMA catalog;

CREATE TABLE catalog.category (
    id         UUID         PRIMARY KEY,
    name       VARCHAR(100) NOT NULL,
    version    BIGINT       NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL,
    updated_at TIMESTAMPTZ  NOT NULL
);

-- "Books" and "books" are the same category.
CREATE UNIQUE INDEX uk_category_name ON catalog.category (lower(name));

CREATE TABLE catalog.product (
    id             UUID           PRIMARY KEY,
    sku            VARCHAR(40)    NOT NULL CONSTRAINT uk_product_sku UNIQUE,
    name           VARCHAR(200)   NOT NULL,
    description    VARCHAR(5000)  NOT NULL,
    price_amount   NUMERIC(12, 2) NOT NULL CONSTRAINT ck_product_price CHECK (price_amount > 0),
    price_currency VARCHAR(3)     NOT NULL
        CONSTRAINT ck_product_currency CHECK (price_currency = 'USD'),
    category_id    UUID           NOT NULL
        CONSTRAINT fk_product_category REFERENCES catalog.category (id),
    active         BOOLEAN        NOT NULL,
    version        BIGINT         NOT NULL,
    created_at     TIMESTAMPTZ    NOT NULL,
    updated_at     TIMESTAMPTZ    NOT NULL
);

-- PostgreSQL does not index foreign keys automatically.
CREATE INDEX ix_product_category ON catalog.product (category_id);

CREATE INDEX ix_product_name_search
    ON catalog.product USING gin (lower(name) public.gin_trgm_ops);
CREATE INDEX ix_product_sku_search
    ON catalog.product USING gin (lower(sku) public.gin_trgm_ops);

-- Customers only see active products, so these indexes leave out the rest.
CREATE INDEX ix_product_newest ON catalog.product (created_at, id) WHERE active;
CREATE INDEX ix_product_name ON catalog.product (name, id) WHERE active;
CREATE INDEX ix_product_price ON catalog.product (price_amount, id) WHERE active;
CREATE INDEX ix_product_category_price
    ON catalog.product (category_id, price_amount, id) WHERE active;

-- Append-only history: rows are added, never updated or deleted.
CREATE TABLE catalog.price_change (
    id         UUID           PRIMARY KEY,
    product_id UUID           NOT NULL
        CONSTRAINT fk_price_change_product REFERENCES catalog.product (id),
    old_amount NUMERIC(12, 2) NOT NULL,
    new_amount NUMERIC(12, 2) NOT NULL,
    currency   VARCHAR(3)     NOT NULL,
    changed_at TIMESTAMPTZ    NOT NULL
);

CREATE INDEX ix_price_change_product ON catalog.price_change (product_id, changed_at DESC);
