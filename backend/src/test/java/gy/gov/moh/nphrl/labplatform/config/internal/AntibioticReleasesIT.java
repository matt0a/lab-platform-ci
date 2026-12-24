package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The antibiotic list as releases (main-application plan, stage 6, 5e (a); step M6.2): the shipped file is release 1,
 * stored at the start; a later release is projected onto {@code antibiotic} by the one ordered path. A row's
 * {@code release_id} is the release that last changed its content, its {@code display_order} its place in the file;
 * the stored release keeps its own content, and the audit row of each stored release carries its counts.
 *
 * <p>Shares the isolation tests' database, where release 1 was stored at the start: every change is loaded inside one
 * rolled-back transaction ({@link ReferenceReleaseTx}), so the shared database keeps release 1 alone.
 */
class AntibioticReleasesIT extends DepartmentIsolationIT {

    private static final String RENAMED = "Ciprofloxacin (test name)";

    @Autowired
    private ConfigLoader loader;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private jakarta.persistence.EntityManager entityManager;

    private ReferenceReleaseTx transactions;

    @BeforeEach
    void createTheSupport() {
        transactions = new ReferenceReleaseTx(loader, transactionManager, entityManager);
    }

    /** At the start: release 1 stored, every row stamped with it, in the file's order. */
    @Test
    void theShippedListIsRelease1AndEveryRowCarriesItInTheFilesOrder() {
        assertThat(releaseNumbers()).containsExactly(1);
        assertThat(rowsInOrder()).hasSize(17).allSatisfy(row -> assertThat(row).endsWith("|r1"));
        assertThat(codesInOrder()).containsExactlyElementsOf(fileCodes(shippedFile()));
    }

    /**
     * Migrations R2 and R3 (draft Erratum 2 to 5e, E36): {@code antibiotic.release_id} and {@code facility.release_id}
     * are keys to {@code reference_release} with {@code ON DELETE RESTRICT} ({@code confdeltype = 'r'} in the
     * catalogue), so a release a row names can never be deleted from under it.
     */
    @Test
    void theReleaseKeysOfAntibioticAndFacilityRestrictTheDeleteOfTheirRelease() {
        assertThat(jdbc.sql("""
                        SELECT conname::text || '|' || conrelid::regclass::text || '|' || confrelid::regclass::text || '|'
                               || confdeltype::text
                          FROM pg_constraint
                         WHERE contype = 'f' AND conname IN ('antibiotic_release_id_fkey', 'facility_release_id_fkey')
                         ORDER BY conname
                        """).query(String.class).list())
                .containsExactly(
                        "antibiotic_release_id_fkey|antibiotic|reference_release|r",
                        "facility_release_id_fkey|facility|reference_release|r");
    }

    /**
     * Release 2 renames CIP and retires LNZ (with a culture version 4 that follows the list): the table shows both; only
     * those two rows take release 2's id, the other 15 keep release 1's; no row lacks its id or order; the order stays the
     * file's; stored release 1 keeps the old name; {@code antibioticsWritten} is 2 and release 2's audit row counts 0
     * added, 1 changed, 1 retired. Rolled back.
     */
    @Test
    void aReleaseStampsOnlyTheRowsItChanges(@TempDir Path temp) {
        ConfigTree tree = treeAtRelease2(temp);

        transactions.rollbackAfter(() -> {
            ConfigLoader.LoadSummary summary = transactions.load(tree);

            assertThat(summary.antibiotics()).isEqualTo(17);
            assertThat(summary.antibioticsWritten()).isEqualTo(2);
            assertThat(releaseNumbers()).containsExactly(1, 2);
            assertThat(rowsInOrder())
                    .hasSize(17)
                    .contains("CIP|" + RENAMED + "|WATCH|true|8|r2", "LNZ|Linezolid|RESERVE|false|16|r2")
                    .filteredOn(row -> row.endsWith("|r1"))
                    .hasSize(15);
            assertThat(nullStamps()).as("no row without its release or order").isZero();
            assertThat(codesInOrder()).containsExactlyElementsOf(fileCodes(shippedFile()));
            assertThat(storedName(1, "CIP"))
                    .as("stored release 1 keeps its content")
                    .isEqualTo("Ciprofloxacin");
            assertThat(storedName(2, "CIP")).isEqualTo(RENAMED);
            assertThat(auditCounts(2)).isEqualTo("0/1/1");
        });

        assertThat(releaseNumbers()).containsExactly(1);
        assertThat(rowsInOrder()).allSatisfy(row -> assertThat(row).endsWith("|r1"));
    }

    /**
     * A note-only release (Codex round 3, finding 1): release 3 changes only {@code x-release.note}. It is stored and
     * audited with 0, 0 and 0; {@code antibioticsWritten} is 0; and all 17 rows, content and {@code release_id}, are
     * exactly as after release 2 (compared whole). Rolled back.
     */
    @Test
    void aNoteOnlyReleaseChangesNoRowAndMovesNoStamp(@TempDir Path temp) {
        ConfigTree tree = treeAtRelease2(temp);

        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            List<String> afterRelease2 = rowsInOrder();
            tree.addRelease("antibiotics", MarkersFixture.noteOnly("Release 3 of the antibiotic list, note only."));

            ConfigLoader.LoadSummary noteOnly = transactions.load(tree);

            assertThat(noteOnly.antibioticsWritten()).isZero();
            assertThat(releaseNumbers()).containsExactly(1, 2, 3);
            assertThat(auditCounts(3)).isEqualTo("0/0/0");
            assertThat(rowsInOrder()).as("no row takes release 3").isEqualTo(afterRelease2);
        });
    }

    /**
     * A restart on the same release (a second load of the same tree in the same transaction) writes 0 and moves
     * nothing.
     */
    @Test
    void aRestartOnTheSameReleaseWritesNothing(@TempDir Path temp) {
        ConfigTree tree = treeAtRelease2(temp);

        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            List<String> afterRelease2 = rowsInOrder();

            ConfigLoader.LoadSummary restart = transactions.load(tree);

            assertThat(restart.antibioticsWritten()).isZero();
            assertThat(releaseNumbers()).containsExactly(1, 2);
            assertThat(rowsInOrder()).isEqualTo(afterRelease2);
        });
    }

    /**
     * The same release 2 with culture version 3 still current is refused when the files are read, with the existing
     * title message: v3 titles CIP with the old name (S3b.13 U1c's rule; CIP comes before LNZ in the form, so the title
     * rule speaks before the active-only rule), before any release is processed.
     */
    @Test
    void theSameReleaseWithVersion3StillCurrentIsRefusedWithTheTitleMessage(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).addRelease("antibiotics", AntibioticReleasesIT::release2);

        assertThatThrownBy(
                        () -> new ConfigFileReader(new PathMatchingResourcePatternResolver(), tree.location()).read())
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageStartingWith(ConfigFileReader.ANTIBIOTIC_TITLE + " (CIP)");
        assertThat(releaseNumbers()).containsExactly(1);
    }

    // ---- helpers ----

    /**
     * A copy of the real configuration at antibiotics release 2, with a current culture version 4 that follows it (the
     * new CIP title, LNZ off the panel: the current version uses active antibiotics only).
     */
    private static ConfigTree treeAtRelease2(Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).addRelease("antibiotics", AntibioticReleasesIT::release2);
        CultureSusceptibilityFixture.publish(
                tree, 4, CultureSusceptibilityFixture.Spec.invented().without("LNZ"), schema -> {}, true);
        return tree;
    }

    /** Release 2 of the tests: CIP renamed, LNZ retired ({@code active: false}); nothing else changes. */
    private static void release2(ObjectNode file) {
        for (JsonNode antibiotic : file.get("antibiotics")) {
            switch (antibiotic.get("code").asString()) {
                case "CIP" -> ((ObjectNode) antibiotic).put("name", RENAMED);
                case "LNZ" -> ((ObjectNode) antibiotic).put("active", false);
                default -> {}
            }
        }
    }

    private static JsonNode shippedFile() {
        try {
            return tools.jackson.databind.json.JsonMapper.builder()
                    .build()
                    .readTree(java.nio.file.Files.readString(Path.of("src/main/resources/config/antibiotics.json")));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static List<String> fileCodes(JsonNode file) {
        List<String> codes = new ArrayList<>();
        file.get("antibiotics").forEach(entry -> codes.add(entry.get("code").asString()));
        return codes;
    }

    /** The antibiotics' stored release numbers, lowest first. */
    private List<Integer> releaseNumbers() {
        return jdbc.sql("SELECT release FROM reference_release WHERE kind = 'ANTIBIOTICS' ORDER BY release")
                .query(Integer.class)
                .list();
    }

    /**
     * Each row's whole content and stamp, code|name|aware_group|active|display_order|r(release that last changed it), in
     * display order.
     */
    private List<String> rowsInOrder() {
        return jdbc.sql("""
                        SELECT a.code || '|' || a.name || '|' || a.aware_group || '|' || a.active || '|'
                               || coalesce(a.display_order::text, '-') || '|r' || coalesce(r.release::text, '-')
                          FROM antibiotic a LEFT JOIN reference_release r ON r.id = a.release_id
                         ORDER BY a.display_order, a.code
                        """).query(String.class).list();
    }

    private List<String> codesInOrder() {
        return jdbc.sql("SELECT code FROM antibiotic ORDER BY display_order")
                .query(String.class)
                .list();
    }

    private long nullStamps() {
        return jdbc.sql("SELECT count(*) FROM antibiotic WHERE release_id IS NULL OR display_order IS NULL")
                .query(Long.class)
                .single();
    }

    /** The name of {@code code} in the stored content of release {@code release}. */
    private String storedName(int release, String code) {
        return jdbc.sql("""
                        SELECT entry->>'name' FROM reference_release r,
                               jsonb_array_elements(r.content->'antibiotics') entry
                         WHERE r.kind = 'ANTIBIOTICS' AND r.release = :release AND entry->>'code' = :code
                        """)
                .param("release", release)
                .param("code", code)
                .query(String.class)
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
