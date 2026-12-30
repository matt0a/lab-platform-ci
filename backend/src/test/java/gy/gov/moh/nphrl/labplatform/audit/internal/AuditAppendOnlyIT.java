package gy.gov.moh.nphrl.labplatform.audit.internal;

import static gy.gov.moh.nphrl.labplatform.audit.internal.AppendOnlyAuditDatabase.DELETER;
import static gy.gov.moh.nphrl.labplatform.audit.internal.AppendOnlyAuditDatabase.NO_PRIVILEGE;
import static gy.gov.moh.nphrl.labplatform.audit.internal.AppendOnlyAuditDatabase.OWNER;
import static gy.gov.moh.nphrl.labplatform.audit.internal.AppendOnlyAuditDatabase.RAISED;
import static gy.gov.moh.nphrl.labplatform.audit.internal.AppendOnlyAuditDatabase.RUNTIME;
import static gy.gov.moh.nphrl.labplatform.audit.internal.AppendOnlyAuditDatabase.RUNTIME_GROUP;
import static gy.gov.moh.nphrl.labplatform.audit.internal.AppendOnlyAuditDatabase.count;
import static gy.gov.moh.nphrl.labplatform.audit.internal.AppendOnlyAuditDatabase.execute;
import static gy.gov.moh.nphrl.labplatform.audit.internal.AppendOnlyAuditDatabase.exists;
import static gy.gov.moh.nphrl.labplatform.audit.internal.AppendOnlyAuditDatabase.insertAuditRow;
import static gy.gov.moh.nphrl.labplatform.audit.internal.AppendOnlyAuditDatabase.one;
import static gy.gov.moh.nphrl.labplatform.audit.internal.AppendOnlyAuditDatabase.purge;
import static gy.gov.moh.nphrl.labplatform.audit.internal.AppendOnlyAuditDatabase.refusal;
import static gy.gov.moh.nphrl.labplatform.audit.internal.AppendOnlyAuditDatabase.update;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLWarning;
import java.sql.Savepoint;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The audit log is append-only at the database (main-application plan M4.2; section 5d, part (d), as changed by
 * Erratum 1, items E6 to E8): with two accounts, a serving login that holds no grant of the owner's role and owns
 * neither the database nor the schema cannot change or delete a row (this class's runtime login is such a login); the
 * owner, a login that can become it and a superuser are stopped from accidents only (a plain statement; the owner can
 * open the trigger deliberately), and an owner of the database or the schema can drop the table; with one account the
 * application is the owner (the one-account case below). On a container
 * of its own with accounts the test creates
 * ({@link AppendOnlyAuditDatabase}): the owner {@code labplatform_owner}, not a superuser, which ran every migration;
 * the runtime login {@code labplatform_app}, a member of the group role {@code labplatform_runtime} that the
 * migration's grants name; and {@code labplatform_deleter}, which holds {@code DELETE} on {@code audit_event} without
 * owning it.
 *
 * <p>Every case works inside transactions it rolls back, except the two that need a committed row or table, which
 * name only their own rows; so the cases do not depend on each other's rows, and counts are read before and after.
 *
 * <p><strong>What this class sees of the guard, and what it does not</strong> (step M4.37). It tries real changes, so it
 * sees a guard that lets one of them through, whatever the reason: every column of {@code audit_event} updated to itself
 * and really changed, and the row's deletion, each on a bare row and on a realistic one (an actor, an entity, a
 * department, a diff, a read action), made now and twelve years ago; and the truncation. It tries these changes and
 * no others: the guard function's text is held by the review of each migration until a later step of the audit and
 * privacy stage pins it. The trigger's own shape in the catalogue is read by {@code AppendOnlyTablesTest}, rule 3.
 * Neither class guards against a session whose {@code session_replication_role} is {@code replica}, where the trigger
 * does not fire and nothing in the catalogue changes;
 * {@link #aSuperusersReplicaSessionPassesTheTriggerAndNoOtherAccountMaySetIt} shows that limit. It will be held by the
 * reading of the migrations once step M4.36c is merged, and is held by the accounts' rights.
 */
class AuditAppendOnlyIT {

    private static final String APPEND_ONLY = "audit_event is append-only";
    private static final String FLOOR = "the cutoff is younger than the category's floor";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static AppendOnlyAuditDatabase database;

    @BeforeAll
    static void startTheDatabase() throws SQLException {
        database = AppendOnlyAuditDatabase.start();
    }

    @AfterAll
    static void stopTheDatabase() {
        if (database != null) {
            database.close();
        }
    }

    // ---- Who owns what (Erratum 1, E6), and ANALYZE without MAINTAIN (E8, row 8.1) ----

    @Test
    void theOwnerWhoMigratedOwnsTheAuditTablesAndThePurgeFunctionAndIsNoSuperuser() throws SQLException {
        try (Connection superuser = database.superuser()) {
            assertThat(one(
                            superuser,
                            "SELECT relowner::regrole::text FROM pg_class WHERE oid = 'public.audit_event'::regclass"))
                    .isEqualTo(OWNER);
            assertThat(one(
                            superuser,
                            "SELECT relowner::regrole::text FROM pg_class"
                                    + " WHERE oid = 'public.audit_read_action'::regclass"))
                    .isEqualTo(OWNER);
            assertThat(one(superuser, "SELECT rolsuper FROM pg_roles WHERE rolname = ?", OWNER))
                    .isEqualTo("f");
            assertThat(one(
                            superuser,
                            "SELECT proowner::regrole::text || ' ' || prosecdef FROM pg_proc"
                                    + " WHERE oid = 'public.labplatform_audit_purge(text, timestamptz, uuid, uuid)'"
                                    + "::regprocedure"))
                    .isEqualTo(OWNER + " true");
        }
    }

    @Test
    void analyseOfTheAuditLogByTheRuntimeAccountWarnsAndDoesNotFail() throws SQLException {
        try (Connection runtime = database.as(RUNTIME);
                Statement statement = runtime.createStatement()) {
            runtime.setAutoCommit(true);
            statement.execute("ANALYZE audit_event");
            SQLWarning warning = statement.getWarnings();
            assertThat((Throwable) warning).as("a WARNING, no error").isNotNull();
            assertThat(warning.getMessage())
                    .contains("permission denied to analyze")
                    .contains("audit_event");

            // The control: a table where the runtime role holds MAINTAIN is analysed without a warning.
            statement.clearWarnings();
            statement.execute("ANALYZE department");
            assertThat((Throwable) statement.getWarnings()).isNull();
        }
    }

    // ---- The runtime account ----

    @Test
    void theRuntimeAccountCannotUpdateDeleteOrTruncateTheLog() throws SQLException {
        try (Connection runtime = database.as(RUNTIME)) {
            for (String change : List.of(
                    "UPDATE audit_event SET action = 'EXPORT_CREATED' WHERE id = ?",
                    "DELETE FROM audit_event WHERE id = ?",
                    "TRUNCATE audit_event")) {
                UUID row = insertAuditRow(runtime, "SAMPLE_REGISTERED", "now()");
                SQLException refused = change.contains("?") ? refusal(runtime, change, row) : refusal(runtime, change);
                assertThat(refused.getSQLState()).as(change).isEqualTo(NO_PRIVILEGE);
            }
        }
    }

    @Test
    void theRuntimeAccountMaySetThePurgeSettingAndStillCannotDelete() throws SQLException {
        try (Connection runtime = database.as(RUNTIME)) {
            UUID row = insertAuditRow(runtime, "SAMPLE_REGISTERED", "now()");
            execute(runtime, "SET LOCAL labplatform.audit_purge = 'on'");
            assertThat(one(runtime, "SELECT current_setting('labplatform.audit_purge')"))
                    .isEqualTo("on");
            SQLException refused = refusal(runtime, "DELETE FROM audit_event WHERE id = ?", row);
            assertThat(refused.getSQLState()).isEqualTo(NO_PRIVILEGE);
        }
    }

    @Test
    void theRuntimeAccountCannotSwitchTheTriggersOff() throws SQLException {
        try (Connection runtime = database.as(RUNTIME)) {
            SQLException refused = refusal(runtime, "ALTER TABLE audit_event DISABLE TRIGGER ALL");
            assertThat(refused.getSQLState()).isEqualTo(NO_PRIVILEGE);
            assertThat(refused.getMessage()).contains("must be owner");
        }
    }

    @Test
    void theRuntimeAccountInsertsWithOnConflictDoNothing() throws SQLException {
        try (Connection runtime = database.as(RUNTIME)) {
            UUID event = UUID.randomUUID();
            String insert = "INSERT INTO audit_event (id, event_id, occurred_at, action, entity_type, diff)"
                    + " VALUES (?, ?, now(), 'SAMPLE_REGISTERED', 'SAMPLE', '{}') ON CONFLICT (event_id) DO NOTHING";
            assertThat(update(runtime, insert, UUID.randomUUID(), event)).isEqualTo(1);
            assertThat(update(runtime, insert, UUID.randomUUID(), event)).isZero();
            assertThat(count(runtime, "SELECT count(*) FROM audit_event WHERE event_id = ?", event))
                    .isEqualTo(1);
            runtime.rollback();
        }
    }

    @Test
    void theRuntimeRoleHoldsExactlyItsRightsOnTheAuditObjects() throws SQLException {
        try (Connection superuser = database.superuser()) {
            for (String role : List.of(RUNTIME_GROUP, RUNTIME)) {
                assertThat(privileges(superuser, role, "audit_event")).as(role).containsExactly("SELECT", "INSERT");
                assertThat(privileges(superuser, role, "audit_read_action"))
                        .as(role)
                        .containsExactly("SELECT");
                assertThat(privileges(superuser, role, "flyway_schema_history"))
                        .as(role)
                        .containsExactly("SELECT");
                assertThat(privileges(superuser, role, "department"))
                        .as(role)
                        .containsExactly("SELECT", "INSERT", "UPDATE", "DELETE", "MAINTAIN");
                assertThat(one(
                                superuser,
                                "SELECT has_function_privilege(?, 'public.labplatform_audit_purge(text, timestamptz,"
                                        + " uuid, uuid)', 'EXECUTE')",
                                role))
                        .as(role)
                        .isEqualTo("t");
            }
            // A login outside the group stands for PUBLIC: no EXECUTE on the purge function.
            assertThat(one(
                            superuser,
                            "SELECT has_function_privilege(?, 'public.labplatform_audit_purge(text, timestamptz, uuid,"
                                    + " uuid)', 'EXECUTE')",
                            DELETER))
                    .isEqualTo("f");
        }
    }

    @Test
    void aTableTheOwnerCreatesAfterwardsGivesTheRuntimeAccountItsRights() throws SQLException {
        try (Connection owner = database.as(OWNER)) {
            execute(owner, "CREATE TABLE m42_default_privileges_probe (id integer PRIMARY KEY, label text)");
            owner.commit();
        }
        try (Connection runtime = database.as(RUNTIME)) {
            assertThat(update(runtime, "INSERT INTO m42_default_privileges_probe VALUES (1, 'a')"))
                    .isEqualTo(1);
            assertThat(update(runtime, "UPDATE m42_default_privileges_probe SET label = 'b' WHERE id = 1"))
                    .isEqualTo(1);
            assertThat(count(runtime, "SELECT count(*) FROM m42_default_privileges_probe"))
                    .isEqualTo(1);
            assertThat(update(runtime, "DELETE FROM m42_default_privileges_probe WHERE id = 1"))
                    .isEqualTo(1);
            runtime.commit();
        }
        try (Connection superuser = database.superuser()) {
            assertThat(privileges(superuser, RUNTIME_GROUP, "m42_default_privileges_probe"))
                    .containsExactly("SELECT", "INSERT", "UPDATE", "DELETE", "MAINTAIN");
        } finally {
            try (Connection owner = database.as(OWNER)) {
                execute(owner, "DROP TABLE m42_default_privileges_probe");
                owner.commit();
            }
        }
    }

    // ---- The owner, and a role that holds DELETE without owning ----

    @Test
    void theOwnerIsRefusedEveryChangeWithoutTheSetting() throws SQLException {
        try (Connection owner = database.as(OWNER)) {
            for (String change : List.of(
                    "UPDATE audit_event SET action = 'EXPORT_CREATED' WHERE id = ?",
                    "DELETE FROM audit_event WHERE id = ?",
                    "TRUNCATE audit_event")) {
                UUID row = insertAuditRow(owner, "SAMPLE_REGISTERED", "now()");
                SQLException refused = change.contains("?") ? refusal(owner, change, row) : refusal(owner, change);
                assertThat(refused.getSQLState()).as(change).isEqualTo(RAISED);
                assertThat(refused.getMessage()).as(change).contains(APPEND_ONLY);
            }
        }
    }

    /**
     * Step M4.37: no column and no age of a row is free. The columns come from the catalogue, so a later one is tried
     * too. A trigger limited to columns ({@code UPDATE OF action}) fires only when one of them stands in the {@code SET},
     * whatever the value, so each column is set to itself; a guard that lets a row through only when a value really
     * changes would pass all of those, so each column is really changed as well. A bare row (no actor, entity or
     * department, an empty diff) looks like few real ones, so a realistic row is tried beside it: a guard that opens for
     * rows with an actor would pass on the bare row alone. The old rows are the owner's plain inserts, which the trigger
     * does not cover, and are never committed. The row is inserted again for each attempt, because {@code refusal} rolls
     * the transaction back.
     */
    @Test
    void theOwnerIsRefusedAChangeOfEveryColumnAndTheDeletionOfANewRowAndOfAnOldOne() throws SQLException {
        try (Connection owner = database.as(OWNER)) {
            Map<String, String> columns = auditEventColumns(owner);
            assertThat(columns).as("the columns read from the catalogue").hasSizeGreaterThanOrEqualTo(9);
            List<String> changes = new ArrayList<>();
            columns.forEach((column, type) -> {
                changes.add("UPDATE audit_event SET " + column + " = " + column + " WHERE id = ?");
                changes.add("UPDATE audit_event SET " + column + " = " + anotherValue(column, type) + " WHERE id = ?");
            });
            changes.add("DELETE FROM audit_event WHERE id = ?");

            for (boolean realistic : List.of(false, true)) {
                for (String occurredAt : List.of("now()", "now() - interval '12 years'")) {
                    for (String change : changes) {
                        UUID row = realistic
                                ? insertRealisticAuditRow(owner, occurredAt)
                                : insertAuditRow(owner, "SAMPLE_REGISTERED", occurredAt);
                        // The comment changes nothing for the database; it puts the kind of row into a failure's
                        // message.
                        String labelled = change + " /* a " + (realistic ? "realistic" : "bare") + " row of "
                                + occurredAt + " */";
                        SQLException refused = refusal(owner, labelled, row);
                        assertThat(refused.getSQLState()).as(labelled).isEqualTo(RAISED);
                        assertThat(refused.getMessage()).as(labelled).contains(APPEND_ONLY);
                    }
                }
            }
        }
    }

    /**
     * Step M4.37: a limit of the trigger, not a defence. In a session whose {@code session_replication_role} is
     * {@code replica} an ordinary trigger does not fire, so a superuser changes an old row; the owner and the runtime
     * account may not set that role. The control first: without the setting the same superuser is refused the same change
     * of such a row, so it is the setting that lets the change through. Nothing is committed.
     */
    @Test
    void aSuperusersReplicaSessionPassesTheTriggerAndNoOtherAccountMaySetIt() throws SQLException {
        String replica = "SET LOCAL session_replication_role = replica";
        try (Connection superuser = database.superuser()) {
            // Off first: with auto-commit on, SET LOCAL would end with its own statement.
            superuser.setAutoCommit(false);
            String change = "UPDATE audit_event SET action = 'EXPORT_CREATED' WHERE id = ?";
            UUID control = insertAuditRow(superuser, "SAMPLE_REGISTERED", "now() - interval '12 years'");
            SQLException refused = refusal(superuser, change, control);
            assertThat(refused.getSQLState()).as("without the setting").isEqualTo(RAISED);
            assertThat(refused.getMessage()).as("without the setting").contains(APPEND_ONLY);

            UUID row = insertAuditRow(superuser, "SAMPLE_REGISTERED", "now() - interval '12 years'");
            execute(superuser, replica);
            assertThat(update(superuser, change, row))
                    .as("the old row changed, the trigger not fired")
                    .isEqualTo(1);
            superuser.rollback();
        }
        for (String login : List.of(OWNER, RUNTIME)) {
            try (Connection connection = database.as(login)) {
                assertThat(refusal(connection, replica).getSQLState()).as(login).isEqualTo(NO_PRIVILEGE);
            }
        }
    }

    /**
     * The setting counts only as exactly {@code 'on'} in the current transaction (Erratum 1, E7): another value is
     * refused, a value that ended with its transaction (it then reads {@code ''}) is refused, and only {@code 'on'}
     * lets the owner through, which shows the refusals above come from the setting and not from something else.
     */
    @Test
    void theSettingOpensOnlyWithOnInTheSameTransaction() throws SQLException {
        try (Connection owner = database.as(OWNER)) {
            UUID row = insertAuditRow(owner, "SAMPLE_REGISTERED", "now()");
            execute(owner, "SET LOCAL labplatform.audit_purge = 'true'");
            assertThat(refusal(owner, "DELETE FROM audit_event WHERE id = ?", row)
                            .getMessage())
                    .contains(APPEND_ONLY);

            execute(owner, "SET LOCAL labplatform.audit_purge = 'on'");
            owner.commit();
            row = insertAuditRow(owner, "SAMPLE_REGISTERED", "now()");
            assertThat(one(owner, "SELECT current_setting('labplatform.audit_purge', true)"))
                    .as("a setting that ended with its transaction")
                    .isEmpty();
            assertThat(refusal(owner, "DELETE FROM audit_event WHERE id = ?", row)
                            .getMessage())
                    .contains(APPEND_ONLY);

            row = insertAuditRow(owner, "SAMPLE_REGISTERED", "now()");
            execute(owner, "SET LOCAL labplatform.audit_purge = 'on'");
            assertThat(update(owner, "DELETE FROM audit_event WHERE id = ?", row))
                    .isEqualTo(1);
            owner.rollback();
        }
    }

    @Test
    void aRoleWithDeleteThatIsNotTheOwnerIsRefusedEvenWithTheSetting() throws SQLException {
        try (Connection superuser = database.superuser()) {
            execute(superuser, "GRANT SELECT, INSERT, DELETE ON audit_event TO " + DELETER);
        }
        try (Connection deleter = database.as(DELETER)) {
            UUID row = insertAuditRow(deleter, "SAMPLE_REGISTERED", "now()");
            execute(deleter, "SET LOCAL labplatform.audit_purge = 'on'");
            SQLException refused = refusal(deleter, "DELETE FROM audit_event WHERE id = ?", row);
            assertThat(refused.getSQLState()).isEqualTo(RAISED);
            assertThat(refused.getMessage()).contains(APPEND_ONLY);
        } finally {
            try (Connection superuser = database.superuser()) {
                execute(superuser, "REVOKE SELECT, INSERT, DELETE ON audit_event FROM " + DELETER);
            }
        }
    }

    // ---- The purge function ----

    @Test
    void aCutoffInsideEitherFloorRaisesAndDeletesNothing() throws SQLException {
        try (Connection runtime = database.as(RUNTIME)) {
            UUID read = insertAuditRow(runtime, "SAMPLE_VIEWED", "now() - interval '3 years'");
            UUID other = insertAuditRow(runtime, "EXPORT_CREATED", "now() - interval '12 years'");
            long purgeRows = purgeRows(runtime);
            for (String[] call : List.of(
                    new String[] {"READ", "now() - interval '2 years' + interval '1 day'"},
                    new String[] {"OTHER", "now() - interval '10 years' + interval '1 day'"})) {
                Savepoint before = runtime.setSavepoint();
                UUID record = UUID.randomUUID();
                SQLException refused = catchThrowableOfType(
                        SQLException.class, () -> purge(runtime, call[0], call[1], record, UUID.randomUUID()));
                assertThat((Throwable) refused)
                        .as(call[0] + " inside its floor")
                        .isNotNull();
                assertThat(refused.getMessage()).contains(FLOOR);
                runtime.rollback(before);
                assertThat(exists(runtime, read)).isTrue();
                assertThat(exists(runtime, other)).isTrue();
                assertThat(exists(runtime, record)).isFalse();
                assertThat(purgeRows(runtime)).isEqualTo(purgeRows);
            }
            runtime.rollback();
        }
    }

    @Test
    void aReadPurgeDeletesOnlyOlderReadRowsAndRecordsItself() throws SQLException {
        try (Connection runtime = database.as(RUNTIME)) {
            UUID oldRead = insertAuditRow(runtime, "SAMPLE_VIEWED", "now() - interval '3 years'");
            UUID oldList = insertAuditRow(runtime, "RESULTS_LISTED", "now() - interval '5 years'");
            UUID youngRead = insertAuditRow(runtime, "RESULT_VIEWED", "now() - interval '1 year'");
            UUID oldOther = insertAuditRow(runtime, "EXPORT_CREATED", "now() - interval '3 years'");
            String cutoff = "now() - interval '2 years' - interval '1 day'";
            long expected = count(
                    runtime,
                    "SELECT count(*) FROM audit_event WHERE occurred_at < " + cutoff
                            + " AND action IN (SELECT action FROM audit_read_action)");
            long purgeRows = purgeRows(runtime);
            UUID record = UUID.randomUUID();
            UUID event = UUID.randomUUID();

            long deleted = purge(runtime, "READ", cutoff, record, event);

            assertThat(deleted).isEqualTo(expected).isGreaterThanOrEqualTo(2);
            assertThat(exists(runtime, oldRead)).isFalse();
            assertThat(exists(runtime, oldList)).isFalse();
            assertThat(exists(runtime, youngRead)).isTrue();
            assertThat(exists(runtime, oldOther)).isTrue();
            assertPurgeRecord(runtime, record, event, "READ", deleted);
            assertThat(purgeRows(runtime)).isEqualTo(purgeRows + 1);
            // The function switched its setting off before it returned (Erratum 1, E7).
            assertThat(one(runtime, "SELECT current_setting('labplatform.audit_purge', true)"))
                    .isEqualTo("off");
            runtime.rollback();
        }
    }

    @Test
    void anOtherPurgeDeletesOnlyOlderRowsOfEveryOtherAction() throws SQLException {
        try (Connection runtime = database.as(RUNTIME)) {
            UUID oldOther = insertAuditRow(runtime, "EXPORT_CREATED", "now() - interval '12 years'");
            UUID youngOther = insertAuditRow(runtime, "RESULT_RECORDED", "now() - interval '9 years'");
            UUID oldRead = insertAuditRow(runtime, "SAMPLE_VIEWED", "now() - interval '12 years'");
            String cutoff = "now() - interval '10 years' - interval '1 day'";
            long expected = count(
                    runtime,
                    "SELECT count(*) FROM audit_event WHERE occurred_at < " + cutoff
                            + " AND action NOT IN (SELECT action FROM audit_read_action)");
            UUID record = UUID.randomUUID();
            UUID event = UUID.randomUUID();

            long deleted = purge(runtime, "OTHER", cutoff, record, event);

            assertThat(deleted).isEqualTo(expected).isGreaterThanOrEqualTo(1);
            assertThat(exists(runtime, oldOther)).isFalse();
            assertThat(exists(runtime, youngOther)).isTrue();
            assertThat(exists(runtime, oldRead)).isTrue();
            assertPurgeRecord(runtime, record, event, "OTHER", deleted);
            runtime.rollback();
        }
    }

    /**
     * The purge record's {@code cutoff} is the same UTC text whatever the session's time zone (code review round 1,
     * suggestion 7): one instant, purged once with the session in UTC and once in America/Guyana.
     */
    @Test
    void thePurgeRecordsItsCutoffAsUtcTextWhateverTheSessionTimeZone() throws SQLException {
        try (Connection runtime = database.as(RUNTIME)) {
            List<String> cutoffs = new ArrayList<>();
            for (String zone : List.of("UTC", "America/Guyana")) {
                execute(runtime, "SET LOCAL TIME ZONE '" + zone + "'");
                UUID record = UUID.randomUUID();
                purge(runtime, "OTHER", "timestamptz '2010-01-02 03:04:05.678901+00'", record, UUID.randomUUID());
                cutoffs.add(JSON.readTree(one(runtime, "SELECT diff::text FROM audit_event WHERE id = ?", record))
                        .get("cutoff")
                        .asString());
            }
            assertThat(cutoffs).containsExactly("2010-01-02T03:04:05.678901Z", "2010-01-02T03:04:05.678901Z");
            runtime.rollback();
        }
    }

    @Test
    void theDeletionAndItsRecordRollBackTogether() throws SQLException {
        UUID oldRead;
        try (Connection runtime = database.as(RUNTIME)) {
            oldRead = insertAuditRow(runtime, "SAMPLE_LOOKED_UP", "now() - interval '4 years'");
            runtime.commit();
        }
        UUID record = UUID.randomUUID();
        try (Connection runtime = database.as(RUNTIME)) {
            long purgeRows = purgeRows(runtime);
            assertThat(purge(runtime, "READ", "now() - interval '3 years'", record, UUID.randomUUID()))
                    .isGreaterThanOrEqualTo(1);
            assertThat(exists(runtime, oldRead)).isFalse();
            assertThat(exists(runtime, record)).isTrue();
            runtime.rollback();

            assertThat(exists(runtime, oldRead)).as("the deleted row is back").isTrue();
            assertThat(exists(runtime, record))
                    .as("the purge's own row is gone")
                    .isFalse();
            assertThat(purgeRows(runtime)).isEqualTo(purgeRows);
            runtime.rollback();
        }
    }

    /**
     * A caller's temporary table named like one the function reads does not change which rows it deletes: the
     * function names every table with its schema and puts {@code pg_temp} last. The runtime account still holds
     * {@code TEMPORARY} here (left to {@code PUBLIC}), so the function is tested on its own; the temporary table is
     * readable by everyone, as an attacker would make it.
     */
    @Test
    void aTemporaryTableCannotStandInForTheReadActions() throws SQLException {
        try (Connection runtime = database.as(RUNTIME)) {
            UUID oldRead = insertAuditRow(runtime, "SAMPLE_VIEWED", "now() - interval '3 years'");
            UUID otherWithinItsFloor = insertAuditRow(runtime, "EXPORT_CREATED", "now() - interval '3 years'");
            execute(runtime, "CREATE TEMPORARY TABLE audit_read_action (action text)");
            execute(runtime, "INSERT INTO pg_temp.audit_read_action VALUES ('SAMPLE_VIEWED'), ('EXPORT_CREATED')");
            execute(runtime, "GRANT SELECT ON pg_temp.audit_read_action TO PUBLIC");

            purge(
                    runtime,
                    "READ",
                    "now() - interval '2 years' - interval '1 day'",
                    UUID.randomUUID(),
                    UUID.randomUUID());

            assertThat(exists(runtime, oldRead)).isFalse();
            assertThat(exists(runtime, otherWithinItsFloor))
                    .as("an OTHER row younger than 10 years, listed only in the temporary table")
                    .isTrue();
            runtime.rollback();
        }
    }

    // ---- One account (app_role empty) ----

    /**
     * With {@code app_role} empty the migration runs on one account (the container's superuser, as in {@code dev},
     * {@code demo} and CI), grants nothing, and the trigger still refuses that account's {@code UPDATE}.
     */
    @Test
    void withOneAccountTheMigrationGrantsNothingAndTheTriggerStillRefuses() throws SQLException {
        try (Connection superuser = database.superuser()) {
            execute(superuser, "CREATE DATABASE one_account");
        }
        AppendOnlyAuditDatabase.migrate(
                database.url("one_account"), database.superuserName(), database.superuserPassword(), "");
        try (Connection single = database.superuser("one_account")) {
            assertThat(one(
                            single,
                            "SELECT relowner::regrole::text FROM pg_class WHERE oid = 'public.audit_event'::regclass"))
                    .isEqualTo(database.superuserName());
            assertThat(privileges(single, RUNTIME_GROUP, "audit_event")).isEmpty();
            assertThat(privileges(single, RUNTIME_GROUP, "department")).isEmpty();
            assertThat(one(
                            single,
                            "SELECT has_function_privilege(?, 'public.labplatform_audit_purge(text, timestamptz, uuid,"
                                    + " uuid)', 'EXECUTE')",
                            RUNTIME_GROUP))
                    .isEqualTo("f");

            single.setAutoCommit(false);
            UUID row = insertAuditRow(single, "SAMPLE_REGISTERED", "now()");
            SQLException refused =
                    refusal(single, "UPDATE audit_event SET action = 'EXPORT_CREATED' WHERE id = ?", row);
            assertThat(refused.getSQLState()).isEqualTo(RAISED);
            assertThat(refused.getMessage()).contains(APPEND_ONLY);
        }
    }

    // ---- helpers ----

    /**
     * Every column of {@code audit_event} in the catalogue, ready for SQL, with its type; no system column and no
     * dropped one.
     */
    private static Map<String, String> auditEventColumns(Connection connection) throws SQLException {
        Map<String, String> columns = new LinkedHashMap<>();
        try (Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT quote_ident(attname), format_type(atttypid, NULL)"
                        + " FROM pg_attribute"
                        + " WHERE attrelid = 'public.audit_event'::regclass AND attnum > 0 AND NOT attisdropped"
                        + " ORDER BY attnum")) {
            while (rows.next()) {
                columns.put(rows.getString(1), rows.getString(2));
            }
        }
        return columns;
    }

    /**
     * An SQL value of the column's type that differs from the row's, also where the row has NULL. Chosen by the type, so
     * that a later column is tried too; one of a type not listed here fails the case until its line is added. The guard
     * refuses before a foreign key is looked at, and a foreign key's error has another SQLSTATE than the guard's.
     */
    private static String anotherValue(String column, String type) {
        return switch (type) {
            case "uuid" -> "gen_random_uuid()";
            case "text" -> "coalesce(" + column + ", '') || 'X'";
            case "timestamp with time zone" -> "coalesce(" + column + ", now()) + interval '1 day'";
            case "jsonb" -> "coalesce(" + column + ", '{}') || '{\"changed\": true}'";
            default ->
                throw new AssertionError("audit_event." + column + " has the type " + type
                        + ", for which this case knows no other value: add one to anotherValue");
        };
    }

    /**
     * An audit row as the application writes them for a read: an actor, an entity, a department and a diff. The actor is a
     * made-up role login inserted in the same transaction, which the caller rolls back; its hash belongs to no password.
     */
    private static UUID insertRealisticAuditRow(Connection connection, String occurredAt) throws SQLException {
        UUID actor = UUID.randomUUID();
        update(
                connection,
                "INSERT INTO app_user (id, username, password_hash, display_name, enabled, created_at)"
                        + " VALUES (?, 'serology.entry', '$2a$10$' || repeat('x', 53), 'Serology data entry', false, now())",
                actor);
        UUID id = UUID.randomUUID();
        update(
                connection,
                "INSERT INTO audit_event (id, event_id, occurred_at, actor_id, action, entity_type, entity_id,"
                        + " department_id, diff) VALUES (?, ?, " + occurredAt + ", ?, 'SAMPLE_VIEWED', 'SAMPLE', ?,"
                        + " (SELECT d.id FROM department d WHERE d.code = 'serology'), '{\"source\": \"made-up\"}')",
                id,
                UUID.randomUUID(),
                actor,
                UUID.randomUUID());
        assertThat(count(
                        connection,
                        "SELECT count(*) FROM audit_event WHERE id = ? AND actor_id IS NOT NULL"
                                + " AND entity_id IS NOT NULL AND department_id IS NOT NULL",
                        id))
                .as("the realistic row, with its department found")
                .isEqualTo(1);
        return id;
    }

    /** The table privileges {@code role} holds on {@code table}, in a fixed order. */
    private static List<String> privileges(Connection connection, String role, String table) throws SQLException {
        List<String> held = new ArrayList<>();
        for (String privilege :
                List.of("SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE", "REFERENCES", "TRIGGER", "MAINTAIN")) {
            if ("t"
                    .equals(one(
                            connection, "SELECT has_table_privilege(?, ?, ?)", role, "public." + table, privilege))) {
                held.add(privilege);
            }
        }
        return held;
    }

    private static long purgeRows(Connection connection) throws SQLException {
        return count(connection, "SELECT count(*) FROM audit_event WHERE action = 'AUDIT_PURGED'");
    }

    private static void assertPurgeRecord(Connection connection, UUID record, UUID event, String category, long rows)
            throws SQLException {
        assertThat(one(
                        connection,
                        "SELECT concat_ws('|', event_id, action, entity_type, coalesce(actor_id::text, 'none'),"
                                + " coalesce(entity_id::text, 'none'), coalesce(department_id::text, 'none'))"
                                + " FROM audit_event WHERE id = ?",
                        record))
                .isEqualTo(event + "|AUDIT_PURGED|AUDIT_LOG|none|none|none");
        JsonNode diff = JSON.readTree(one(connection, "SELECT diff::text FROM audit_event WHERE id = ?", record));
        assertThat(diff.propertyNames()).containsExactlyInAnyOrder("category", "cutoff", "rows", "source");
        assertThat(diff.get("category").asString()).isEqualTo(category);
        assertThat(diff.get("rows").asLong()).isEqualTo(rows);
        assertThat(diff.get("source").asString()).isEqualTo("audit-purge");
        assertThat(diff.get("cutoff").isString()).isTrue();
        assertThat(diff.get("cutoff").asString())
                .as("the cutoff as UTC text")
                .matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{6}Z");
    }
}
