-- Which events each consumer has handled, so that it ignores them the second time.
CREATE TABLE platform.processed_event (
                                          consumer     VARCHAR(50) NOT NULL,
                                          event_id     UUID        NOT NULL,
                                          processed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                                          CONSTRAINT pk_processed_event PRIMARY KEY (consumer, event_id)
);

-- Events that a consumer could not handle. Anything can be missing in a broken event.
CREATE TABLE platform.dead_letter (
                                      id             UUID        PRIMARY KEY,
                                      consumer       VARCHAR(50) NOT NULL,
                                      topic          TEXT        NOT NULL,
                                      partition      INTEGER     NOT NULL,
                                      "offset"       BIGINT      NOT NULL,
                                      event_id       TEXT,
                                      type           TEXT,
                                      time           TEXT,
                                      correlation_id TEXT,
                                      payload        TEXT,
                                      error          TEXT        NOT NULL,
                                      failed_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
                                      CONSTRAINT uk_dead_letter_position UNIQUE (consumer, topic, partition, "offset")
);

-- One row for each order. Events of orders and payments can arrive in any order,
-- so everything except the ID can still be unknown.
CREATE TABLE reporting.sale (
                                order_id  UUID           PRIMARY KEY,
                                placed_at TIMESTAMPTZ,
                                state     VARCHAR(20)    CONSTRAINT ck_sale_state
                                    CHECK (state IN ('PLACED', 'CONFIRMED', 'REJECTED', 'CANCELLED')),
                                total     NUMERIC(19, 2),
                                captured  NUMERIC(19, 2) NOT NULL DEFAULT 0,
                                refunded  NUMERIC(19, 2) NOT NULL DEFAULT 0
);

CREATE INDEX ix_sale_placed ON reporting.sale (placed_at);

CREATE TABLE reporting.sale_line (
                                     order_id   UUID           NOT NULL CONSTRAINT fk_sale_line_sale REFERENCES reporting.sale (order_id),
                                     position   INTEGER        NOT NULL,
                                     sku        VARCHAR(50)    NOT NULL,
                                     name       VARCHAR(200)   NOT NULL,
                                     quantity   INTEGER        NOT NULL,
                                     unit_price NUMERIC(19, 2) NOT NULL,
                                     CONSTRAINT pk_sale_line PRIMARY KEY (order_id, position)
);