-- Changes with every change of the cart, so an order knows exactly which cart it came from.
ALTER TABLE cart.cart ADD COLUMN revision UUID NOT NULL DEFAULT gen_random_uuid();

CREATE TABLE orders.customer_order (
                                       id              UUID          PRIMARY KEY,
                                       customer_id     UUID          NOT NULL,
                                       idempotency_key UUID          NOT NULL,
                                       cart_revision   UUID          NOT NULL,
                                       state           VARCHAR(20)   NOT NULL
                                           CONSTRAINT ck_order_state CHECK (state IN (
                                                                                      'CREATED', 'INVENTORY_RESERVED', 'PAYMENT_AUTHORIZED', 'CONFIRMED', 'FULFILLMENT_PENDING',
                                                                                      'READY_TO_SHIP', 'SHIPPED', 'DELIVERED', 'DELIVERY_FAILED', 'CANCELLING', 'CANCELLED',
                                                                                      'REJECTED')),
                                       subtotal        NUMERIC(19,2) NOT NULL,
                                       discount        NUMERIC(19,2) NOT NULL,
                                       tax             NUMERIC(19,2) NOT NULL,
                                       shipping        NUMERIC(19,2) NOT NULL,
                                       total           NUMERIC(19,2) NOT NULL,
                                       promotion_code  VARCHAR(30),
                                       recipient       VARCHAR(100)  NOT NULL,
                                       line1           VARCHAR(200)  NOT NULL,
                                       line2           VARCHAR(200),
                                       city            VARCHAR(100)  NOT NULL,
                                       region          VARCHAR(100),
                                       postal_code     VARCHAR(20)   NOT NULL,
                                       country         VARCHAR(2)    NOT NULL,
                                       reservation_id  UUID,
                                       reserved_until  TIMESTAMPTZ,
                                       version         BIGINT        NOT NULL,
                                       created_at      TIMESTAMPTZ   NOT NULL,
                                       updated_at      TIMESTAMPTZ   NOT NULL,
                                       CONSTRAINT uk_order_idempotency_key UNIQUE (customer_id, idempotency_key),
                                       CONSTRAINT ck_order_total CHECK (total >= 0 AND total = subtotal - discount + tax + shipping)
);

-- Two browser tabs cannot order the same cart. After a rejection, the customer may try again.
CREATE UNIQUE INDEX uk_order_cart ON orders.customer_order (cart_revision)
    WHERE state NOT IN ('REJECTED', 'CANCELLED');

CREATE INDEX ix_order_customer ON orders.customer_order (customer_id, id DESC);
CREATE INDEX ix_order_state ON orders.customer_order (state, id DESC);

-- Finds unfinished orders without reading finished ones.
CREATE INDEX ix_order_unfinished ON orders.customer_order (updated_at)
    WHERE state IN ('CREATED', 'INVENTORY_RESERVED', 'CANCELLING');

CREATE TABLE orders.order_line (
                                   order_id   UUID          NOT NULL CONSTRAINT fk_order_line_order REFERENCES orders.customer_order (id),
                                   position   INTEGER       NOT NULL,
                                   sku        VARCHAR(40)   NOT NULL,
                                   name       VARCHAR(200)  NOT NULL,
                                   unit_price NUMERIC(12,2) NOT NULL,
                                   quantity   INTEGER       NOT NULL CONSTRAINT ck_order_line_quantity CHECK (quantity > 0),
                                   PRIMARY KEY (order_id, position),
                                   CONSTRAINT uk_order_line_sku UNIQUE (order_id, sku)
);

CREATE TABLE orders.order_state_change (
                                           order_id   UUID         NOT NULL CONSTRAINT fk_order_state_change_order REFERENCES orders.customer_order (id),
                                           position   INTEGER      NOT NULL,
                                           state      VARCHAR(20)  NOT NULL,
                                           reason     VARCHAR(200),
                                           changed_at TIMESTAMPTZ  NOT NULL,
                                           PRIMARY KEY (order_id, position)
);