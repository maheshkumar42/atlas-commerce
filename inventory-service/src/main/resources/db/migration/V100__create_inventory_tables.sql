CREATE SCHEMA inventory;

CREATE TABLE inventory.warehouse (
    id         UUID         PRIMARY KEY,
    code       VARCHAR(20)  NOT NULL CONSTRAINT uk_warehouse_code UNIQUE,
    name       VARCHAR(100) NOT NULL,
    active     BOOLEAN      NOT NULL,
    version    BIGINT       NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL,
    updated_at TIMESTAMPTZ  NOT NULL
);

-- The current stock of one product in one warehouse.
CREATE TABLE inventory.stock_item (
    sku          VARCHAR(40) NOT NULL,
    warehouse_id UUID        NOT NULL
        CONSTRAINT fk_stock_item_warehouse REFERENCES inventory.warehouse (id),
    on_hand      BIGINT      NOT NULL,
    reserved     BIGINT      NOT NULL DEFAULT 0,
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (sku, warehouse_id),
    CONSTRAINT ck_stock_item_reserved CHECK (reserved >= 0),
    -- Together with the rule above, this also keeps on_hand from going below zero.
    CONSTRAINT ck_stock_item_available CHECK (on_hand >= reserved)
);

CREATE TABLE inventory.reservation (
    id           UUID        PRIMARY KEY,
    order_id     UUID        NOT NULL,
    warehouse_id UUID        NOT NULL
        CONSTRAINT fk_reservation_warehouse REFERENCES inventory.warehouse (id),
    state        VARCHAR(20) NOT NULL
        CONSTRAINT ck_reservation_state
            CHECK (state IN ('ACTIVE', 'CONFIRMED', 'RELEASED', 'EXPIRED', 'CONSUMED')),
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
    reservation_id UUID        NOT NULL
        CONSTRAINT fk_reservation_item_reservation REFERENCES inventory.reservation (id),
    sku            VARCHAR(40) NOT NULL,
    quantity       INTEGER     NOT NULL
        CONSTRAINT ck_reservation_item_quantity CHECK (quantity > 0),
    PRIMARY KEY (reservation_id, sku)
);

-- The ledger: one row for every stock change, with the totals right after it. An entry comes from
-- either a manual operation or a reservation.
CREATE TABLE inventory.stock_movement (
    id              BIGINT       GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    operation_id    UUID         CONSTRAINT uk_stock_movement_operation UNIQUE,
    reservation_id  UUID
        CONSTRAINT fk_stock_movement_reservation REFERENCES inventory.reservation (id),
    sku             VARCHAR(40)  NOT NULL,
    warehouse_id    UUID         NOT NULL,
    type            VARCHAR(20)  NOT NULL,
    on_hand_change  BIGINT       NOT NULL,
    reserved_change BIGINT       NOT NULL,
    on_hand_after   BIGINT       NOT NULL,
    reserved_after  BIGINT       NOT NULL,
    reason          VARCHAR(200) NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT fk_stock_movement_item FOREIGN KEY (sku, warehouse_id)
        REFERENCES inventory.stock_item (sku, warehouse_id),
    CONSTRAINT ck_stock_movement_change CHECK (on_hand_change <> 0 OR reserved_change <> 0),
    CONSTRAINT ck_stock_movement_source CHECK (num_nonnulls(operation_id, reservation_id) = 1),
    -- The same reservation can never be released or shipped twice.
    CONSTRAINT uk_stock_movement_reservation UNIQUE (reservation_id, sku, type)
);

CREATE INDEX ix_stock_movement_item ON inventory.stock_movement (sku, warehouse_id, id DESC);

-- The ledger is append-only, even for someone using SQL directly.
CREATE FUNCTION inventory.reject_ledger_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'The stock ledger cannot be changed. Add a correcting movement instead.';
END;
$$;

CREATE TRIGGER stock_movement_append_only
    BEFORE UPDATE OR DELETE OR TRUNCATE ON inventory.stock_movement
    FOR EACH STATEMENT EXECUTE FUNCTION inventory.reject_ledger_change();
