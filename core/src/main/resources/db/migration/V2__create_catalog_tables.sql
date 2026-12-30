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
                                 price_currency VARCHAR(3)     NOT NULL CONSTRAINT ck_product_currency CHECK (price_currency = 'USD'),
                                 category_id    UUID           NOT NULL CONSTRAINT fk_product_category REFERENCES catalog.category (id),
                                 active         BOOLEAN        NOT NULL,
                                 version        BIGINT         NOT NULL,
                                 created_at     TIMESTAMPTZ    NOT NULL,
                                 updated_at     TIMESTAMPTZ    NOT NULL
);

-- PostgreSQL does not index foreign keys automatically.
CREATE INDEX ix_product_category ON catalog.product (category_id);