package gy.gov.moh.nphrl.labplatform.audit.internal;

import static gy.gov.moh.nphrl.labplatform.audit.internal.AppendOnlyAuditDatabase.NO_PRIVILEGE;
import static gy.gov.moh.nphrl.labplatform.audit.internal.AppendOnlyAuditDatabase.OWNER;
import static gy.gov.moh.nphrl.labplatform.audit.internal.AppendOnlyAuditDatabase.RAISED;
import static gy.gov.moh.nphrl.labplatform.audit.internal.AppendOnlyAuditDatabase.RUNTIME;
import static gy.gov.moh.nphrl.labplatform.audit.internal.AppendOnlyAuditDatabase.execute;
import static gy.gov.moh.nphrl.labplatform.audit.internal.AppendOnlyAuditDatabase.exists;
import static gy.gov.moh.nphrl.labplatform.audit.internal.AppendOnlyAuditDatabase.insertAuditRow;
import static gy.gov.moh.nphrl.labplatform.audit.internal.AppendOnlyAuditDatabase.purge;
import static gy.gov.moh.nphrl.labplatform.audit.internal.AppendOnlyAuditDatabase.refusal;
import static gy.gov.moh.nphrl.labplatform.audit.internal.AppendOnlyAuditDatabase.update;
import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The purge function's two categories and the table that decides them, {@code audit_read_action} (main-application
 * plan M4.2; section 5d, part (d)). On a container of its own ({@link AppendOnlyAuditDatabase}). Every case works in
 * transactions it rolls back. {@code AuditCategoryTest} (M4.5) later ties the table to {@code AuditCategory}; this
 * class reads the table by SQL only.
 */
class AuditPurgeCategoriesIT {

    /** The four read actions of section 5d, part (a), which the migration lists. */
    private static final List<String> READ_ACTIONS =
            List.of("SAMPLE_VIEWED", "SAMPLE_LOOKED_UP", "RESULTS_LISTED", "RESULT_VIEWED");

    private static final String OLD = "now() - interval '12 years'";
    private static final String CUTOFF = "now() - interval '11 years'";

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

    @Test
    void theMigrationListsExactlyTheFourReadActions() throws SQLException {
        try (Connection runtime = database.as(RUNTIME);
                Statement statement = runtime.createStatement();
                ResultSet rows = statement.executeQuery("SELECT action FROM audit_read_action ORDER BY action")) {
            List<String> actions = new ArrayList<>();
            while (rows.next()) {
                actions.add(rows.getString(1));
            }
            assertThat(actions).containsExactlyInAnyOrderElementsOf(READ_ACTIONS);
            runtime.rollback();
        }
    }

    @Test
    void readDeletesEveryReadActionAndNoOther() throws SQLException {
        try (Connection runtime = database.as(RUNTIME)) {
            Map<String, UUID> rows = oldRowOfEveryAction(runtime);
            purge(runtime, "READ", CUTOFF, UUID.randomUUID(), UUID.randomUUID());
            for (Map.Entry<String, UUID> row : rows.entrySet()) {
                assertThat(exists(runtime, row.getValue()))
                        .as(row.getKey() + " kept")
                        .isEqualTo(!READ_ACTIONS.contains(row.getKey()));
            }
            runtime.rollback();
        }
    }

    @Test
    void otherDeletesEveryOtherActionAndNoRead() throws SQLException {
        try (Connection runtime = database.as(RUNTIME)) {
            Map<String, UUID> rows = oldRowOfEveryAction(runtime);
            purge(runtime, "OTHER", CUTOFF, UUID.randomUUID(), UUID.randomUUID());
            for (Map.Entry<String, UUID> row : rows.entrySet()) {
                assertThat(exists(runtime, row.getValue()))
                        .as(row.getKey() + " kept")
                        .isEqualTo(READ_ACTIONS.contains(row.getKey()));
            }
            runtime.rollback();
        }
    }

    @Test
    void anActionTheOwnerAddsMovesToRead() throws SQLException {
        try (Connection owner = database.as(OWNER)) {
            UUID export = insertAuditRow(owner, "EXPORT_CREATED", OLD);
            UUID entry = insertAuditRow(owner, "RESULT_RECORDED", OLD);
            assertThat(update(owner, "INSERT INTO audit_read_action (action) VALUES ('EXPORT_CREATED')"))
                    .isEqualTo(1);

            purge(owner, "READ", CUTOFF, UUID.randomUUID(), UUID.randomUUID());

            assertThat(exists(owner, export))
                    .as("EXPORT_CREATED, now a read action")
                    .isFalse();
            assertThat(exists(owner, entry)).as("RESULT_RECORDED, still OTHER").isTrue();
            owner.rollback();
        }
    }

    @Test
    void theRuntimeAccountCannotChangeTheReadActions() throws SQLException {
        try (Connection runtime = database.as(RUNTIME)) {
            for (String change : List.of(
                    "INSERT INTO audit_read_action (action) VALUES ('EXPORT_CREATED')",
                    "UPDATE audit_read_action SET action = 'EXPORT_CREATED' WHERE action = 'SAMPLE_VIEWED'",
                    "DELETE FROM audit_read_action WHERE action = 'SAMPLE_VIEWED'",
                    "TRUNCATE audit_read_action")) {
                assertThat(refusal(runtime, change).getSQLState()).as(change).isEqualTo(NO_PRIVILEGE);
            }
        }
    }

    @Test
    void theOwnerCannotUpdateDeleteOrTruncateTheReadActionsEvenWithThePurgeSetting() throws SQLException {
        try (Connection owner = database.as(OWNER)) {
            for (String change : List.of(
                    "UPDATE audit_read_action SET action = 'EXPORT_CREATED' WHERE action = 'SAMPLE_VIEWED'",
                    "DELETE FROM audit_read_action WHERE action = 'SAMPLE_VIEWED'",
                    "TRUNCATE audit_read_action")) {
                for (boolean purgeSetting : List.of(false, true)) {
                    if (purgeSetting) {
                        // The audit log's setting does not open the read actions: theirs is another one.
                        execute(owner, "SET LOCAL labplatform.audit_purge = 'on'");
                    }
                    SQLException refused = refusal(owner, change);
                    assertThat(refused.getSQLState()).as(change).isEqualTo(RAISED);
                    assertThat(refused.getMessage()).as(change).contains("audit_read_action is append-only");
                }
            }
        }
    }

    /**
     * One audit row 12 years old for every action the application knows and every read action, by action: exactly one
     * row each, so every row inserted is a row checked. The read actions are in {@link AuditAction} since M4.5 (unit
     * M4-C1b), so the second loop adds only a read action the enum does not hold (register item 123).
     */
    private static Map<String, UUID> oldRowOfEveryAction(Connection connection) throws SQLException {
        Map<String, UUID> rows = new LinkedHashMap<>();
        for (AuditAction action : AuditAction.values()) {
            rows.put(action.name(), insertAuditRow(connection, action.name(), OLD));
        }
        for (String action : READ_ACTIONS) {
            if (!rows.containsKey(action)) {
                rows.put(action, insertAuditRow(connection, action, OLD));
            }
        }
        assertThat(countOld(connection))
                .as("one old row per action, each checked")
                .isEqualTo(rows.size());
        return rows;
    }

    /** The audit rows older than the purges' cutoff: in this class's transactions, only those inserted above. */
    private static int countOld(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet count =
                        statement.executeQuery("SELECT count(*) FROM audit_event WHERE occurred_at < " + CUTOFF)) {
            count.next();
            return count.getInt(1);
        }
    }
}
