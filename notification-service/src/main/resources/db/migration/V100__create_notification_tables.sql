CREATE SCHEMA notifications;

-- Only the events of orders say who the customer is.
CREATE TABLE notifications.order_customer (
    order_id    UUID PRIMARY KEY,
    customer_id UUID NOT NULL
);

-- One email about one event. The ID is the ID of the event, so there is never a second one.
CREATE TABLE notifications.notification (
    id              UUID        PRIMARY KEY,
    position        BIGINT      GENERATED ALWAYS AS IDENTITY,
    order_id        UUID        NOT NULL,
    type            VARCHAR(30) NOT NULL
        CONSTRAINT ck_notification_type CHECK (type IN (
            'ORDER_CONFIRMED', 'ORDER_REJECTED', 'ORDER_CANCELLED', 'PAYMENT_REFUNDED',
            'ORDER_SHIPPED', 'ORDER_DELIVERED', 'DELIVERY_FAILED')),
    detail          VARCHAR(200),
    state           VARCHAR(20) NOT NULL DEFAULT 'PENDING'
        CONSTRAINT ck_notification_state CHECK (state IN ('PENDING', 'SENT', 'FAILED')),
    attempts        INTEGER     NOT NULL DEFAULT 0,
    pending_since   TIMESTAMPTZ NOT NULL DEFAULT now(),
    next_attempt_at TIMESTAMPTZ DEFAULT now(),
    last_problem    VARCHAR(100),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    sent_at         TIMESTAMPTZ,
    CONSTRAINT ck_notification_next_attempt
        CHECK ((state = 'PENDING') = (next_attempt_at IS NOT NULL))
);

CREATE INDEX ix_notification_due ON notifications.notification (next_attempt_at)
    WHERE next_attempt_at IS NOT NULL;
CREATE INDEX ix_notification_order ON notifications.notification (order_id, position);
CREATE INDEX ix_notification_state ON notifications.notification (state, position);
