CREATE TABLE platform.outbox_event (
                                       position       BIGINT       GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                                       id             UUID         NOT NULL CONSTRAINT uk_outbox_event_id UNIQUE,
                                       topic          VARCHAR(100) NOT NULL,
                                       key            VARCHAR(100) NOT NULL,
                                       type           VARCHAR(100) NOT NULL,
    -- Text and not JSONB, so that Kafka gets exactly what was saved.
                                       payload        TEXT         NOT NULL,
                                       correlation_id VARCHAR(64),
                                       occurred_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
                                       sent_at        TIMESTAMPTZ
);

CREATE INDEX ix_outbox_event_unsent ON platform.outbox_event (position) WHERE sent_at IS NULL;
CREATE INDEX ix_outbox_event_sent ON platform.outbox_event (sent_at) WHERE sent_at IS NOT NULL;

CREATE TABLE platform.job_lease (
                                    job        VARCHAR(50) PRIMARY KEY,
                                    holder     UUID        NOT NULL,
                                    expires_at TIMESTAMPTZ NOT NULL
);