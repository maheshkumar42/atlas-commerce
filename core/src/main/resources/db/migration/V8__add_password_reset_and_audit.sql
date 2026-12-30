-- At most one valid reset code per user. A new code replaces the old one.
CREATE TABLE identity.password_reset (
                                         user_id    UUID        PRIMARY KEY CONSTRAINT fk_password_reset_user REFERENCES identity.user_account (id),
    -- Only a hash, so a leaked database does not contain usable codes.
                                         token_hash BYTEA       NOT NULL,
                                         created_at TIMESTAMPTZ NOT NULL,
                                         expires_at TIMESTAMPTZ NOT NULL
);

-- Counts password checks, also for emails without an account.
CREATE TABLE identity.login_attempt (
    -- A hash, because people sometimes type their password into the email field.
                                        email_hash BYTEA       PRIMARY KEY,
                                        attempts   INTEGER     NOT NULL,
                                        started_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX ix_login_attempt_started ON identity.login_attempt (started_at);

-- Technical data that belongs to no business module.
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