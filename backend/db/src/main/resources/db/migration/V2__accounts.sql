-- Accounts: users, sessions, invites, password resets and failed logins.
-- Secrets (session ids, invite and reset tokens) are stored only as SHA-256 digests.
-- Users are never deleted: deletion anonymises the row, so ids stay stable for comment authors.
-- Times are supplied by the application; no column defaults to now().

-- Same rule as the domain's EmailAddress: lowercase printable ASCII, one '@'.
CREATE FUNCTION account_valid_email(email text) RETURNS boolean
  LANGUAGE sql IMMUTABLE
  AS $$ SELECT length(email) BETWEEN 3 AND 254 AND email ~ '^[!-?\[-~]+@[!-?\[-~]+$' $$;

CREATE TABLE app_user (
  id                bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  email             text        UNIQUE CHECK (account_valid_email(email)),
  display_name      text        CHECK (length(display_name) BETWEEN 1 AND 60),
  password_hash     text        CHECK (password_hash LIKE '$argon2id$%'),
  status            text        NOT NULL CHECK (status IN ('active', 'deleted')),
  terms_version     text        NOT NULL CHECK (length(terms_version) BETWEEN 1 AND 50),
  terms_accepted_at timestamptz NOT NULL,
  created_at        timestamptz NOT NULL,
  deleted_at        timestamptz,
  -- An active user has every personal field; a deleted user has none.
  CHECK (
    (status = 'active' AND email IS NOT NULL AND display_name IS NOT NULL AND password_hash IS NOT NULL
      AND deleted_at IS NULL)
    OR
    (status = 'deleted' AND email IS NULL AND display_name IS NULL AND password_hash IS NULL
      AND deleted_at IS NOT NULL)
  ),
  CHECK (deleted_at IS NULL OR deleted_at >= created_at)
);

-- Deletion is irreversible: once a row is 'deleted', no column may change.
CREATE FUNCTION app_user_deleted_is_final() RETURNS trigger
  LANGUAGE plpgsql
  AS $$
  BEGIN
    IF OLD.status = 'deleted' AND NEW IS DISTINCT FROM OLD THEN
      RAISE EXCEPTION 'app_user % is deleted and cannot be modified', OLD.id
        USING ERRCODE = 'P0001';
    END IF;
    RETURN NEW;
  END
  $$;

CREATE TRIGGER app_user_deleted_is_final
  BEFORE UPDATE ON app_user
  FOR EACH ROW EXECUTE FUNCTION app_user_deleted_is_final();

CREATE TABLE session (
  id_hash      bytea       PRIMARY KEY CHECK (length(id_hash) = 32),
  user_id      bigint      NOT NULL REFERENCES app_user (id),
  created_at   timestamptz NOT NULL,
  last_used_at timestamptz NOT NULL,
  expires_at   timestamptz NOT NULL,
  CHECK (created_at <= last_used_at AND last_used_at < expires_at)
);
CREATE INDEX session_user_id ON session (user_id);
CREATE INDEX session_expires_at ON session (expires_at);

CREATE TABLE invite (
  id         bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  token_hash bytea       NOT NULL UNIQUE CHECK (length(token_hash) = 32),
  email      text        NOT NULL CHECK (account_valid_email(email)),
  created_at timestamptz NOT NULL,
  expires_at timestamptz NOT NULL,
  used_at    timestamptz,
  used_by    bigint      REFERENCES app_user (id),
  CHECK (created_at < expires_at),
  CHECK ((used_at IS NULL) = (used_by IS NULL))
);
CREATE INDEX invite_email ON invite (email);
CREATE INDEX invite_used_by ON invite (used_by);

CREATE TABLE password_reset (
  id         bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  token_hash bytea       NOT NULL UNIQUE CHECK (length(token_hash) = 32),
  user_id    bigint      NOT NULL REFERENCES app_user (id),
  created_at timestamptz NOT NULL,
  expires_at timestamptz NOT NULL,
  used_at    timestamptz,
  CHECK (created_at < expires_at)
);
CREATE INDEX password_reset_user_id ON password_reset (user_id);

-- Failed logins per submitted email (normalised, not necessarily an account), for the login rate limit.
-- Rows older than the window are pruned by the login path.
CREATE TABLE login_failure (
  id           bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  email_key    text        NOT NULL CHECK (length(email_key) BETWEEN 1 AND 320),
  attempted_at timestamptz NOT NULL
);
CREATE INDEX login_failure_email_key ON login_failure (email_key, attempted_at);
CREATE INDEX login_failure_attempted_at ON login_failure (attempted_at);
