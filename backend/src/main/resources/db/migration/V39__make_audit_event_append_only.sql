-- Migration M4.2, make_audit_event_append_only: the audit log is append-only at the database (main-application plan,
-- section 5d, part (d), as changed by its Erratum 1, items E6 to E8). The version number in this file's name is
-- provisional and is settled when the branch merges (Amendment 27, rule (b)); nothing names it by number.
--
-- 1. audit_read_action: the actions whose rows are reads (category READ of the purge function). Filled here with the
--    four read actions of stage 4 (part (a)); a later read kind is one INSERT in its own stage's migration. With two
--    accounts the runtime role holds SELECT only, so only the owner (a migration) inserts, and the trigger below
--    refuses an update or a delete (the owner's and a superuser's by accident only): a serving login that holds no
--    grant of the owner's role and owns neither the database nor the schema cannot move an action into READ to purge
--    it under the shorter floor (one with such a grant can become the owner). With one account the application is the
--    owner, and the trigger does not cover INSERT, so a plain INSERT by the application could; this holds only with
--    two accounts.
--
-- 2. labplatform_refuse_change(<setting>): one trigger function for the two class A tables (audit_event and
--    audit_read_action). It refuses UPDATE, DELETE and TRUNCATE with the fixed error "<table> is append-only" unless
--    both hold: current_user's oid equals the table's owner (pg_class.relowner for TG_RELID, by equality, so a role
--    that merely inherits the owner role is refused too), and the transaction-local setting named by the trigger's
--    argument reads exactly 'on' (a setting never made reads NULL, one that has ended reads ''; both are "off").
--    Against the owner it stops accidents only; it is not a control over the owner or a superuser, which are trusted.
--    Any role can set either setting (a custom setting needs no privilege), which is why the owner test is there; of
--    the application's code only labplatform_audit_purge sets labplatform.audit_purge, and nothing sets
--    labplatform.audit_read_action_change.
--
--    No foreign key that an audit table holds may ever cascade (ON DELETE or ON UPDATE CASCADE, SET NULL or SET
--    DEFAULT): a cascading action runs as the owner of the table that holds the key, and any role can switch either
--    setting on, so the serving login could delete a department, a user or another parent and the cascade would pass
--    the trigger. Pinned for every class A table by AppendOnlyTablesTest's rule 11 (confdeltype and confupdtype in
--    NO ACTION or RESTRICT), and for audit_event's two keys by AuditEventRepositoryIT.auditForeignKeysNeverCascade.
--
-- 3. labplatform_audit_purge(category, cutoff, record id, event id): the one way the application's code removes
--    audit rows, and the only one open to a serving login that holds no grant of the owner's role and owns neither the
--    database nor the schema; the owner, a login that can become it and a superuser can still remove them
--    deliberately (item 2), and an owner of the database or the schema can drop the table. SECURITY
--    DEFINER, owned by the migration account, search_path pg_catalog then pg_temp last, every table named with its
--    schema (so a caller's temporary table cannot stand in for one). READ rows younger than 2 years and OTHER rows
--    younger than 10 years are never deleted: a later cutoff raises a fixed error and deletes nothing. The floors are
--    assumptions (S4-Q1) and change only by a new, reviewed migration. It switches the setting on, deletes the
--    category's rows older than the cutoff, switches the setting off again before it returns (a set_config(..., true)
--    made inside a function lasts to the end of the caller's transaction), and writes its own AUDIT_PURGED row in the
--    same transaction, with the ids the application passes (PostgreSQL 17 has no UUIDv7 function).
--
-- 4. Grants to the group role named by the Flyway placeholder app_role (labplatform.db.app-role): SELECT, INSERT,
--    UPDATE, DELETE and MAINTAIN on every table, except SELECT, INSERT on audit_event, SELECT on audit_read_action and
--    SELECT on flyway_schema_history; EXECUTE on the purge function; default privileges so that tables a later
--    migration creates as the owner give the same rights without a grant statement. An empty app_role means "one
--    account" and every grant is skipped. The revocations from PUBLIC are made in every case. Flyway pastes app_role
--    and flyway:defaultSchema in as text, before PL/pgSQL parses the block; the application checks both before Flyway
--    is configured (DatabaseAccountsConfiguration), and that is the only defence against injection. The DO block
--    checks app_role again only for well-formed wrong names (public, upper case and the like), refuses an app_role that
--    names the account running the migration, the schema's owner or the audit tables' owner (whose own rights the
--    revokes would take), then
--    uses both names only through format('%I').

-- ---------------------------------------------------------------------------------------------------------------------
-- 1. The read actions
-- ---------------------------------------------------------------------------------------------------------------------

CREATE TABLE audit_read_action (
    action text PRIMARY KEY,
    CONSTRAINT audit_read_action_action_format_check CHECK (action ~ '^[A-Z][A-Z0-9]*(_[A-Z0-9]+)*$')
);

COMMENT ON TABLE audit_read_action IS
    'The audit actions that record reads (patient-level views, lookups and lists; plan section 5d, part (a)). The purge '
    'function deletes their rows under the READ floor (2 years) and every other action''s under the OTHER floor (10 '
    'years). The trigger labplatform_refuse_change refuses UPDATE, DELETE and TRUNCATE (the owner''s and a '
    'superuser''s by accident only). With two accounts the runtime role holds SELECT only, so only the owner inserts a '
    'row, by a reviewed migration, which moves that action to the shorter floor; with one account the application is '
    'the owner and could insert one.';
COMMENT ON COLUMN audit_read_action.action IS
    'An audit_event.action value (same format) whose rows are reads, e.g. SAMPLE_VIEWED.';

INSERT INTO audit_read_action (action)
VALUES ('SAMPLE_VIEWED'), ('SAMPLE_LOOKED_UP'), ('RESULTS_LISTED'), ('RESULT_VIEWED');

-- ---------------------------------------------------------------------------------------------------------------------
-- 2. The trigger function and the triggers of the two class A tables
-- ---------------------------------------------------------------------------------------------------------------------

CREATE FUNCTION labplatform_refuse_change() RETURNS trigger
    LANGUAGE plpgsql
    SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
    IF TG_NARGS = 1
            AND (SELECT c.relowner FROM pg_catalog.pg_class c WHERE c.oid = TG_RELID)
                = (SELECT r.oid FROM pg_catalog.pg_roles r WHERE r.rolname = current_user)
            AND coalesce(pg_catalog.current_setting(TG_ARGV[0], true), '') = 'on' THEN
        IF TG_OP = 'DELETE' THEN
            RETURN OLD;
        END IF;
        RETURN NEW; -- NULL for TRUNCATE, whose return value is ignored
    END IF;
    RAISE EXCEPTION USING MESSAGE = TG_TABLE_NAME || ' is append-only';
END;
$$;

COMMENT ON FUNCTION labplatform_refuse_change() IS
    'Class A trigger (audit tables only): refuses UPDATE, DELETE and TRUNCATE with "<table> is append-only" unless '
    'current_user is the table''s owner (by oid, pg_class.relowner) and the setting named by the trigger''s argument '
    'is ''on'' for the transaction (any role can set it). Against the owner, a login that can become it and a superuser '
    'it stops accidents only.';

CREATE TRIGGER audit_event_refuse_change
    BEFORE UPDATE OR DELETE ON audit_event
    FOR EACH ROW EXECUTE FUNCTION labplatform_refuse_change('labplatform.audit_purge');
CREATE TRIGGER audit_event_refuse_truncate
    BEFORE TRUNCATE ON audit_event
    FOR EACH STATEMENT EXECUTE FUNCTION labplatform_refuse_change('labplatform.audit_purge');

COMMENT ON TRIGGER audit_event_refuse_change ON audit_event IS
    'Refuses UPDATE and DELETE unless the owner runs them with labplatform.audit_purge on (labplatform_audit_purge sets '
    'it; against the owner, accidents only).';
COMMENT ON TRIGGER audit_event_refuse_truncate ON audit_event IS
    'Refuses TRUNCATE unless the owner runs it with labplatform.audit_purge on (labplatform_audit_purge sets it; '
    'against the owner, accidents only).';

-- No function sets labplatform.audit_read_action_change: no account removes or changes a read action by a plain
-- statement (the owner or a superuser could still do it deliberately). Adding one is an INSERT, which the trigger does
-- not cover: only the owner (with one account, the application) or a superuser may make it.
CREATE TRIGGER audit_read_action_refuse_change
    BEFORE UPDATE OR DELETE ON audit_read_action
    FOR EACH ROW EXECUTE FUNCTION labplatform_refuse_change('labplatform.audit_read_action_change');
CREATE TRIGGER audit_read_action_refuse_truncate
    BEFORE TRUNCATE ON audit_read_action
    FOR EACH STATEMENT EXECUTE FUNCTION labplatform_refuse_change('labplatform.audit_read_action_change');

COMMENT ON TRIGGER audit_read_action_refuse_change ON audit_read_action IS
    'Refuses UPDATE and DELETE unless the owner runs them with labplatform.audit_read_action_change on, which no '
    'function sets (against the owner, accidents only).';
COMMENT ON TRIGGER audit_read_action_refuse_truncate ON audit_read_action IS
    'Refuses TRUNCATE unless the owner runs it with labplatform.audit_read_action_change on, which no function sets '
    '(against the owner, accidents only).';

COMMENT ON TABLE audit_event IS
    'Append-only audit log of creates, edits, exports and reads, written synchronously in the same transaction as the '
    'audited change. The trigger labplatform_refuse_change refuses UPDATE, DELETE and TRUNCATE unless the owner runs '
    'them with labplatform.audit_purge on. With two accounts, a serving login (a member of the runtime role, which '
    'holds SELECT and INSERT only) that holds no grant of the owner''s role and owns neither the database nor the '
    'schema cannot change or delete a row, and removes rows only through labplatform_audit_purge, never younger than '
    'its floors. The owner (the migration account), any login that can become it (a serving login with a grant of the '
    'owner''s role is one), and a superuser are stopped from accidents only; an owner of the database or the schema '
    'can drop the table, on which no trigger fires; with one account the application is the owner, so there the '
    'trigger stops only accidental statements.';

-- ---------------------------------------------------------------------------------------------------------------------
-- 3. The purge function
-- ---------------------------------------------------------------------------------------------------------------------

CREATE FUNCTION labplatform_audit_purge(p_category text, p_cutoff timestamptz, p_record_id uuid, p_event_id uuid)
    RETURNS bigint
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
    v_rows bigint;
BEGIN
    IF p_category IS NULL OR p_category NOT IN ('READ', 'OTHER') THEN
        RAISE EXCEPTION USING MESSAGE = 'labplatform_audit_purge: the category must be READ or OTHER';
    END IF;
    IF p_cutoff IS NULL OR p_record_id IS NULL OR p_event_id IS NULL THEN
        RAISE EXCEPTION USING MESSAGE = 'labplatform_audit_purge: the cutoff and both ids are required';
    END IF;
    IF (p_category = 'READ' AND p_cutoff > pg_catalog.now() - interval '2 years')
            OR (p_category = 'OTHER' AND p_cutoff > pg_catalog.now() - interval '10 years') THEN
        RAISE EXCEPTION USING MESSAGE = 'labplatform_audit_purge: the cutoff is younger than the category''s floor';
    END IF;

    PERFORM pg_catalog.set_config('labplatform.audit_purge', 'on', true);
    IF p_category = 'READ' THEN
        DELETE FROM "${flyway:defaultSchema}".audit_event e
         WHERE e.occurred_at < p_cutoff
           AND e.action IN (SELECT r.action FROM "${flyway:defaultSchema}".audit_read_action r);
    ELSE
        DELETE FROM "${flyway:defaultSchema}".audit_event e
         WHERE e.occurred_at < p_cutoff
           AND e.action NOT IN (SELECT r.action FROM "${flyway:defaultSchema}".audit_read_action r);
    END IF;
    GET DIAGNOSTICS v_rows = ROW_COUNT;
    PERFORM pg_catalog.set_config('labplatform.audit_purge', 'off', true);

    INSERT INTO "${flyway:defaultSchema}".audit_event
        (id, event_id, occurred_at, actor_id, action, entity_type, entity_id, department_id, diff)
    VALUES (p_record_id, p_event_id, pg_catalog.now(), NULL, 'AUDIT_PURGED', 'AUDIT_LOG', NULL, NULL,
            -- The cutoff as UTC text, whatever the session's TimeZone (a timestamptz would be written with its offset).
            pg_catalog.jsonb_build_object(
                'category', p_category,
                'cutoff', pg_catalog.to_char(p_cutoff AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
                'rows', v_rows, 'source', 'audit-purge'));
    RETURN v_rows;
END;
$$;

COMMENT ON FUNCTION labplatform_audit_purge(text, timestamptz, uuid, uuid) IS
    'The one way the application''s code removes audit rows (and the only one open to a serving login with no grant '
    'of the owner''s role): deletes the rows of a category (READ: the actions in '
    'audit_read_action; OTHER: every other action) older than the cutoff and writes one AUDIT_PURGED row with the '
    'count, in the caller''s transaction. Refuses a cutoff younger than 2 years (READ) or 10 years (OTHER). SECURITY '
    'DEFINER; EXECUTE revoked from PUBLIC and granted to the runtime role (the owner and a superuser can always run '
    'it).';

REVOKE EXECUTE ON FUNCTION labplatform_audit_purge(text, timestamptz, uuid, uuid) FROM PUBLIC;
-- Stated although nothing grants them to PUBLIC today.
REVOKE UPDATE, DELETE, TRUNCATE ON audit_event FROM PUBLIC;
REVOKE INSERT, UPDATE, DELETE, TRUNCATE ON audit_read_action FROM PUBLIC;

-- ---------------------------------------------------------------------------------------------------------------------
-- 4. The grants to the runtime group role (skipped with one account)
-- ---------------------------------------------------------------------------------------------------------------------

DO $$
DECLARE
    v_role   text := '${app_role}';
    v_schema text := '${flyway:defaultSchema}';
BEGIN
    IF v_role = '' THEN
        RETURN; -- one account: it owns everything; nothing to grant
    END IF;
    -- A second check, for well-formed wrong names only: DatabaseAccountsProperties refuses the same before Flyway is
    -- configured. It is no defence against injection: the value was pasted into this block's text before PL/pgSQL
    -- parsed it, so a quote or a dollar quote in it would already have acted. "public" in a GRANT is PUBLIC (every
    -- role) even quoted, "none" is reserved, and pg_ names are PostgreSQL's own roles.
    IF v_role !~ '^[a-z_][a-z0-9_]{0,62}$' OR v_role IN ('public', 'none') OR left(v_role, 3) = 'pg_' THEN
        RAISE EXCEPTION USING MESSAGE = 'app_role is not a valid role name';
    END IF;
    -- The group role is never the account running this migration, the schema's owner, nor the owner of the audit
    -- tables (code review round 2, suggestion 11, and its confirm reading, suggestion 1): the revokes below take rights
    -- from the role they name, so the role at risk is the tables' owner, whose own rights on them would go, and the
    -- purge, or a later migration that adds a read action, would fail long after this one. That owner is current_user
    -- in every set-up here, but need not be: a login that inherits a group role which created the tables runs as
    -- itself and can still revoke as that role.
    IF v_role = current_user
            OR v_role = (SELECT n.nspowner::regrole::text FROM pg_catalog.pg_namespace n WHERE n.nspname = v_schema)
            OR v_role = (SELECT c.relowner::regrole::text FROM pg_catalog.pg_class c
                          WHERE c.oid = pg_catalog.to_regclass(pg_catalog.format('%I.%I', v_schema, 'audit_event'))) THEN
        RAISE EXCEPTION USING
            MESSAGE = 'app_role names the account that runs the migration, or owns the schema or the audit tables';
    END IF;

    -- No USAGE grant on the schema: PUBLIC holds it on public, and the schema's owner (not the migration account in a
    -- deployment) would have to give it; a grant here would only warn.
    EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE, MAINTAIN ON ALL TABLES IN SCHEMA %I TO %I', v_schema, v_role);

    -- The two audit tables: no change, and no MAINTAIN.
    EXECUTE format('REVOKE UPDATE, DELETE, TRUNCATE, REFERENCES, TRIGGER, MAINTAIN ON %I.%I FROM %I',
                   v_schema, 'audit_event', v_role);
    EXECUTE format('REVOKE INSERT, UPDATE, DELETE, TRUNCATE, REFERENCES, TRIGGER, MAINTAIN ON %I.%I FROM %I',
                   v_schema, 'audit_read_action', v_role);
    -- Flyway's history keeps SELECT only.
    EXECUTE format('REVOKE INSERT, UPDATE, DELETE, TRUNCATE, REFERENCES, TRIGGER, MAINTAIN ON %I.%I FROM %I',
                   v_schema, 'flyway_schema_history', v_role);

    EXECUTE format('GRANT EXECUTE ON FUNCTION %I.labplatform_audit_purge(text, timestamptz, uuid, uuid) TO %I',
                   v_schema, v_role);

    -- Tables a later migration creates (as the owner, which runs every migration) give the same rights. A class B
    -- table revokes UPDATE, DELETE, TRUNCATE, REFERENCES and TRIGGER in its own migration.
    EXECUTE format('ALTER DEFAULT PRIVILEGES IN SCHEMA %I GRANT SELECT, INSERT, UPDATE, DELETE, MAINTAIN ON TABLES TO %I',
                   v_schema, v_role);
END
$$;
