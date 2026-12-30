-- The tables that the platform needs in the database of each service. The core created its own
-- with V8, V13 and V14, so a change here also needs a new migration in the core.
CREATE SCHEMA platform;

-- Who did what. It holds IDs instead of emails, because it is kept for a long time.
CREATE TABLE platform.audit_entry (
    id             BIGINT       GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    actor          VARCHAR(100) NOT NULL,
    action         VARCHAR(50)  NOT NULL,
    subject        VARCHAR(100) NOT NULL,
    details        TEXT         NOT NULL,
    correlation_id VARCHAR(64),
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX ix_audit_entry_subject ON platform.audit_entry (subject, id DESC);
CREATE INDEX ix_audit_entry_actor ON platform.audit_entry (actor, id DESC);

CREATE FUNCTION platform.reject_audit_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'The audit log cannot be changed.';
END;
$$;

CREATE TRIGGER audit_entry_append_only
    BEFORE UPDATE OR DELETE OR TRUNCATE ON platform.audit_entry
    FOR EACH STATEMENT EXECUTE FUNCTION platform.reject_audit_change();

-- Events that wait to be sent to Kafka.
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
