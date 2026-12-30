package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * M6.1's ordered path through the first kind with stable rows (main-application plan, stage 6, 5e (a); step M6.2b,
 * Codex round 4, finding 1, and the second reading before round 5): several unseen releases met by one start, the
 * reconcile with stored release S (a hand edit restored, its id kept), and the null rule.
 *
 * <p>Shares the isolation tests' database, which holds antibiotics release 1 from its start. Every case loads inside
 * one rolled-back transaction ({@link ReferenceReleaseTx}); each asserts every row's content and {@code release_id}
 * (a whole snapshot), each new release's audit counts, and {@code antibioticsWritten} (distinct rows).
 */
class AntibioticSkippedReleasesIT extends DepartmentIsolationIT {

    private static final String RENAMED = "Ciprofloxacin (test name)";
    private static final String HAND_EDIT = "Ampicillin (edited by hand)";

    @Autowired
    private ConfigLoader loader;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private jakarta.persistence.EntityManager entityManager;

    private ReferenceReleaseTx transactions;

    /** Every row as release 1 left it, read before each case. */
    private List<String> release1Rows;

    @BeforeEach
    void createTheSupport() {
        transactions = new ReferenceReleaseTx(loader, transactionManager, entityManager);
        release1Rows = rowsInOrder();
        assertThat(release1Rows).hasSize(17).allSatisfy(row -> assertThat(row).endsWith("|r1"));
    }

    /**
     * (a) Release 2 renames CIP, release 3 changes only its note: CIP carries release 2's id (a start that projected the
     * newest release alone would give it release 3's), release 2 counts 1 changed and release 3 nothing; written 1.
     */
    @Test
    void aRenameThenANoteOnlyReleaseLeavesTheRenameWithRelease2sId(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addRelease("antibiotics", rename("CIP", RENAMED))
                .addRelease("antibiotics", MarkersFixture.noteOnly("Release 3, note only."));
        publishV4(tree);

        transactions.rollbackAfter(() -> {
            assertThat(transactions.load(tree).antibioticsWritten()).isEqualTo(1);

            assertThat(rowsInOrder()).isEqualTo(expected(Map.of("CIP", "CIP|" + RENAMED + "|WATCH|true|8|r2")));
            assertThat(auditCounts(2)).isEqualTo("0/1/0");
            assertThat(auditCounts(3)).isEqualTo("0/0/0");
        });
    }

    /**
     * (b) Release 2 renames CIP and release 3 renames it back: CIP equals release 1's content but carries release 3's id
     * (release 3 changed it, relative to release 2); each release counts 1 changed; written 1 (distinct rows). The current
     * release names CIP as v3 titles it, so no new culture version is needed.
     */
    @Test
    void aRenameAndItsReversalLeaveTheRowWithRelease3sId(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addRelease("antibiotics", rename("CIP", RENAMED))
                .addRelease("antibiotics", rename("CIP", "Ciprofloxacin"));

        transactions.rollbackAfter(() -> {
            assertThat(transactions.load(tree).antibioticsWritten()).isEqualTo(1);

            assertThat(rowsInOrder()).isEqualTo(expected(Map.of("CIP", "CIP|Ciprofloxacin|WATCH|true|8|r3")));
            assertThat(auditCounts(2)).isEqualTo("0/1/0");
            assertThat(auditCounts(3)).isEqualTo("0/1/0");
        });
    }

    /** (c) The tree of (a) loaded again in the same transaction: nothing written, no id moves, no release or audit row. */
    @Test
    void theSameTreeLoadedAgainWritesNothing(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addRelease("antibiotics", rename("CIP", RENAMED))
                .addRelease("antibiotics", MarkersFixture.noteOnly("Release 3, note only."));
        publishV4(tree);

        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            List<String> rows = rowsInOrder();
            long releases = releaseCount();
            long audit = releaseAuditCount();

            assertThat(transactions.load(tree).antibioticsWritten()).isZero();

            assertThat(rowsInOrder()).isEqualTo(rows);
            assertThat(releaseCount()).isEqualTo(releases);
            assertThat(releaseAuditCount()).isEqualTo(audit);
        });
    }

    /**
     * (d) Release 2 retires TZP and release 3 reactivates it: active, with release 3's id; release 2 counts it retired,
     * release 3 changed. TZP is active and not renamed in the current release, so v3 stays a valid current form.
     */
    @Test
    void aRetirementAndAReactivationLeaveTheRowActiveWithRelease3sId(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addRelease("antibiotics", active("TZP", false))
                .addRelease("antibiotics", active("TZP", true));

        transactions.rollbackAfter(() -> {
            assertThat(transactions.load(tree).antibioticsWritten()).isEqualTo(1);

            assertThat(rowsInOrder()).isEqualTo(expected(Map.of("TZP", "TZP|Piperacillin-tazobactam|WATCH|true|2|r3")));
            assertThat(auditCounts(2)).isEqualTo("0/0/1");
            assertThat(auditCounts(3)).isEqualTo("0/1/0");
        });
    }

    /** (e) Release 2 adds TST and release 3 retires it: the row exists, inactive, with release 3's id. */
    @Test
    void anAdditionThenARetirementLeaveAnInactiveRowWithRelease3sId(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addRelease(
                        "antibiotics",
                        file -> ((ArrayNode) file.get("antibiotics"))
                                .addObject()
                                .put("code", "TST")
                                .put("name", "Test antibiotic (illustrative)")
                                .put("aware", "RESERVE")
                                .put("active", true))
                .addRelease("antibiotics", active("TST", false));

        transactions.rollbackAfter(() -> {
            assertThat(transactions.load(tree).antibioticsWritten()).isEqualTo(1);

            List<String> expected = new ArrayList<>(release1Rows);
            expected.add("TST|Test antibiotic (illustrative)|RESERVE|false|17|r3");
            assertThat(rowsInOrder()).isEqualTo(expected);
            assertThat(auditCounts(2)).isEqualTo("1/0/0");
            assertThat(auditCounts(3)).isEqualTo("0/0/1");
        });
    }

    /**
     * (f) Release 2 swaps the places of AMP and OXA (the first two entries) and release 3 swaps them back: both carry
     * release 3's id; each release counts 2 changed.
     */
    @Test
    void aReorderingAndItsReversalLeaveBothRowsWithRelease3sId(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addRelease("antibiotics", AntibioticSkippedReleasesIT::swapFirstTwo)
                .addRelease("antibiotics", AntibioticSkippedReleasesIT::swapFirstTwo);

        transactions.rollbackAfter(() -> {
            assertThat(transactions.load(tree).antibioticsWritten()).isEqualTo(2);

            assertThat(rowsInOrder())
                    .isEqualTo(expected(Map.of(
                            "AMP", "AMP|Ampicillin|ACCESS|true|0|r3",
                            "OXA", "OXA|Oxacillin|ACCESS|true|1|r3")));
            assertThat(auditCounts(2)).isEqualTo("0/2/0");
            assertThat(auditCounts(3)).isEqualTo("0/2/0");
        });
    }

    /**
     * (g) A hand edit, restored, with its id kept: the database is loaded to release 2 (CIP renamed, AMP as release 1
     * had it); AMP's name is then changed by SQL, the persistence context flushed and cleared, and the same tree loaded
     * again. AMP is restored and keeps release 1's id; written 1; no release row and no audit row.
     */
    @Test
    void aHandEditIsRestoredAndKeepsItsId(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).addRelease("antibiotics", rename("CIP", RENAMED));
        publishV4(tree);

        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            List<String> afterRelease2 = rowsInOrder();
            jdbc.sql("UPDATE antibiotic SET name = :name WHERE code = 'AMP'")
                    .param("name", HAND_EDIT)
                    .update();
            transactions.afterSqlEdit();
            long releases = releaseCount();
            long audit = releaseAuditCount();

            assertThat(transactions.load(tree).antibioticsWritten()).isEqualTo(1);

            assertThat(rowsInOrder()).isEqualTo(afterRelease2);
            assertThat(rowsInOrder()).contains("AMP|Ampicillin|ACCESS|true|0|r1");
            assertThat(releaseCount()).isEqualTo(releases);
            assertThat(releaseAuditCount()).isEqualTo(audit);
        });
    }

    /**
     * (h) A hand edit together with an unseen note-only release: AMP is changed by SQL before the transaction's first
     * load (so no clear is needed), and the tree is one release ahead, note-only. Step 3 restores AMP against stored
     * release 1 and AMP keeps release 1's id; release 2 counts 0, 0, 0; written 1 (the restore).
     */
    @Test
    void aHandEditMetWithAnUnseenNoteOnlyReleaseIsRestoredBeforeTheRelease(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addRelease("antibiotics", MarkersFixture.noteOnly("Release 2, note only."));

        transactions.rollbackAfter(() -> {
            jdbc.sql("UPDATE antibiotic SET name = :name WHERE code = 'AMP'")
                    .param("name", HAND_EDIT)
                    .update();

            assertThat(transactions.load(tree).antibioticsWritten()).isEqualTo(1);

            assertThat(rowsInOrder()).isEqualTo(release1Rows);
            assertThat(auditCounts(2)).isEqualTo("0/0/0");
        });
    }

    /**
     * (i) A hand-inserted row and the null rule, each in its own rolled-back transaction (a refused load marks its
     * transaction rollback-only); every SQL edit comes before the transaction's first load, so no clear is needed.
     * An antibiotic TSY inserted with a null {@code release_id} is refused, with S = N in S3b.13's words and with the
     * tree one release ahead (S < N) naming the last stored release.
     */
    @Test
    void aHandInsertedRowIsRefusedInTheWordsOfItsCase(@TempDir Path temp) {
        ConfigTree same = ConfigTree.copyOfRealConfig(temp.resolve("same"));
        ConfigTree ahead = ConfigTree.copyOfRealConfig(temp.resolve("ahead"))
                .addRelease("antibiotics", MarkersFixture.noteOnly("Release 2, note only."));

        transactions.rollbackAfter(() -> {
            insertTsy();
            assertThatThrownBy(() -> transactions.load(same))
                    .isInstanceOf(ConfigLoadException.class)
                    .hasMessage("Antibiotic TSY is in the database but missing from antibiotics.json. Antibiotics are"
                            + " never removed (results and older form versions keep them): set \"active\": false"
                            + " instead.");
        });
        transactions.rollbackAfter(() -> {
            insertTsy();
            assertThatThrownBy(() -> transactions.load(ahead))
                    .isInstanceOf(ConfigLoadException.class)
                    .hasMessage("Antibiotic TSY is in the database but missing from release 1 of antibiotics, the last"
                            + " stored release. Antibiotics are never removed (results and older form versions keep"
                            + " them): set \"active\": false instead.");
        });
        assertThat(rowsInOrder()).isEqualTo(release1Rows);
    }

    /** (i), the null rule: AMP's {@code release_id} set to null by SQL takes the stored release's id; nothing counted. */
    @Test
    void aNullReleaseIdTakesTheStoredReleasesIdWithoutBeingCounted(@TempDir Path temp) {
        ConfigTree same = ConfigTree.copyOfRealConfig(temp);

        transactions.rollbackAfter(() -> {
            jdbc.sql("UPDATE antibiotic SET release_id = NULL WHERE code = 'AMP'")
                    .update();
            assertThat(rowsInOrder()).contains("AMP|Ampicillin|ACCESS|true|0|r-");

            assertThat(transactions.load(same).antibioticsWritten()).isZero();

            assertThat(rowsInOrder()).isEqualTo(release1Rows);
        });
    }

    /**
     * (j) A stable row deleted by hand is created again as a restore (Erratum 2 to 5e, E38): with release 1
     * stored and the tree at release 1, an antibiotic that no result names is deleted by SQL before the transaction's
     * first load. The load creates it again with release 1's content and release 1's id as its {@code release_id}; it
     * counts as a restore in {@code antibioticsWritten} (1) and in the one restore log line ("Reference rows restored:
     * antibiotics 1", counts only, at WARN since point f of the batch: a tampering signal); no release row and no audit
     * row is written.
     *
     * <p>The antibiotic is chosen inside the case's own rolled-back transaction ({@link #anAntibioticNoResultNames()}),
     * not fixed: this database is shared, and the classes before this one commit results through the API, as every class
     * on it may ({@code CultureEntryIT} commits two letters for FOS, the code this case first fixed: the case then failed
     * whenever it ran after that class). A row a result names cannot be deleted at all ({@code ON DELETE RESTRICT}), so
     * the restore is proved on a row no result names, whichever that is.
     */
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void aRowDeletedByHandIsCreatedAgainAsARestore(@TempDir Path temp, CapturedOutput output) {
        ConfigTree same = ConfigTree.copyOfRealConfig(temp);

        transactions.rollbackAfter(() -> {
            String code = anAntibioticNoResultNames();
            assertThat(release1Rows)
                    .as("%s is a row of release 1", code)
                    .filteredOn(row -> row.startsWith(code + "|"))
                    .singleElement()
                    .asString()
                    .endsWith("|r1");
            long releases = releaseCount();
            long audit = releaseAuditCount();
            assertThat(jdbc.sql("DELETE FROM antibiotic WHERE code = :code")
                            .param("code", code)
                            .update())
                    .isOne();
            assertThat(rowsInOrder()).hasSize(16).noneMatch(row -> row.startsWith(code + "|"));
            int logBefore = output.getAll().length();

            assertThat(transactions.load(same).antibioticsWritten()).isEqualTo(1);

            assertThat(rowsInOrder()).isEqualTo(release1Rows);
            assertThat(releaseCount()).isEqualTo(releases);
            assertThat(releaseAuditCount()).isEqualTo(audit);
            assertThat(restoreLines(output.getAll().substring(logBefore)))
                    .singleElement()
                    .satisfies(line -> assertThat(line)
                            .endsWith("Reference rows restored: antibiotics 1")
                            .as("logged at WARN, a tampering signal")
                            .containsPattern("\\sWARN\\b"));
        });
    }

    /**
     * (k) A release id set on a stable row is checked (register item 148; Erratum 3 to 5e, E49; step M6.9b): AMP's
     * {@code release_id} set by SQL to the id of the stored facilities release 1, before the transaction's first load
     * (so no clear is needed); the tree is the shipped one. The key to {@code reference_release} accepts that id, so
     * only the loader's check can refuse it: the load is refused with the release-id message naming the label
     * {@code Antibiotic}, AMP and {@code antibiotics}, and nothing is written (no release row, no audit row, AMP keeps
     * the id the set-up gave it). Rolled back.
     */
    @Test
    void aReleaseIdOfAnotherKindsReleaseOnAnAntibioticIsRefused(@TempDir Path temp) {
        ConfigTree same = ConfigTree.copyOfRealConfig(temp);

        transactions.rollbackAfter(() -> {
            long releases = releaseCount();
            long audit = releaseAuditCount();
            assertThat(jdbc.sql("""
                            UPDATE antibiotic SET release_id = (SELECT id FROM reference_release
                                                                 WHERE kind = 'FACILITIES' AND release = 1)
                             WHERE code = 'AMP'
                            """).update()).isOne();

            assertThatThrownBy(() -> transactions.load(same))
                    .isInstanceOf(ConfigLoadException.class)
                    .hasMessage(
                            ReferenceReleaseLoader.foreignReleaseId("Antibiotic", "AMP", ReferenceKind.ANTIBIOTICS));

            assertThat(releaseCount()).isEqualTo(releases);
            assertThat(releaseAuditCount()).isEqualTo(audit);
            assertThat(releaseKindOf("AMP"))
                    .as("AMP keeps the id the set-up gave it")
                    .isEqualTo("FACILITIES 1");
        });

        assertThat(rowsInOrder()).isEqualTo(release1Rows);
    }

    // ---- helpers ----

    /** The kind and number of the release an antibiotic's {@code release_id} names. */
    private String releaseKindOf(String code) {
        return jdbc.sql("""
                        SELECT r.kind || ' ' || r.release FROM antibiotic a
                          JOIN reference_release r ON r.id = a.release_id
                         WHERE a.code = :code
                        """).param("code", code).query(String.class).single();
    }

    /**
     * An antibiotic no susceptibility result names, read in the caller's transaction: FOS when it is free (the code the
     * case first fixed), otherwise the free code last in display order. Fails, naming why, if every code is named.
     */
    private String anAntibioticNoResultNames() {
        return jdbc.sql("""
                        SELECT a.code FROM antibiotic a
                         WHERE NOT EXISTS (SELECT 1 FROM result_isolate_susceptibility s
                                            WHERE s.antibiotic_code = a.code)
                         ORDER BY (a.code = 'FOS') DESC, a.display_order DESC, a.code
                         LIMIT 1
                        """)
                .query(String.class)
                .optional()
                .orElseThrow(() -> new AssertionError("Every antibiotic is named by a result on the shared database, so"
                        + " none can be deleted to prove the restore."));
    }

    /** The lines of {@code log} that report restored reference rows. */
    private static List<String> restoreLines(String log) {
        return log.lines()
                .filter(line -> line.contains("Reference rows restored: "))
                .toList();
    }

    private static void publishV4(ConfigTree tree) {
        CultureSusceptibilityFixture.publish(tree, 4, CultureSusceptibilityFixture.Spec.invented(), schema -> {}, true);
    }

    private static Consumer<ObjectNode> rename(String code, String name) {
        return file -> entry(file, code).put("name", name);
    }

    private static Consumer<ObjectNode> active(String code, boolean active) {
        return file -> entry(file, code).put("active", active);
    }

    private static ObjectNode entry(ObjectNode file, String code) {
        for (JsonNode antibiotic : file.get("antibiotics")) {
            if (antibiotic.get("code").asString().equals(code)) {
                return (ObjectNode) antibiotic;
            }
        }
        throw new IllegalArgumentException("No antibiotic " + code + " in the file.");
    }

    private static void swapFirstTwo(ObjectNode file) {
        ArrayNode list = (ArrayNode) file.get("antibiotics");
        JsonNode first = list.get(0).deepCopy();
        list.set(0, list.get(1).deepCopy());
        list.set(1, first);
    }

    private void insertTsy() {
        jdbc.sql("INSERT INTO antibiotic (code, name, aware_group, active) VALUES ('TSY', :name, 'ACCESS', true)")
                .param("name", "Test antibiotic Y (illustrative)")
                .update();
    }

    /** Release 1's rows with the rows of the given codes replaced. */
    private List<String> expected(Map<String, String> replaced) {
        List<String> rows = new ArrayList<>();
        for (String row : release1Rows) {
            String code = row.substring(0, row.indexOf('|'));
            rows.add(replaced.getOrDefault(code, row));
        }
        return rows;
    }

    /** Each row's whole content and stamp, code|name|aware_group|active|display_order|r(release), in display order. */
    private List<String> rowsInOrder() {
        return jdbc.sql("""
                        SELECT a.code || '|' || a.name || '|' || a.aware_group || '|' || a.active || '|'
                               || coalesce(a.display_order::text, '-') || '|r' || coalesce(r.release::text, '-')
                          FROM antibiotic a LEFT JOIN reference_release r ON r.id = a.release_id
                         ORDER BY a.display_order, a.code
                        """).query(String.class).list();
    }

    private long releaseCount() {
        return jdbc.sql("SELECT count(*) FROM reference_release WHERE kind = 'ANTIBIOTICS'")
                .query(Long.class)
                .single();
    }

    private long releaseAuditCount() {
        return jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'REFERENCE_RELEASE_LOADED'")
                .query(Long.class)
                .single();
    }

    /** added/changed/retired of the audit row of the antibiotics' release {@code release}. */
    private String auditCounts(int release) {
        return jdbc.sql("""
                        SELECT (diff->>'added') || '/' || (diff->>'changed') || '/' || (diff->>'retired')
                          FROM audit_event
                         WHERE action = 'REFERENCE_RELEASE_LOADED' AND diff->>'kind' = 'ANTIBIOTICS'
                               AND (diff->>'release')::int = :release
                        """).param("release", release).query(String.class).single();
    }
}
