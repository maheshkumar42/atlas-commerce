-- Splits text into three-letter pieces, so LIKE '%text%' can use an index.
CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE INDEX ix_product_name_search ON catalog.product USING gin (lower(name) gin_trgm_ops);
CREATE INDEX ix_product_sku_search ON catalog.product USING gin (lower(sku) gin_trgm_ops);

-- Customers only see active products, so these indexes leave out the rest.
CREATE INDEX ix_product_newest ON catalog.product (created_at, id) WHERE active;
CREATE INDEX ix_product_name ON catalog.product (name, id) WHERE active;
CREATE INDEX ix_product_price ON catalog.product (price_amount, id) WHERE active;
CREATE INDEX ix_product_category_price ON catalog.product (category_id, price_amount, id) WHERE active;