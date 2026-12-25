package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.ScreeningTests;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Screening tests as releases (main-application plan, stage 6, 5e (a); step M6.6), on the isolation tests' shared
 * database, each load inside one rolled-back transaction ({@link ReferenceReleaseTx}).
 *
 * <p>No screening-tests file ships yet (the plan does not name every test of release 1: open question M6-Q3), so the
 * cases start from the fixture release ({@link ScreeningTestsFixture}), numbered after whatever the tree holds: k is
 * read from the tree (0 today), and the fixture is release k+1, stored by a first load in the same rolled-back
 * transaction. The same cases hold unchanged once a file ships. The screens are test-only codes; nothing here names an
 * antibiotic.
 */
class ScreeningTestReleasesIT extends DepartmentIsolationIT {

    private static final String RENAMED = "Test screen A, renamed (test only)";

    @Autowired
    private ConfigLoader loader;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private jakarta.persistence.EntityManager entityManager;

    @Autowired
    private ScreeningTests screeningTests;

    private ReferenceReleaseTx transactions;

    @BeforeEach
    void createTheSupport() {
        transactions = new ReferenceReleaseTx(loader, transactionManager, entityManager);
    }

    /**
     * With the fixture release k+1 stored (a first load), a release k+2 that renames one screening test changes that row
     * alone, and the row takes release k+2's id; the other keeps release k+1's; release k+2's audit row counts 0 added,
     * 1 changed, 0 retired. Rolled back.
     */
    @Test
    void aReleaseThatRenamesOneScreeningTestChangesThatRowAlone(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        int k = ScreeningTestsFixture.currentNumber(tree);
        tree.addRelease("screening-tests", ScreeningTestsFixture.release(tree));

        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            assertThat(auditCounts(k + 1)).isEqualTo("2/0/0");
            tree.addRelease("screening-tests", renamingA());

            transactions.load(tree);

            assertThat(stamp(ScreeningTestsFixture.SCREEN_A)).isEqualTo("r" + (k + 2));
            assertThat(stamp(ScreeningTestsFixture.SCREEN_B)).isEqualTo("r" + (k + 1));
            assertThat(auditCounts(k + 2)).isEqualTo("0/1/0");
            assertThat(screeningTests
                            .find(ScreeningTestsFixture.SCREEN_A)
                            .orElseThrow()
                            .name())
                    .isEqualTo(RENAMED);
        });
    }

    /** A note-only release changes no row and moves no {@code release_id} (5e (a)); its audit row counts 0, 0, 0. */
    @Test
    void aNoteOnlyReleaseChangesNoRow(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        int k = ScreeningTestsFixture.currentNumber(tree);
        tree.addRelease("screening-tests", ScreeningTestsFixture.release(tree));

        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            List<String> before = rowsWhole();
            tree.addRelease("screening-tests", MarkersFixture.noteOnly("Note only."));

            transactions.load(tree);

            assertThat(rowsWhole()).isEqualTo(before);
            assertThat(auditCounts(k + 2)).isEqualTo("0/0/0");
        });
    }

    /**
     * A start that skips a release: one load of the fixture release k+1, a release k+2 that renames one test and a
     * note-only k+3. The renamed row carries release k+2's id, and release k+3 counts 0, 0, 0. Rolled back.
     */
    @Test
    void aStartThatSkipsAReleaseStampsTheReleaseThatChangedTheRow(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        int k = ScreeningTestsFixture.currentNumber(tree);
        tree.addRelease("screening-tests", ScreeningTestsFixture.release(tree))
                .addRelease("screening-tests", renamingA())
                .addRelease("screening-tests", MarkersFixture.noteOnly("Note only."));

        transactions.rollbackAfter(() -> {
            transactions.load(tree);

            assertThat(stamp(ScreeningTestsFixture.SCREEN_A)).isEqualTo("r" + (k + 2));
            assertThat(stamp(ScreeningTestsFixture.SCREEN_B)).isEqualTo("r" + (k + 1));
            assertThat(auditCounts(k + 2)).isEqualTo("0/1/0");
            assertThat(auditCounts(k + 3)).isEqualTo("0/0/0");
        });
    }

    /**
     * Added (5e (a); draft Erratum 2 to 5e, E37): a release that leaves out a code of the release before it is refused.
     * The code is the test-only {@value ScreeningTestsFixture#SCREEN_C}, added by release k+2 and left out by k+3, which
     * no shipped file names. Nothing is written.
     */
    @Test
    void aReleaseThatLeavesOutAScreeningTestIsRefused(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        int k = ScreeningTestsFixture.currentNumber(tree);
        tree.addRelease("screening-tests", ScreeningTestsFixture.release(tree))
                .addRelease("screening-tests", ScreeningTestsFixture.addingScreenC())
                .addRelease("screening-tests", ScreeningTestsFixture.removing(ScreeningTestsFixture.SCREEN_C));

        transactions.rollbackAfter(() -> assertThatThrownBy(() -> transactions.load(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseLoader.leavesOut(
                        ReferenceKind.SCREENING_TESTS, k + 3, ScreeningTestsFixture.SCREEN_C)));

        assertThat(jdbc.sql("SELECT count(*) FROM screen_test WHERE code LIKE 'TEST_SCREEN_%'")
                        .query(Long.class)
                        .single())
                .isZero();
    }

    /**
     * Added: step 3 for the screening tests (5e (a); draft Erratum 2 to 5e, E38). With the fixture release k+1 stored,
     * screen A deleted by SQL and screen B renamed by SQL are put back by the next load of the same tree (S = N), each
     * with release k+1's content and id; no release row and no audit row is written. Rolled back.
     */
    @Test
    void aScreeningTestDeletedOrEditedByHandIsRestoredWithItsId(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        int k = ScreeningTestsFixture.currentNumber(tree);
        tree.addRelease("screening-tests", ScreeningTestsFixture.release(tree));

        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            List<String> stored = rowsWhole();
            jdbc.sql("DELETE FROM screen_test WHERE code = :code")
                    .param("code", ScreeningTestsFixture.SCREEN_A)
                    .update();
            jdbc.sql("UPDATE screen_test SET name = 'Hand edit (test only)' WHERE code = :code")
                    .param("code", ScreeningTestsFixture.SCREEN_B)
                    .update();
            transactions.afterSqlEdit();
            String releasesBefore = releasesAndAudit();

            transactions.load(tree);

            assertThat(stored).hasSize(2).allSatisfy(row -> assertThat(row).endsWith("|r" + (k + 1)));
            assertThat(rowsWhole()).isEqualTo(stored);
            assertThat(releasesAndAudit()).isEqualTo(releasesBefore);
        });
    }

    // ---- helpers ----

    /** The screening-tests releases stored and their audit rows, counted. */
    private String releasesAndAudit() {
        return jdbc.sql("""
                        SELECT (SELECT count(*) FROM reference_release WHERE kind = 'SCREENING_TESTS') || '/'
                               || (SELECT count(*) FROM audit_event
                                    WHERE action = 'REFERENCE_RELEASE_LOADED' AND diff->>'kind' = 'SCREENING_TESTS')
                        """).query(String.class).single();
    }

    private static java.util.function.Consumer<tools.jackson.databind.node.ObjectNode> renamingA() {
        return ScreeningTestsFixture.entry(ScreeningTestsFixture.SCREEN_A, entry -> entry.put("name", RENAMED));
    }

    private String stamp(String code) {
        return jdbc.sql("""
                        SELECT 'r' || coalesce(r.release::text, '-') FROM screen_test t
                          LEFT JOIN reference_release r ON r.id = t.release_id WHERE t.code = :code
                        """).param("code", code).query(String.class).single();
    }

    /** Every row whole, content and stamp, by code. */
    private List<String> rowsWhole() {
        return jdbc.sql("""
                        SELECT t.code || '|' || t.name || '|' || t.result_kind || '|' || coalesce(t.relates_to_marker, '-')
                               || '|' || t.display_order || '|' || t.active || '|r' || coalesce(r.release::text, '-')
                          FROM screen_test t LEFT JOIN reference_release r ON r.id = t.release_id ORDER BY t.code
                        """).query(String.class).list();
    }

    /** added/changed/retired of the audit row of screening-tests release {@code release}. */
    private String auditCounts(int release) {
        return jdbc.sql("""
                        SELECT (diff->>'added') || '/' || (diff->>'changed') || '/' || (diff->>'retired')
                          FROM audit_event
                         WHERE action = 'REFERENCE_RELEASE_LOADED' AND diff->>'kind' = 'SCREENING_TESTS'
                               AND (diff->>'release')::int = :release
                        """).param("release", release).query(String.class).single();
    }
}
