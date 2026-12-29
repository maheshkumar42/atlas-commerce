CREATE TABLE inventory.reservation (
                                       id           UUID        PRIMARY KEY,
                                       order_id     UUID        NOT NULL,
                                       warehouse_id UUID        NOT NULL CONSTRAINT fk_reservation_warehouse REFERENCES inventory.warehouse (id),
                                       state        VARCHAR(20) NOT NULL
                                           CONSTRAINT ck_reservation_state CHECK (state IN ('ACTIVE', 'CONFIRMED', 'RELEASED', 'EXPIRED', 'CONSUMED')),
                                       expires_at   TIMESTAMPTZ NOT NULL,
                                       version      BIGINT      NOT NULL,
                                       created_at   TIMESTAMPTZ NOT NULL,
                                       updated_at   TIMESTAMPTZ NOT NULL
);

-- An order can try again after its reservation ended, but never holds two at once.
CREATE UNIQUE INDEX uk_reservation_order ON inventory.reservation (order_id)
    WHERE state IN ('ACTIVE', 'CONFIRMED', 'CONSUMED');

-- Finds overdue reservations without reading finished ones.
CREATE INDEX ix_reservation_expiry ON inventory.reservation (expires_at) WHERE state = 'ACTIVE';

CREATE TABLE inventory.reservation_item (
                                            reservation_id UUID        NOT NULL CONSTRAINT fk_reservation_item_reservation REFERENCES inventory.reservation (id),
                                            sku            VARCHAR(40) NOT NULL,
                                            quantity       INTEGER     NOT NULL CONSTRAINT ck_reservation_item_quantity CHECK (quantity > 0),
                                            PRIMARY KEY (reservation_id, sku)
);

-- A ledger entry now comes from either a manual operation or a reservation.
ALTER TABLE inventory.stock_movement ALTER COLUMN operation_id DROP NOT NULL;
ALTER TABLE inventory.stock_movement
    ADD COLUMN reservation_id UUID CONSTRAINT fk_stock_movement_reservation REFERENCES inventory.reservation (id),
    ADD CONSTRAINT ck_stock_movement_source CHECK (num_nonnulls(operation_id, reservation_id) = 1),
    -- The same reservation can never be released or shipped twice.
    ADD CONSTRAINT uk_stock_movement_reservation UNIQUE (reservation_id, sku, type);