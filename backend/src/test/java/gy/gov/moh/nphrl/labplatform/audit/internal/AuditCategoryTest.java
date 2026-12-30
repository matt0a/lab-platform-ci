package gy.gov.moh.nphrl.labplatform.audit.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * {@link AuditCategory} (main-application plan, section 5d; step M4.5, moved here from M4.17): every
 * {@link AuditAction} is in exactly one category, and the {@link AuditCategory#READ} category is exactly the rows of
 * {@code audit_read_action}, read from a database migrated by every migration of the build (the purge function deletes
 * those actions' rows under the shorter floor). From M4.5 on, a step on any track that adds an action places it in a
 * category in the same commit, and a read action also its row, or this test fails.
 *
 * <p>The database is {@link AppendOnlyAuditDatabase}'s (a container of this class's own, migrated by hand as the owner,
 * M4.2), read as the runtime account, which may select from the table.
 */
class AuditCategoryTest {

    private static AppendOnlyAuditDatabase database;

    @BeforeAll
    static void migrate() throws SQLException {
        database = AppendOnlyAuditDatabase.start();
    }

    @AfterAll
    static void stop() {
        if (database != null) {
            database.close();
        }
    }

    @Test
    void everyActionIsInExactlyOneCategory() {
        Map<AuditAction, List<AuditCategory>> placed = new EnumMap<>(AuditAction.class);
        for (AuditCategory category : AuditCategory.values()) {
            for (AuditAction action : category.actions()) {
                placed.computeIfAbsent(action, unused -> new ArrayList<>()).add(category);
            }
        }

        assertThat(placed.keySet()).as("actions in a category").containsExactlyInAnyOrder(AuditAction.values());
        assertThat(placed)
                .as("actions in more than one category")
                .allSatisfy((action, categories) -> assertThat(categories).hasSize(1));
        for (AuditAction action : AuditAction.values()) {
            assertThat(AuditCategory.of(action)).isEqualTo(placed.get(action).get(0));
        }
    }

    @Test
    void theReadCategoryIsExactlyTheReadActionsOfTheDatabase() throws SQLException {
        Set<String> rows = new TreeSet<>();
        try (Connection runtime = database.as(AppendOnlyAuditDatabase.RUNTIME);
                Statement statement = runtime.createStatement();
                ResultSet result = statement.executeQuery("SELECT action FROM audit_read_action")) {
            while (result.next()) {
                rows.add(result.getString(1));
            }
            runtime.rollback();
        }
        Set<String> read = new TreeSet<>();
        AuditCategory.READ.actions().forEach(action -> read.add(action.name()));

        assertThat(rows).as("rows of audit_read_action").isNotEmpty();
        assertThat(read).as("AuditCategory.READ").isEqualTo(rows);
    }

    /**
     * Today's actions in their categories (at least these: later steps of other tracks add theirs, which the two tests
     * above then hold to one category and to the table).
     */
    @Test
    void todaysActionsAreInTheirCategories() {
        assertThat(AuditCategory.READ.actions())
                .contains(
                        AuditAction.SAMPLE_VIEWED,
                        AuditAction.SAMPLE_LOOKED_UP,
                        AuditAction.RESULTS_LISTED,
                        AuditAction.RESULT_VIEWED);
        assertThat(AuditCategory.EXPORT.actions()).contains(AuditAction.EXPORT_CREATED);
        // M4.16a: the retention purges; stage 6, M6.1: the reference releases loaded at start-up.
        assertThat(AuditCategory.SYSTEM.actions())
                .contains(AuditAction.AUDIT_PURGED, AuditAction.RETENTION_PURGED, AuditAction.REFERENCE_RELEASE_LOADED);
        assertThat(AuditCategory.CHANGE.actions())
                .contains(
                        AuditAction.SAMPLE_REGISTERED,
                        AuditAction.RESULT_RECORDED,
                        AuditAction.QC_MEASUREMENT_RECORDED,
                        AuditAction.QC_RUN_REJECT_RULES_ADDED,
                        AuditAction.QC_RUN_REOPENED,
                        AuditAction.QC_RUN_REJECTION_CLEARED,
                        AuditAction.QC_CORRECTIVE_ACTION_RECORDED,
                        AuditAction.NOTIFICATION_ACKNOWLEDGED,
                        // Main-application plan 5c (j), S5.10h.
                        AuditAction.IMPORT_BATCH_STAGED);
        // Main-application plan M3.10: the session store's start and end (the reaper's end included); M3.11b: a refused
        // sign-in of a known account.
        assertThat(AuditCategory.ACCESS.actions())
                .containsExactlyInAnyOrder(AuditAction.SIGNED_IN, AuditAction.SIGNED_OUT, AuditAction.SIGN_IN_REFUSED);
        assertThat(AuditCategory.of(AuditAction.SIGN_IN_REFUSED)).isEqualTo(AuditCategory.ACCESS);
        assertThat(AuditCategory.of(AuditAction.SIGNED_OUT)).isEqualTo(AuditCategory.ACCESS);
        // ADMINISTRATION exists for stage M3's later actions and is empty until they arrive; the two tests above hold
        // with an empty category.
        assertThat(Arrays.stream(AuditCategory.values()).map(Enum::name))
                .containsExactly("CHANGE", "READ", "EXPORT", "SYSTEM", "ACCESS", "ADMINISTRATION");
    }

    @Test
    void aCategorysActionsCannotBeChanged() {
        assertThatThrownBy(() -> AuditCategory.EXPORT.actions().add(AuditAction.AUDIT_PURGED))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
