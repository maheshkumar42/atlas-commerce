CREATE TABLE cart.promotion (
                                id               UUID          PRIMARY KEY,
                                code             VARCHAR(30)   NOT NULL CONSTRAINT uk_promotion_code UNIQUE,
                                type             VARCHAR(20)   NOT NULL,
                                value            NUMERIC(12,2) NOT NULL,
                                minimum_subtotal NUMERIC(12,2) NOT NULL,
                                starts_at        TIMESTAMPTZ   NOT NULL,
                                ends_at          TIMESTAMPTZ   NOT NULL,
                                active           BOOLEAN       NOT NULL,
                                version          BIGINT        NOT NULL,
                                created_at       TIMESTAMPTZ   NOT NULL,
                                updated_at       TIMESTAMPTZ   NOT NULL,
                                CONSTRAINT ck_promotion_value CHECK (value > 0 AND (type <> 'PERCENT' OR value <= 100)),
                                CONSTRAINT ck_promotion_minimum CHECK (minimum_subtotal >= 0),
                                CONSTRAINT ck_promotion_period CHECK (starts_at < ends_at)
);

-- One cart per customer. It holds no prices, because they can change until the order is placed.
CREATE TABLE cart.cart (
                           customer_id  UUID        PRIMARY KEY,
                           promotion_id UUID        CONSTRAINT fk_cart_promotion REFERENCES cart.promotion (id),
                           updated_at   TIMESTAMPTZ NOT NULL
);

CREATE INDEX ix_cart_updated ON cart.cart (updated_at);

CREATE TABLE cart.cart_item (
                                customer_id UUID        NOT NULL
                                    CONSTRAINT fk_cart_item_cart REFERENCES cart.cart (customer_id) ON DELETE CASCADE,
                                sku         VARCHAR(40) NOT NULL,
                                quantity    INTEGER     NOT NULL CONSTRAINT ck_cart_item_quantity CHECK (quantity BETWEEN 1 AND 99),
                                added_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
                                PRIMARY KEY (customer_id, sku)
);