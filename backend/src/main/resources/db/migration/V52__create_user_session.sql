-- Migration create_user_session (working name M3.10): the application's own session store (main-application plan,
-- stage M3, step M3.10, section 5a (c); Amendment 23 adds the end reason SIGN_IN_FAILED; Errata G3 decides IDLE against
-- EXPIRED by the deadlines' order). Owned by the identity module. The version number in this file's name is provisional
-- and is settled at the merge (Amendment 27 (b)); refer to this migration by its description.
--
-- Grants: none here. With two database accounts, the default privileges set by the migration
-- make_audit_event_append_only (working name M4.2) give the runtime group role SELECT, INSERT, UPDATE, DELETE and
-- MAINTAIN on a table a later migration creates as the owner; the session service needs the first four (the reaper
-- deletes ended rows). Not an append-only table (neither class A nor class B, Amendment 27 (d)): a session's row is
-- updated when the session ends and deleted after the retention, and the lasting record of each lifetime is its audit
-- rows, so the table carries no "Append-only (class B):" marker and is on no list of AppendOnlyTables.
--
-- One row per authenticated session lifetime. Only identity's SessionService reads or writes this table (an
-- architecture rule). The browser holds a random 32-byte token in an HttpOnly cookie; only its SHA-256 hash is stored,
-- and the hash is cleared when the session ends, so a replayed cookie finds nothing. Every end of a lifetime (sign-out,
-- idle or absolute deadline, a disabled account, a newer sign-in in the same browser, a sign-in that failed after its
-- session was created) is written once, with its SIGNED_OUT audit row, under the row lock. Ended rows are deleted after
-- a retention of 7 days by default (labplatform.session.ended-retention); the audit row is the lasting record. Not
-- department-owned: sessions belong to users, and hold no lab data.

CREATE TABLE user_session (
    id                uuid        PRIMARY KEY,
    token_hash        bytea,
    user_id           uuid        NOT NULL,
    method            text        NOT NULL,
    binding           text        NOT NULL,
    created_at        timestamptz NOT NULL,
    last_activity_at  timestamptz NOT NULL,
    idle_deadline     timestamptz NOT NULL,
    absolute_deadline timestamptz NOT NULL,
    ended_at          timestamptz,
    end_reason        text,
    CONSTRAINT user_session_user_fk FOREIGN KEY (user_id) REFERENCES app_user (id) ON DELETE RESTRICT,
    CONSTRAINT user_session_method_check CHECK (method IN ('LOCAL', 'OIDC')),
    CONSTRAINT user_session_end_reason_check
        CHECK (end_reason IN ('SIGNED_OUT', 'IDLE', 'EXPIRED', 'DISABLED', 'REPLACED', 'SIGN_IN_FAILED')),
    CONSTRAINT user_session_ended_together CHECK ((ended_at IS NULL) = (end_reason IS NULL)),
    CONSTRAINT user_session_live_has_token CHECK (ended_at IS NOT NULL OR token_hash IS NOT NULL),
    CONSTRAINT user_session_token_hash_length CHECK (token_hash IS NULL OR octet_length(token_hash) = 32),
    CONSTRAINT user_session_idle_within_absolute CHECK (idle_deadline <= absolute_deadline),
    CONSTRAINT user_session_activity_within_idle CHECK (last_activity_at <= idle_deadline)
);

-- The cookie's lookup: one live session per token hash (ended rows have none).
CREATE UNIQUE INDEX user_session_token_hash_key ON user_session (token_hash) WHERE token_hash IS NOT NULL;
-- A user's live sessions (a disable ends them all).
CREATE INDEX user_session_live_user_idx ON user_session (user_id) WHERE ended_at IS NULL;
-- The reaper's two deadlines, live rows only.
CREATE INDEX user_session_live_idle_deadline_idx ON user_session (idle_deadline) WHERE ended_at IS NULL;
CREATE INDEX user_session_live_absolute_deadline_idx ON user_session (absolute_deadline) WHERE ended_at IS NULL;
-- The retention delete of ended rows.
CREATE INDEX user_session_ended_at_idx ON user_session (ended_at) WHERE ended_at IS NOT NULL;

COMMENT ON TABLE user_session IS
    'One row per authenticated session lifetime (main-application plan M3.10). Read and written only by the identity '
    'module''s SessionService. Ended rows are deleted after labplatform.session.ended-retention; the audit rows '
    'SIGNED_IN and SIGNED_OUT (entity USER_SESSION, entity id = this id) are the lasting record.';
COMMENT ON COLUMN user_session.id IS
    'The lifetime''s id (UUIDv7, made by the application): its audit identity. Never sent to the browser as a credential.';
COMMENT ON COLUMN user_session.token_hash IS
    'SHA-256 of the 32 random bytes in the session cookie; never the token itself. Unique while set; cleared (NULL) when '
    'the session ends, so the old cookie is never admitted again. Never logged.';
COMMENT ON COLUMN user_session.user_id IS
    'The signed-in user (app_user.id). A user is disabled, never deleted (ON DELETE RESTRICT).';
COMMENT ON COLUMN user_session.method IS
    'How the session was started: LOCAL (password checked by the application; dev, demo, ci and test only) or OIDC.';
COMMENT ON COLUMN user_session.binding IS
    '32 random bytes, base64url, returned to the browser tab and sent back with each request (section 5a (h)); a '
    'request whose binding differs is refused. Never logged.';
COMMENT ON COLUMN user_session.created_at IS 'When the session started (UTC).';
COMMENT ON COLUMN user_session.last_activity_at IS
    'The latest use the person made ("still here" or the sign-in); only moves forward, never past idle_deadline.';
COMMENT ON COLUMN user_session.idle_deadline IS
    'When the session ends without use: the last activity plus the idle limit (15 minutes by default), never after '
    'absolute_deadline.';
COMMENT ON COLUMN user_session.absolute_deadline IS
    'When the session ends whatever the use: the start plus the absolute lifetime (8 hours by default). Nothing moves it.';
COMMENT ON COLUMN user_session.ended_at IS 'When the session ended; NULL while it is live. Set together with end_reason.';
COMMENT ON COLUMN user_session.end_reason IS
    'Why it ended: SIGNED_OUT, IDLE (the idle deadline came first, whenever the end was found), EXPIRED (the absolute '
    'deadline, reached because activity had brought the idle deadline to it), DISABLED, REPLACED (a newer sign-in in '
    'the same browser) or SIGN_IN_FAILED (a sign-in refused after its session was created, never delivered); NULL '
    'while live.';
