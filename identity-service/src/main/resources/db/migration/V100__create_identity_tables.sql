CREATE SCHEMA identity;

CREATE TABLE identity.user_account (
    id            UUID         PRIMARY KEY,
    email         VARCHAR(254) NOT NULL
        CONSTRAINT uk_user_account_email UNIQUE
        CONSTRAINT ck_user_account_email CHECK (email = lower(email)),
    password_hash VARCHAR(200) NOT NULL,
    active        BOOLEAN      NOT NULL,
    version       BIGINT       NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL,
    updated_at    TIMESTAMPTZ  NOT NULL
);

CREATE TABLE identity.user_role (
    user_id UUID        NOT NULL
        CONSTRAINT fk_user_role_user REFERENCES identity.user_account (id),
    role    VARCHAR(30) NOT NULL,
    PRIMARY KEY (user_id, role)
);

-- One row per login. Deleting the row ends the login.
CREATE TABLE identity.login_session (
    id         UUID        PRIMARY KEY,
    user_id    UUID        NOT NULL
        CONSTRAINT fk_login_session_user REFERENCES identity.user_account (id),
    -- Only a hash, so a leaked database does not contain usable tokens.
    token_hash BYTEA       NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX ix_login_session_user ON identity.login_session (user_id);
CREATE INDEX ix_login_session_expiry ON identity.login_session (expires_at);

-- At most one valid reset code per user. A new code replaces the old one.
CREATE TABLE identity.password_reset (
    user_id    UUID        PRIMARY KEY
        CONSTRAINT fk_password_reset_user REFERENCES identity.user_account (id),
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
