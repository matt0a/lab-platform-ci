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
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The facility list as releases (main-application plan, stage 6, 5e (a) and (d); step M6.3): the shipped file is
 * release 1, stored at the start; a later release is projected onto {@code facility} by the one ordered path, a row's
 * {@code release_id} being the release that last changed its content. The seed's made-up facilities never come from a
 * release.
 *
 * <p>Shares the isolation tests' database, where release 1 was stored at the start: every change is loaded inside one
 * rolled-back transaction ({@link ReferenceReleaseTx}), so the shared database keeps release 1 alone.
 */
class FacilityReleasesIT extends DepartmentIsolationIT {

    private static final String RENAMED = "Suddie Hospital (test name)";

    @Autowired
    private ConfigLoader loader;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private jakarta.persistence.EntityManager entityManager;

    private ReferenceReleaseTx transactions;

    /** Every real row as release 1 left it, read before each case. */
    private List<String> release1Rows;

    @BeforeEach
    void createTheSupport() {
        transactions = new ReferenceReleaseTx(loader, transactionManager, entityManager);
        release1Rows = rowsInOrder();
    }

    /** At the start: release 1 stored, every real row stamped with it, every kind the default OTHER. */
    @Test
    void theShippedListIsRelease1AndEveryRealRowCarriesIt() {
        assertThat(releaseNumbers()).containsExactly(1);
        assertThat(release1Rows).hasSize(10).allSatisfy(row -> assertThat(row).endsWith("|OTHER|r1"));
        assertThat(jdbc.sql("SELECT count(*) FROM facility WHERE NOT is_synthetic AND release_id IS NULL")
                        .query(Long.class)
                        .single())
                .as("no real row without its release")
                .isZero();
    }

    /**
     * Release 2 retires MRH and renames SRH: those two carry release 2's id, the other eight keep release 1's;
     * {@code facilitiesWritten} is 2 and release 2's audit row counts 0 added, 1 changed, 1 retired. Rolled back.
     */
    @Test
    void aReleaseStampsOnlyTheRowsItChanges(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addRelease("facilities", active("MRH", false).andThen(rename("SRH", RENAMED)));

        transactions.rollbackAfter(() -> {
            ConfigLoader.LoadSummary summary = transactions.load(tree);

            assertThat(summary.facilities()).isEqualTo(10);
            assertThat(summary.facilitiesWritten()).isEqualTo(2);
            assertThat(rowsInOrder())
                    .isEqualTo(expected(Map.of(
                            "MRH",
                            "MRH|Mabaruma Regional Hospital|1|false|OTHER|r2",
                            "SRH",
                            "SRH|" + RENAMED + "|2|true|OTHER|r2")));
            assertThat(auditCounts(2)).isEqualTo("0/1/1");
        });

        assertThat(rowsInOrder()).isEqualTo(release1Rows);
    }

    /**
     * A note-only release 3 writes no row and moves no {@code release_id}; a second load of the same tree writes 0.
     * Rolled back.
     */
    @Test
    void aNoteOnlyReleaseAndASecondLoadWriteNothing(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addRelease("facilities", active("MRH", false).andThen(rename("SRH", RENAMED)));

        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            List<String> afterRelease2 = rowsInOrder();
            tree.addRelease("facilities", MarkersFixture.noteOnly("Release 3 of the facility list, note only."));

            assertThat(transactions.load(tree).facilitiesWritten()).isZero();
            assertThat(releaseNumbers()).containsExactly(1, 2, 3);
            assertThat(auditCounts(3)).isEqualTo("0/0/0");
            assertThat(rowsInOrder()).as("no row takes release 3").isEqualTo(afterRelease2);

            assertThat(transactions.load(tree).facilitiesWritten()).isZero();
            assertThat(rowsInOrder()).isEqualTo(afterRelease2);
        });
    }

    /**
     * A start that skips a release: one load of a tree two ahead, where release 2 renames NARH and release 3 changes
     * only its note. NARH carries release 2's id, release 3's audit row counts 0, and {@code facilitiesWritten} is 1:
     * the facilities' projection runs per release (the ordered path itself is proven in depth by M6.2b).
     */
    @Test
    void aStartThatSkipsAReleaseProjectsEachReleaseInTurn(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addRelease("facilities", rename("NARH", "New Amsterdam Hospital (test name)"))
                .addRelease("facilities", MarkersFixture.noteOnly("Release 3 of the facility list, note only."));

        transactions.rollbackAfter(() -> {
            assertThat(transactions.load(tree).facilitiesWritten()).isEqualTo(1);

            assertThat(rowsInOrder())
                    .isEqualTo(expected(Map.of("NARH", "NARH|New Amsterdam Hospital (test name)|6|true|OTHER|r2")));
            assertThat(auditCounts(2)).isEqualTo("0/1/0");
            assertThat(auditCounts(3)).isEqualTo("0/0/0");
        });
    }

    /** A release 2 that leaves out a code is refused with the fixed message; nothing is written. */
    @Test
    void aReleaseThatLeavesOutACodeIsRefused(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).addRelease("facilities", without("MDRH"));

        transactions.rollbackAfter(() -> assertThatThrownBy(() -> transactions.load(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseLoader.leavesOut(ReferenceKind.FACILITIES, 2, "MDRH")));

        assertThat(rowsInOrder()).isEqualTo(release1Rows);
    }

    /**
     * A real facility row whose code stored release 1 does not hold, met with an unseen release (S &lt; N): refused in
     * step 3, naming release 1 as the last stored release, with S3b.2's second sentence (Erratum 1 to 5e, E5; draft
     * Erratum 2, E32: until this case no test pinned the facilities' S &lt; N words). The whole text is a literal. The row
     * is inserted by SQL before the transaction's first load, so no clear is needed; nothing is written. Rolled back.
     */
    @Test
    void aRowMissingFromTheLastStoredReleaseIsRefusedNamingItWhenAReleaseFollows(@TempDir Path temp) {
        ConfigTree ahead = ConfigTree.copyOfRealConfig(temp)
                .addRelease("facilities", MarkersFixture.noteOnly("Release 2, note only."));

        transactions.rollbackAfter(() -> {
            jdbc.sql("""
                            INSERT INTO facility (id, code, name, region, active)
                            VALUES ('01900000-0000-7000-8000-0000000003f1', 'TST-F', :name, 4, true)
                            """).param("name", "Test facility (illustrative)").update();

            assertThatThrownBy(() -> transactions.load(ahead))
                    .isInstanceOf(ConfigLoadException.class)
                    .hasMessage("Facility TST-F is in the database but missing from release 1 of facilities, the last"
                            + " stored release. Facilities are never removed (samples keep them): set \"active\":"
                            + " false to stop offering one.");
        });

        assertThat(releaseNumbers()).containsExactly(1);
        assertThat(rowsInOrder()).isEqualTo(release1Rows);
    }

    /**
     * A code with the prefix reserved for the seed's made-up facilities is refused in a release, through the release
     * reader (S3b.2's rule, re-proven on the new path; M6.3's planted fault): in the current file and in a history copy.
     */
    @Test
    void aSyntheticPrefixInAReleaseIsRefusedByTheReader(@TempDir Path temp) {
        ConfigTree current = ConfigTree.copyOfRealConfig(temp.resolve("current"))
                .addRelease("facilities", added("DEMO-X", "Made-up code in a release (test only)"));
        assertThatThrownBy(() ->
                        new ConfigFileReader(new PathMatchingResourcePatternResolver(), current.location()).read())
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(
                        "Facility codes starting with DEMO- are reserved for the synthetic seed's made-up facilities:"
                                + " DEMO-X in facilities.json.");

        ConfigTree history = ConfigTree.copyOfRealConfig(temp.resolve("history"))
                .addRelease("facilities", added("DEMO-X", "Made-up code in a release (test only)"))
                .addRelease("facilities", without("DEMO-X"));
        assertThatThrownBy(() ->
                        new ConfigFileReader(new PathMatchingResourcePatternResolver(), history.location()).read())
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(
                        "Facility codes starting with DEMO- are reserved for the synthetic seed's made-up facilities:"
                                + " DEMO-X in reference/history/facilities.r2.json.");
    }

    // ---- helpers ----

    private static Consumer<ObjectNode> rename(String code, String name) {
        return file -> entry(file, code).put("name", name);
    }

    private static Consumer<ObjectNode> active(String code, boolean active) {
        return file -> entry(file, code).put("active", active);
    }

    private static Consumer<ObjectNode> added(String code, String name) {
        return file -> ((ArrayNode) file.get("facilities"))
                .addObject()
                .put("code", code)
                .put("name", name)
                .put("region", 4)
                .put("active", true);
    }

    private static Consumer<ObjectNode> without(String code) {
        return file -> {
            ArrayNode list = (ArrayNode) file.get("facilities");
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i).get("code").asString().equals(code)) {
                    list.remove(i);
                    return;
                }
            }
            throw new IllegalArgumentException("No facility " + code + " in the file.");
        };
    }

    private static ObjectNode entry(ObjectNode file, String code) {
        for (JsonNode facility : file.get("facilities")) {
            if (facility.get("code").asString().equals(code)) {
                return (ObjectNode) facility;
            }
        }
        throw new IllegalArgumentException("No facility " + code + " in the file.");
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

    /** The facilities' stored release numbers, lowest first. */
    private List<Integer> releaseNumbers() {
        return jdbc.sql("SELECT release FROM reference_release WHERE kind = 'FACILITIES' ORDER BY release")
                .query(Integer.class)
                .list();
    }

    /** Each real row's content, kind and stamp, code|name|region|active|kind|r(release), by code. */
    private List<String> rowsInOrder() {
        return jdbc.sql("""
                        SELECT f.code || '|' || f.name || '|' || f.region || '|' || f.active || '|' || f.kind
                               || '|r' || coalesce(r.release::text, '-')
                          FROM facility f LEFT JOIN reference_release r ON r.id = f.release_id
                         WHERE NOT f.is_synthetic
                         ORDER BY f.code
                        """).query(String.class).list();
    }

    /** added/changed/retired of the audit row of the facilities' release {@code release}. */
    private String auditCounts(int release) {
        return jdbc.sql("""
                        SELECT (diff->>'added') || '/' || (diff->>'changed') || '/' || (diff->>'retired')
                          FROM audit_event
                         WHERE action = 'REFERENCE_RELEASE_LOADED' AND diff->>'kind' = 'FACILITIES'
                               AND (diff->>'release')::int = :release
                        """).param("release", release).query(String.class).single();
    }
}
