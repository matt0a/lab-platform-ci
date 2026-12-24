-- Migration M4.2, make_audit_event_append_only: the audit log is append-only at the database (main-application plan,
-- section 5d, part (d), as changed by its Erratum 1, items E6 to E8). The version number in this file's name is
-- provisional and is settled when the branch merges (Amendment 27, rule (b)); nothing names it by number.
--
-- 1. audit_read_action: the actions whose rows are reads (category READ of the purge function). Filled here with the
--    four read actions of stage 4 (part (a)); a later read kind is one INSERT in its own stage's migration. Only a
--    migration (the owner) inserts; the runtime role holds SELECT only, and the trigger below refuses an update or a
--    delete (the owner's by accident only), so the application cannot move an action into READ to purge it under the
--    shorter floor.
--
-- 2. labplatform_refuse_change(<setting>): one trigger function for the two class A tables (audit_event and
--    audit_read_action). It refuses UPDATE, DELETE and TRUNCATE with the fixed error "<table> is append-only" unless
--    both hold: current_user's oid equals the table's owner (pg_class.relowner for TG_RELID, by equality, so a role
--    that merely inherits the owner role is refused too), and the transaction-local setting named by the trigger's
--    argument reads exactly 'on' (a setting never made reads NULL, one that has ended reads ''; both are "off").
--    Against the owner it stops accidents only; it is not a control over the owner or a superuser, which are trusted.
--    Only labplatform_audit_purge sets labplatform.audit_purge; nothing sets labplatform.audit_read_action_change.
--
-- 3. labplatform_audit_purge(category, cutoff, record id, event id): the one way the application removes audit rows
--    (the owner can still remove them deliberately, item 2). SECURITY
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
--    in as text; the application checks it before Flyway is configured (DatabaseAccountsConfiguration), and the DO
--    block checks it again before using it, only through format('%I').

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
    'years). Append-only: the runtime role holds SELECT only, and the trigger labplatform_refuse_change refuses UPDATE, '
    'DELETE and TRUNCATE (the owner''s by accident only); only a reviewed migration inserts a row, which moves that '
    'action to the shorter floor.';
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
    'is ''on'' for the transaction. Against the owner it stops accidents only.';

CREATE TRIGGER audit_event_refuse_change
    BEFORE UPDATE OR DELETE ON audit_event
    FOR EACH ROW EXECUTE FUNCTION labplatform_refuse_change('labplatform.audit_purge');
CREATE TRIGGER audit_event_refuse_truncate
    BEFORE TRUNCATE ON audit_event
    FOR EACH STATEMENT EXECUTE FUNCTION labplatform_refuse_change('labplatform.audit_purge');

COMMENT ON TRIGGER audit_event_refuse_change ON audit_event IS
    'Refuses UPDATE and DELETE except by the owner inside labplatform_audit_purge (setting labplatform.audit_purge).';
COMMENT ON TRIGGER audit_event_refuse_truncate ON audit_event IS
    'Refuses TRUNCATE except by the owner inside labplatform_audit_purge (setting labplatform.audit_purge).';

-- No function sets labplatform.audit_read_action_change: no account removes or reclassifies a read action by
-- mistake (the owner could still do it deliberately).
CREATE TRIGGER audit_read_action_refuse_change
    BEFORE UPDATE OR DELETE ON audit_read_action
    FOR EACH ROW EXECUTE FUNCTION labplatform_refuse_change('labplatform.audit_read_action_change');
CREATE TRIGGER audit_read_action_refuse_truncate
    BEFORE TRUNCATE ON audit_read_action
    FOR EACH STATEMENT EXECUTE FUNCTION labplatform_refuse_change('labplatform.audit_read_action_change');

COMMENT ON TRIGGER audit_read_action_refuse_change ON audit_read_action IS
    'Refuses UPDATE and DELETE (setting labplatform.audit_read_action_change, which no function sets).';
COMMENT ON TRIGGER audit_read_action_refuse_truncate ON audit_read_action IS
    'Refuses TRUNCATE (setting labplatform.audit_read_action_change, which no function sets).';

COMMENT ON TABLE audit_event IS
    'Append-only audit log of creates, edits, exports and reads, written synchronously in the same transaction as the '
    'audited change. No account the application uses in a deployment can change or delete a row: the runtime role '
    'holds SELECT and INSERT only, and the trigger labplatform_refuse_change refuses UPDATE, DELETE and TRUNCATE '
    'unless the owner runs them with labplatform.audit_purge on. Rows are removed only through labplatform_audit_purge, '
    'never younger than its floors. The owner account, and any login that can become it, is stopped from accidents '
    'only; with one account (the application owns every table) the trigger stops only accidental statements.';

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
            pg_catalog.jsonb_build_object(
                'category', p_category, 'cutoff', p_cutoff, 'rows', v_rows, 'source', 'audit-purge'));
    RETURN v_rows;
END;
$$;

COMMENT ON FUNCTION labplatform_audit_purge(text, timestamptz, uuid, uuid) IS
    'The one way the application removes audit rows: deletes the rows of a category (READ: the actions in '
    'audit_read_action; OTHER: every other action) older than the cutoff and writes one AUDIT_PURGED row with the '
    'count, in the caller''s transaction. Refuses a cutoff younger than 2 years (READ) or 10 years (OTHER). SECURITY '
    'DEFINER; EXECUTE revoked from PUBLIC and granted to the runtime role (the owner can always run it).';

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
    -- A second layer: DatabaseAccountsProperties refuses the same before Flyway is configured. "public" in a GRANT is
    -- PUBLIC (every role) even quoted, "none" is reserved, and pg_ names are PostgreSQL's own roles.
    IF v_role !~ '^[a-z_][a-z0-9_]{0,62}$' OR v_role IN ('public', 'none') OR left(v_role, 3) = 'pg_' THEN
        RAISE EXCEPTION USING MESSAGE = 'app_role is not a valid role name';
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
