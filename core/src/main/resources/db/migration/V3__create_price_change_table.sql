-- Append-only history: rows are added, never updated or deleted.
CREATE TABLE catalog.price_change (
                                      id         UUID           PRIMARY KEY,
                                      product_id UUID           NOT NULL CONSTRAINT fk_price_change_product REFERENCES catalog.product (id),
                                      old_amount NUMERIC(12, 2) NOT NULL,
                                      new_amount NUMERIC(12, 2) NOT NULL,
                                      currency   VARCHAR(3)     NOT NULL,
                                      changed_at TIMESTAMPTZ    NOT NULL
);

CREATE INDEX ix_price_change_product ON catalog.price_change (product_id, changed_at DESC);