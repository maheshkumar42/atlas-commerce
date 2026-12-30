CREATE SCHEMA payments;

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
    -- The database itself makes sure that we never return more than we took.
    refund_total     NUMERIC(19,2) NOT NULL DEFAULT 0
        CONSTRAINT ck_payment_refund_total CHECK (refund_total BETWEEN 0 AND amount),
    -- The token is deleted as soon as it is no longer needed.
    CONSTRAINT ck_payment_token CHECK ((token IS NOT NULL) = (state = 'AUTHORIZATION_PENDING'))
);

CREATE UNIQUE INDEX uk_payment_authorization ON payments.payment (authorization_id);
CREATE INDEX ix_payment_state ON payments.payment (state, id DESC);
CREATE INDEX ix_payment_updated ON payments.payment (updated_at);

CREATE TABLE payments.payment_operation (
    payment_id  UUID        NOT NULL
        CONSTRAINT fk_payment_operation_payment REFERENCES payments.payment (id),
    position    INTEGER     NOT NULL,
    key         UUID        NOT NULL CONSTRAINT uk_payment_operation_key UNIQUE,
    type        VARCHAR(20) NOT NULL,
    result      VARCHAR(20) NOT NULL,
    detail      VARCHAR(200),
    started_at  TIMESTAMPTZ NOT NULL,
    finished_at TIMESTAMPTZ,
    PRIMARY KEY (payment_id, position)
);

-- We never start something new while a result is unknown.
CREATE UNIQUE INDEX uk_payment_operation_pending ON payments.payment_operation (payment_id)
    WHERE result = 'PENDING';

CREATE TABLE payments.refund (
    id              UUID          PRIMARY KEY,
    payment_id      UUID          NOT NULL
        CONSTRAINT fk_refund_payment REFERENCES payments.payment (id),
    idempotency_key UUID          NOT NULL,
    amount          NUMERIC(19,2) NOT NULL CONSTRAINT ck_refund_amount CHECK (amount > 0),
    reason          VARCHAR(200)  NOT NULL,
    state           VARCHAR(20)   NOT NULL
        CONSTRAINT ck_refund_state CHECK (state IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    failure         VARCHAR(200),
    next_attempt_at TIMESTAMPTZ   NOT NULL,
    version         BIGINT        NOT NULL,
    created_at      TIMESTAMPTZ   NOT NULL,
    updated_at      TIMESTAMPTZ   NOT NULL,
    CONSTRAINT uk_refund_idempotency_key UNIQUE (payment_id, idempotency_key)
);

CREATE INDEX ix_refund_unfinished ON payments.refund (next_attempt_at) WHERE state = 'PENDING';

CREATE TABLE payments.reconciliation (
    id                UUID        PRIMARY KEY,
    period_start      TIMESTAMPTZ NOT NULL,
    compared          INTEGER     NOT NULL,
    discrepancy_count INTEGER     NOT NULL,
    version           BIGINT      NOT NULL,
    created_at        TIMESTAMPTZ NOT NULL,
    updated_at        TIMESTAMPTZ NOT NULL
);

CREATE TABLE payments.discrepancy (
    reconciliation_id UUID         NOT NULL
        CONSTRAINT fk_discrepancy_reconciliation REFERENCES payments.reconciliation (id),
    position          INTEGER      NOT NULL,
    type              VARCHAR(30)  NOT NULL,
    order_id          VARCHAR(100),
    authorization_id  VARCHAR(100),
    details           VARCHAR(300) NOT NULL,
    PRIMARY KEY (reconciliation_id, position)
);
