package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.config.internal.TestReferenceReleases;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The helpers that keep the database shared by every {@link MetricsApiSupport} class clean (S3.6 polish, review of the
 * S3.7 early case): {@link #runThenCleanUp} removes a test's rows in one transaction and reports the first failure, and
 * {@link SharedReferenceRows} fails a class that changes a reference row it found. The changes below are made inside a
 * transaction that is rolled back, so this class leaves the shared database as it found it.
 */
class SharedDatabaseHygieneIT extends MetricsApiSupport {

    private static final UUID MICRO = SeededDepartments.MICRO_ID;

    @Autowired
    private PlatformTransactionManager transactionManager;

    // ---- the reference-row guard ----

    @Test
    void theGuardPassesWhenNothingChangedAndWhenAFixtureOnlyAddsItsOwnRows() {
        SharedReferenceRows.Snapshot before = SharedReferenceRows.take(jdbc);

        SharedReferenceRows.assertUnchanged(
                "SharedDatabaseHygieneIT", before, SharedReferenceRows.fingerprints(jdbc, before));
        Map<String, String> afterAdditions = afterRolledBack(before, () -> {
            SqlFixtures fixtures = new SqlFixtures(jdbc);
            UUID test = fixtures.numericTest(SeededDepartments.HAEM_CHEM_ID, "guard" + System.nanoTime(), "mmol/L");
            fixtures.formSchema(SeededDepartments.HAEM_CHEM_ID, test, 1);
            fixtures.formSchema(SeededDepartments.HAEM_CHEM_ID, test, 2);
            jdbc.sql("""
                            INSERT INTO facility (id, code, name, region, active)
                            VALUES (:id, 'GUARDTEST', 'Guard fixture facility (test only)', 4, true)
                            """).param("id", UUID.randomUUID()).update();
        });

        SharedReferenceRows.assertUnchanged("SharedDatabaseHygieneIT", before, afterAdditions);
    }

    @Test
    void aLaterFormVersionOfAnExistingTestFailsTheClassNamingItAndTheTableOnly() {
        SharedReferenceRows.Snapshot before = SharedReferenceRows.take(jdbc);
        UUID culture = testId(MICRO, "culture");

        Map<String, String> after = afterRolledBack(
                before, () -> new SqlFixtures(jdbc).formSchema(MICRO, culture, newestVersion(culture) + 1));

        assertGuardFails(before, after, "form_schema", culture.toString());
    }

    @Test
    void aFacilityLeftInactiveFailsTheClass() {
        SharedReferenceRows.Snapshot before = SharedReferenceRows.take(jdbc);

        Map<String, String> after = afterRolledBack(
                before,
                () -> jdbc.sql("UPDATE facility SET active = false WHERE code = 'GPH'")
                        .update());

        assertGuardFails(before, after, "facility", "GPH");
    }

    @Test
    void anEditedTestOrAnEditedAntibioticOrARemovedDepartmentFailsTheClass() {
        SharedReferenceRows.Snapshot before = SharedReferenceRows.take(jdbc);
        UUID glucose = testId(SeededDepartments.HAEM_CHEM_ID, "glucose");

        assertGuardFails(
                before,
                afterRolledBack(
                        before,
                        () -> jdbc.sql("UPDATE test_definition SET current_form_schema_id = NULL WHERE id = :id")
                                .param("id", glucose)
                                .update()),
                "test_definition",
                glucose.toString());
        String antibiotic =
                jdbc.sql("SELECT min(code) FROM antibiotic").query(String.class).single();
        assertGuardFails(
                before,
                afterRolledBack(
                        before,
                        () -> jdbc.sql("UPDATE antibiotic SET active = NOT active WHERE code = :code")
                                .param("code", antibiotic)
                                .update()),
                "antibiotic",
                antibiotic);
        // A department that existed before the class and is gone after it (a spare one: the seeded ones have rows).
        afterRolledBack(before, () -> {
            UUID spare = UUID.randomUUID();
            jdbc.sql("""
                            INSERT INTO department (id, code, name, sensitivity, restricted, sealed, identified_view)
                            VALUES (:id, 'guard-spare', 'Guard fixture department (test only)', 'STANDARD', false,
                                    false, false)
                            """).param("id", spare).update();
            SharedReferenceRows.Snapshot withSpare = SharedReferenceRows.take(jdbc);
            jdbc.sql("DELETE FROM department WHERE id = :id").param("id", spare).update();
            assertGuardFails(withSpare, SharedReferenceRows.fingerprints(jdbc, withSpare), "department", "guard-spare");
        });
    }

    /**
     * Stage 6, M6.4 (search S9): a changed organism group, organism or resistance marker, a stable row
     * whose {@code release_id} moved, and a membership row of a markers release that is gone each fail the class,
     * naming the table only (the four tables migration R4 adds). Each change is rolled back.
     */
    @Test
    void aChangedOrganismGroupOrganismMarkerOrEligibilityFailsTheClass() {
        SharedReferenceRows.Snapshot before = SharedReferenceRows.take(jdbc);

        assertGuardFails(
                before,
                afterRolledBack(
                        before,
                        () -> jdbc.sql("UPDATE organism_group SET active = NOT active WHERE code = 'S_AUREUS'")
                                .update()),
                "organism_group",
                "S_AUREUS");
        assertGuardFails(
                before,
                afterRolledBack(
                        before,
                        () -> jdbc.sql("UPDATE organism SET group_code = 'OTHER' WHERE code = 'MORGANELLA_MORGANII'")
                                .update()),
                "organism",
                "MORGANELLA_MORGANII");
        assertGuardFails(
                before,
                afterRolledBack(
                        before,
                        () -> jdbc.sql("UPDATE organism SET release_id = NULL WHERE code = 'MORGANELLA_MORGANII'")
                                .update()),
                "organism",
                "MORGANELLA_MORGANII");
        assertGuardFails(
                before,
                afterRolledBack(
                        before,
                        () -> jdbc.sql("UPDATE resistance_marker SET standard_name = 'Test standard name (test only)'"
                                        + " WHERE code = 'VRE'")
                                .update()),
                "resistance_marker",
                "VRE");
        assertGuardFails(
                before,
                afterRolledBack(
                        before,
                        () -> jdbc.sql("DELETE FROM resistance_marker_group WHERE marker_code = 'VRE'")
                                .update()),
                "resistance_marker_group",
                "VRE");
    }

    /**
     * Stage 6, M6.2: an antibiotic whose {@code release_id} or {@code display_order} moved fails the class, though its
     * name, group and flag are unchanged (the two columns migration R2 adds).
     */
    @Test
    void anAntibioticWhoseReleaseIdOrOrderMovedFailsTheClass() {
        SharedReferenceRows.Snapshot before = SharedReferenceRows.take(jdbc);
        String antibiotic =
                jdbc.sql("SELECT min(code) FROM antibiotic").query(String.class).single();

        assertGuardFails(
                before,
                afterRolledBack(
                        before,
                        () -> jdbc.sql("UPDATE antibiotic SET release_id = NULL WHERE code = :code")
                                .param("code", antibiotic)
                                .update()),
                "antibiotic",
                antibiotic);
        assertGuardFails(
                before,
                afterRolledBack(
                        before,
                        () -> jdbc.sql("UPDATE antibiotic SET display_order = display_order + 100 WHERE code = :code")
                                .param("code", antibiotic)
                                .update()),
                "antibiotic",
                antibiotic);
    }

    /**
     * Stage 6, M6.3: a facility whose {@code release_id} or {@code kind} moved fails the class, though its name, region
     * and flag are unchanged (the two columns migration R3 adds).
     */
    @Test
    void aFacilityWhoseReleaseIdOrKindMovedFailsTheClass() {
        SharedReferenceRows.Snapshot before = SharedReferenceRows.take(jdbc);

        assertGuardFails(
                before,
                afterRolledBack(
                        before,
                        () -> jdbc.sql("UPDATE facility SET release_id = NULL WHERE code = 'GPH'")
                                .update()),
                "facility",
                "GPH");
        assertGuardFails(
                before,
                afterRolledBack(
                        before,
                        () -> jdbc.sql("UPDATE facility SET kind = 'HOSPITAL' WHERE code = 'GPH'")
                                .update()),
                "facility",
                "GPH");
    }

    /**
     * Main-application plan, stage 6, M6.1: the guard's database holds exactly one stored release per (kind, number) of
     * the shipped tree, as the loader's own reader lists them from {@code classpath:config/}. Relative to the tree, so
     * no later step that ships a release changes this case. In M6.1 both sides are empty (no shipped file is of a kind
     * read as releases yet); from M6.2 they are not.
     */
    @Test
    void theStoredReleasesAreExactlyTheShippedTreesReleases() {
        assertThat(jdbc.sql("SELECT kind || '/' || release FROM reference_release")
                        .query(String.class)
                        .list())
                .doesNotHaveDuplicates()
                .containsExactlyInAnyOrderElementsOf(TestReferenceReleases.shipped());
    }

    /**
     * M6.1: a stored release that is gone after the class fails it, naming the table only. The release is written in a
     * transaction that is rolled back, so it is "removed" without a DELETE: the runtime account has none on this class B
     * table once stage 4's M4.3 puts the shared database on two accounts.
     */
    @Test
    void aStoredReleaseGoneAfterTheClassFailsIt() {
        AtomicReference<SharedReferenceRows.Snapshot> withRelease = new AtomicReference<>();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            status.setRollbackOnly();
            jdbc.sql("""
                            INSERT INTO reference_release (id, kind, release, checksum, content, approved_by_role,
                                                           approved_on, confirmed, loaded_at)
                            VALUES (:id, 'CODE_MAPS', 2000001, :checksum, '{}'::jsonb, 'BIOINFORMATICS_OFFICER',
                                    DATE '2026-12-21', false, now())
                            """)
                    .param("id", UUID.randomUUID())
                    .param("checksum", "0".repeat(64))
                    .update();
            withRelease.set(SharedReferenceRows.take(jdbc));
        });

        assertGuardFails(
                withRelease.get(),
                SharedReferenceRows.fingerprints(jdbc, withRelease.get()),
                "reference_release",
                "CODE_MAPS");
    }

    /**
     * Stage 6, M6.6: a screening test, an expert phenotype or a confidence level that existed before the class and is
     * gone after it, or whose content changed, fails the class, naming the table only (the three stable tables of
     * migration R6). The shared database holds none of them (no screening-tests file ships, the shipped vocabulary is
     * empty), so each row is inserted inside a rolled-back transaction and the snapshot taken there: "gone" is the row
     * after the rollback; "changed" is one content column updated inside the same transaction.
     */
    @Test
    void aScreeningTestOrAnExpertWordingGoneOrChangedAfterTheClassFailsIt() {
        for (String[] table : List.of(
                new String[] {
                    "screen_test",
                    "INSERT INTO screen_test (code, name, result_kind, display_order, active)"
                            + " VALUES ('TEST_SCREEN_G', 'Guard fixture screen (test only)', 'POS_NEG', 0, true)",
                    "UPDATE screen_test SET display_order = 1 WHERE code = 'TEST_SCREEN_G'"
                },
                new String[] {
                    "expert_phenotype",
                    "INSERT INTO expert_phenotype (code, label, antibiotic_class_label, active) VALUES"
                            + " ('TEST_PHENOTYPE_G', 'Guard fixture wording (test only)',"
                            + " 'Test class label (test only)', true)",
                    "UPDATE expert_phenotype SET relates_to_marker = 'ESBL' WHERE code = 'TEST_PHENOTYPE_G'"
                },
                new String[] {
                    "expert_confidence",
                    "INSERT INTO expert_confidence (code, label, display_order, active)"
                            + " VALUES ('TEST_CONFIDENCE_G', 'Guard fixture level (test only)', 0, true)",
                    "UPDATE expert_confidence SET active = false WHERE code = 'TEST_CONFIDENCE_G'"
                })) {
            AtomicReference<SharedReferenceRows.Snapshot> withRow = new AtomicReference<>();
            AtomicReference<Map<String, String>> changed = new AtomicReference<>();
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                status.setRollbackOnly();
                jdbc.sql(table[1]).update();
                withRow.set(SharedReferenceRows.take(jdbc));
                jdbc.sql(table[2]).update();
                changed.set(SharedReferenceRows.fingerprints(jdbc, withRow.get()));
            });

            assertGuardFails(withRow.get(), changed.get(), table[0], "Guard fixture");
            assertGuardFails(
                    withRow.get(), SharedReferenceRows.fingerprints(jdbc, withRow.get()), table[0], "Guard fixture");
        }
    }

    /**
     * Stage 6, M6.7: a card, or a card's group, entry or exclusion, that existed before the class and is gone after it,
     * or a card whose content changed, fails the class, naming the table only (the four tables of migration R7). No card
     * release ships, so the rows are made inside one rolled-back transaction: a test-only cards release row (the
     * memberships' {@code release_id} is NOT NULL and keyed), a card and one row of each membership table; the snapshot
     * is taken with all of them. Inside the same transaction each membership row is then deleted in turn, against the
     * guard's table order (exclusion, entry, group), so after each delete the first differing table is the one just
     * changed; then the card's name is changed, then the card deleted (the card comes first in the guard's order). After
     * the rollback the release row is gone too, and it is the first differing table.
     */
    @Test
    void aCardOrACardsMembershipRowGoneOrChangedAfterTheClassFailsIt() {
        AtomicReference<SharedReferenceRows.Snapshot> withCard = new AtomicReference<>();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            status.setRollbackOnly();
            UUID release = UUID.randomUUID();
            jdbc.sql("""
                            INSERT INTO reference_release (id, kind, release, checksum, content, approved_by_role,
                                                           approved_on, confirmed, loaded_at)
                            VALUES (:id, 'CARDS', 2000001, :checksum, '{}'::jsonb, 'BIOINFORMATICS_OFFICER',
                                    DATE '2026-12-21', false, now())
                            """).param("id", release).param("checksum", "0".repeat(64)).update();
            jdbc.sql("INSERT INTO ast_card (code, name, display_order, active)"
                            + " VALUES ('TEST_CARD_G', 'Guard fixture card (test only)', 0, true)")
                    .update();
            jdbc.sql("INSERT INTO ast_card_group (id, release_id, card_code, group_code)"
                            + " VALUES (:id, :release, 'TEST_CARD_G', 'TEST_GROUP_G')")
                    .param("id", UUID.randomUUID())
                    .param("release", release)
                    .update();
            jdbc.sql("INSERT INTO ast_card_entry (id, release_id, card_code, position, entry_kind, antibiotic_code)"
                            + " VALUES (:id, :release, 'TEST_CARD_G', 1, 'ANTIBIOTIC', 'TEST_DRUG_G')")
                    .param("id", UUID.randomUUID())
                    .param("release", release)
                    .update();
            jdbc.sql("INSERT INTO ast_card_exclusion (id, release_id, card_code, antibiotic_code, organism_code)"
                            + " VALUES (:id, :release, 'TEST_CARD_G', 'TEST_DRUG_G', 'TEST_ORGANISM_G')")
                    .param("id", UUID.randomUUID())
                    .param("release", release)
                    .update();
            SharedReferenceRows.Snapshot snapshot = SharedReferenceRows.take(jdbc);
            withCard.set(snapshot);
            for (String table : List.of("ast_card_exclusion", "ast_card_entry", "ast_card_group")) {
                jdbc.sql("DELETE FROM " + table + " WHERE card_code = 'TEST_CARD_G'")
                        .update();
                assertGuardFails(snapshot, SharedReferenceRows.fingerprints(jdbc, snapshot), table, "Guard fixture");
            }
            jdbc.sql("UPDATE ast_card SET name = 'Guard fixture card, renamed (test only)' WHERE code = 'TEST_CARD_G'")
                    .update();
            assertGuardFails(snapshot, SharedReferenceRows.fingerprints(jdbc, snapshot), "ast_card", "Guard fixture");
            jdbc.sql("DELETE FROM ast_card WHERE code = 'TEST_CARD_G'").update();
            assertGuardFails(snapshot, SharedReferenceRows.fingerprints(jdbc, snapshot), "ast_card", "Guard fixture");
        });

        assertGuardFails(
                withCard.get(),
                SharedReferenceRows.fingerprints(jdbc, withCard.get()),
                "reference_release",
                "Guard fixture");
    }

    /**
     * Stage 6, M6.8: a code-map row that existed before the class and is gone or changed after it fails the class,
     * naming the table only (migration R8). Inside one rolled-back transaction a test-only code-map release row (a
     * number far above the shipped release 1, decision D347, whose rows stay untouched) and one map row are made and the
     * snapshot taken; the row's platform code is changed, then
     * the row deleted, each failing the guard on {@code reference_code_map}. After the rollback the release row is gone
     * too, and it is the first differing table.
     */
    @Test
    void aCodeMapRowGoneOrChangedAfterTheClassFailsIt() {
        AtomicReference<SharedReferenceRows.Snapshot> withMap = new AtomicReference<>();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            status.setRollbackOnly();
            UUID release = UUID.randomUUID();
            jdbc.sql("""
                            INSERT INTO reference_release (id, kind, release, checksum, content, approved_by_role,
                                                           approved_on, confirmed, loaded_at)
                            VALUES (:id, 'CODE_MAPS', 2000001, :checksum, '{}'::jsonb, 'BIOINFORMATICS_OFFICER',
                                    DATE '2026-12-25', false, now())
                            """).param("id", release).param("checksum", "0".repeat(64)).update();
            jdbc.sql("""
                            INSERT INTO reference_code_map (id, release_id, code_kind, code_system, external_value,
                                                            normalised_value, platform_code, direction)
                            VALUES (:id, :release, 'ANTIBIOTIC', 'WHONET', 'TST-GUARD', 'tst-guard', 'AMP', 'BOTH')
                            """)
                    .param("id", UUID.randomUUID())
                    .param("release", release)
                    .update();
            SharedReferenceRows.Snapshot snapshot = SharedReferenceRows.take(jdbc);
            withMap.set(snapshot);
            jdbc.sql("UPDATE reference_code_map SET platform_code = 'OXA' WHERE normalised_value = 'tst-guard'")
                    .update();
            assertGuardFails(snapshot, SharedReferenceRows.fingerprints(jdbc, snapshot), "reference_code_map", "TST");
            jdbc.sql("DELETE FROM reference_code_map WHERE normalised_value = 'tst-guard'")
                    .update();
            assertGuardFails(snapshot, SharedReferenceRows.fingerprints(jdbc, snapshot), "reference_code_map", "TST");
        });

        assertGuardFails(
                withMap.get(), SharedReferenceRows.fingerprints(jdbc, withMap.get()), "reference_release", "TST");
    }

    /** The guard fails, its message names the class and the table and holds none of {@code rowContents}. */
    private static void assertGuardFails(
            SharedReferenceRows.Snapshot before, Map<String, String> after, String table, String rowContents) {
        Throwable failure =
                catchThrowable(() -> SharedReferenceRows.assertUnchanged("SharedDatabaseHygieneIT", before, after));
        assertThat(failure)
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("SharedDatabaseHygieneIT")
                .hasMessageContaining("shared table " + table + " ")
                .hasMessageNotContaining(rowContents);
    }

    /** The fingerprints of {@code before}'s rows after {@code change}, taken inside a transaction rolled back after. */
    private Map<String, String> afterRolledBack(SharedReferenceRows.Snapshot before, Runnable change) {
        AtomicReference<Map<String, String>> after = new AtomicReference<>();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            status.setRollbackOnly();
            change.run();
            after.set(SharedReferenceRows.fingerprints(jdbc, before));
        });
        return after.get();
    }

    private int newestVersion(UUID test) {
        return jdbc.sql("SELECT max(version) FROM form_schema WHERE test_definition_id = :test")
                .param("test", test)
                .query(Integer.class)
                .single();
    }

    // ---- the clean-up helper ----

    @Test
    void aFailingCleanUpIsAttachedToTheBodysFailureAndNeverReplacesIt() {
        AssertionError body = new AssertionError("the body's own failure");
        IllegalStateException cleanUp = new IllegalStateException("the clean-up failed too");

        Throwable thrown = catchThrowable(() -> runThenCleanUp(
                () -> {
                    throw body;
                },
                () -> {
                    throw cleanUp;
                }));

        assertThat(thrown).isSameAs(body);
        assertThat(thrown.getSuppressed()).containsExactly(cleanUp);
    }

    @Test
    void aFailingCleanUpAfterAPassingBodyIsReported() {
        IllegalStateException cleanUp = new IllegalStateException("the clean-up failed");

        Throwable thrown = catchThrowable(() -> runThenCleanUp(() -> {}, () -> {
            throw cleanUp;
        }));

        assertThat(thrown).isSameAs(cleanUp);
    }

    @Test
    void aCheckedFailureOfTheBodyIsReportedAsItIs() {
        Exception body = new Exception("checked");

        Throwable thrown = catchThrowable(() -> runThenCleanUp(
                () -> {
                    throw body;
                },
                () -> {}));

        assertThat(thrown).isSameAs(body);
        assertThat(thrown.getSuppressed()).isEmpty();
    }

    @Test
    void theCleanUpIsOneTransactionSoAFailurePartWayDeletesNothing() throws Exception {
        UUID first = new SqlFixtures(jdbc).patient(patientCode());
        UUID second = new SqlFixtures(jdbc).patient(patientCode());
        RuntimeException partWay = new IllegalStateException("injected after the first delete");

        Throwable thrown = catchThrowable(() -> runThenCleanUp(() -> {}, () -> {
            deletePatient(first);
            throw partWay;
        }));

        assertThat(thrown).isSameAs(partWay);
        assertThat(patients(first, second))
                .as("the first delete was rolled back with the failed clean-up")
                .isEqualTo(2);

        runThenCleanUp(() -> {}, () -> {
            deletePatient(first);
            deletePatient(second);
        });
        assertThat(patients(first, second))
                .as("a clean-up that succeeds commits")
                .isZero();
    }

    private void deletePatient(UUID id) {
        jdbc.sql("DELETE FROM patient WHERE id = :id").param("id", id).update();
    }

    private long patients(UUID... ids) {
        return jdbc.sql("SELECT count(*) FROM patient WHERE id = ANY(:ids)")
                .param("ids", ids)
                .query(Long.class)
                .single();
    }
}
