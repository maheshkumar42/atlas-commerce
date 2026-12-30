CREATE TABLE fulfillment.shipment (
                                      id              UUID         PRIMARY KEY,
                                      order_id        UUID         NOT NULL CONSTRAINT uk_shipment_order UNIQUE,
                                      state           VARCHAR(20)  NOT NULL
                                          CONSTRAINT ck_shipment_state CHECK (state IN (
                                                                                        'REQUESTED', 'PICKING', 'PACKED', 'READY_TO_SHIP', 'SHIPPED', 'DELIVERED',
                                                                                        'DELIVERY_FAILED', 'CANCELLED')),
                                      warehouse_id    UUID,
                                      recipient       VARCHAR(100),
                                      line1           VARCHAR(200),
                                      line2           VARCHAR(200),
                                      city            VARCHAR(100),
                                      region          VARCHAR(100),
                                      postal_code     VARCHAR(20),
                                      country         VARCHAR(2),
                                      picker_id       UUID,
                                      carrier         VARCHAR(50),
                                      tracking_number VARCHAR(40),
                                      version         BIGINT       NOT NULL,
                                      created_at      TIMESTAMPTZ  NOT NULL,
                                      updated_at      TIMESTAMPTZ  NOT NULL,
    -- An order can be cancelled before its shipment was requested. Then only the ID is known.
                                      CONSTRAINT ck_shipment_address CHECK (
                                          state = 'CANCELLED'
                                              OR num_nulls(warehouse_id, recipient, line1, city, postal_code, country) = 0),
                                      CONSTRAINT ck_shipment_tracking CHECK (
                                          num_nonnulls(carrier, tracking_number)
                                              = CASE WHEN state IN ('SHIPPED', 'DELIVERED', 'DELIVERY_FAILED') THEN 2 ELSE 0 END)
);

CREATE INDEX ix_shipment_state ON fulfillment.shipment (state, id);

CREATE TABLE fulfillment.shipment_item (
                                           shipment_id UUID         NOT NULL CONSTRAINT fk_shipment_item_shipment REFERENCES fulfillment.shipment (id),
                                           position    INTEGER      NOT NULL,
                                           sku         VARCHAR(40)  NOT NULL,
                                           name        VARCHAR(200) NOT NULL,
                                           quantity    INTEGER      NOT NULL CONSTRAINT ck_shipment_item_quantity CHECK (quantity > 0),
                                           PRIMARY KEY (shipment_id, position)
);

CREATE TABLE fulfillment.shipment_update (
                                             shipment_id UUID         NOT NULL CONSTRAINT fk_shipment_update_shipment REFERENCES fulfillment.shipment (id),
                                             position    INTEGER      NOT NULL,
                                             state       VARCHAR(20)  NOT NULL,
                                             note        VARCHAR(200),
                                             happened_at TIMESTAMPTZ  NOT NULL,
                                             PRIMARY KEY (shipment_id, position)
);

-- Identifies one attempt to take the money. Empty before the first one, and after a refusal.
ALTER TABLE orders.customer_order ADD COLUMN capture_attempt UUID;

-- From now on, empty means that no job has to continue the order.
ALTER TABLE orders.customer_order ALTER COLUMN next_attempt_at DROP NOT NULL;

-- A job requests the shipment of every order that was already confirmed.
UPDATE orders.customer_order SET next_attempt_at = CASE WHEN state = 'CONFIRMED' THEN now() END
WHERE state NOT IN ('CREATED', 'INVENTORY_RESERVED', 'PAYMENT_AUTHORIZED', 'CANCELLING');

DROP INDEX orders.ix_order_unfinished;
CREATE INDEX ix_order_unfinished ON orders.customer_order (next_attempt_at)
    WHERE next_attempt_at IS NOT NULL;