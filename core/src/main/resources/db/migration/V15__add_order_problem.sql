-- Why the last attempt to finish an order failed. Empty while everything goes well.
ALTER TABLE orders.customer_order ADD COLUMN last_problem VARCHAR(200);

CREATE INDEX ix_order_stuck ON orders.customer_order (id) WHERE last_problem IS NOT NULL;