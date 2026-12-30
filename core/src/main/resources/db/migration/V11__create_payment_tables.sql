CREATE TABLE payments.payment (
                                  id               UUID          PRIMARY KEY,
                                  order_id         UUID          NOT NULL CONSTRAINT uk_payment_order UNIQUE,
                                  amount           NUMERIC(19,2) NOT NULL CONSTRAINT ck_payment_amount CHECK (amount >= 0),
                                  state            VARCHAR(30)   NOT NULL
                                      CONSTRAINT ck_payment_state CHECK (state IN (
                                                                                   'AUTHORIZATION_PENDING', 'AUTHORIZED', 'DECLINED', 'CAPTURE_PENDING', 'CAPTURED',
                                                                                   'CAPTURE_FAILED', 'VOID_PENDING', 'VOIDED', 'PARTIALLY_REFUNDED', 'REFUNDED')),
                                  token            VARCHAR(100),
                                  authorization_id VARCHAR(100),
                                  version          BIGINT        NOT NULL,
                                  created_at       TIMESTAMPTZ   NOT NULL,
                                  updated_at       TIMESTAMPTZ   NOT NULL,
    -- The token is deleted as soon as it is no longer needed.
                                  CONSTRAINT ck_payment_token CHECK ((token IS NOT NULL) = (state = 'AUTHORIZATION_PENDING'))
);

CREATE TABLE payments.payment_operation (
                                            payment_id  UUID         NOT NULL CONSTRAINT fk_payment_operation_payment REFERENCES payments.payment (id),
                                            position    INTEGER      NOT NULL,
                                            key         UUID         NOT NULL CONSTRAINT uk_payment_operation_key UNIQUE,
                                            type        VARCHAR(20)  NOT NULL,
                                            result      VARCHAR(20)  NOT NULL,
                                            detail      VARCHAR(200),
                                            started_at  TIMESTAMPTZ  NOT NULL,
                                            finished_at TIMESTAMPTZ,
                                            PRIMARY KEY (payment_id, position)
);

-- We never start something new while a result is unknown.
CREATE UNIQUE INDEX uk_payment_operation_pending ON payments.payment_operation (payment_id)
    WHERE result = 'PENDING';

ALTER TABLE orders.customer_order
    ADD COLUMN payment_token VARCHAR(100),
    ADD COLUMN next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now();
ALTER TABLE orders.customer_order ALTER COLUMN next_attempt_at DROP DEFAULT;

-- Orders from before this version have no payment token, so they can never be paid.
INSERT INTO orders.order_state_change (order_id, position, state, reason, changed_at)
SELECT o.id,
       (SELECT count(*) FROM orders.order_state_change c WHERE c.order_id = o.id),
       'CANCELLING',
       'Payments were not available yet.',
       now()
FROM orders.customer_order o
WHERE o.state IN ('CREATED', 'INVENTORY_RESERVED');

UPDATE orders.customer_order SET state = 'CANCELLING', updated_at = now()
WHERE state IN ('CREATED', 'INVENTORY_RESERVED');

ALTER TABLE orders.customer_order
    -- The token is deleted as soon as it is no longer needed.
    ADD CONSTRAINT ck_order_payment_token
        CHECK ((payment_token IS NOT NULL) = (state IN ('CREATED', 'INVENTORY_RESERVED')));

DROP INDEX orders.ix_order_unfinished;
CREATE INDEX ix_order_unfinished ON orders.customer_order (next_attempt_at)
    WHERE state IN ('CREATED', 'INVENTORY_RESERVED', 'PAYMENT_AUTHORIZED', 'CANCELLING');