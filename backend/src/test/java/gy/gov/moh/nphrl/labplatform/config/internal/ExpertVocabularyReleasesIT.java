package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.config.ExpertVocabulary;
import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The expert system's vocabulary as releases (main-application plan, stage 6, M6.6, "ExpertVocabularyReleasesIT, on
 * test-only releases", Codex round 4, suggestion 2), on the isolation tests' shared database, each
 * load inside one rolled-back transaction ({@link ReferenceReleaseTx}). The shipped release 1 is empty (M7-Q5) and
 * stored at the start; the fixture's wordings are invented and marked as test data ({@link ExpertVocabularyFixture}).
 * Each case asserts every row's content and stamp in both tables. Release numbers are read from the tree (k is the
 * shipped release).
 */
class ExpertVocabularyReleasesIT extends DepartmentIsolationIT {

    private static final String RELABELLED = "Test phenotype A, relabelled (test only)";

    private static final String HIGH_RELABELLED = "Test confidence high, relabelled (test only)";

    private static final String CLASS_RELABELLED = "Test class label, relabelled (test only)";

    @Autowired
    private ConfigLoader loader;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private jakarta.persistence.EntityManager entityManager;

    @Autowired
    private ExpertVocabulary vocabulary;

    private ReferenceReleaseTx transactions;

    @BeforeEach
    void createTheSupport() {
        transactions = new ReferenceReleaseTx(loader, transactionManager, entityManager);
    }

    /** The shipped empty release is stored at the start, and answers no code (both tables empty, both lists empty). */
    @Test
    void theShippedEmptyReleaseIsStoredAndAnswersNoCode() {
        assertThat(jdbc.sql("SELECT release FROM reference_release WHERE kind = 'EXPERT_VOCABULARY' ORDER BY release")
                        .query(Integer.class)
                        .list())
                .containsExactly(1);
        assertThat(rowsWhole()).isEmpty();
        assertThat(vocabulary.phenotypes()).isEmpty();
        assertThat(vocabulary.confidenceLevels()).isEmpty();
    }

    /** Creation: release k+1 adds two phenotypes and two levels; all four rows exist with its id; counts 4, 0, 0. */
    @Test
    void aReleaseThatAddsWordingsCreatesEveryRowWithItsId(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        int k = ExpertVocabularyFixture.currentNumber(tree);
        tree.addRelease("expert-vocabulary", ExpertVocabularyFixture.release(tree));

        transactions.rollbackAfter(() -> {
            transactions.load(tree);

            assertThat(rowsWhole()).containsExactlyElementsOf(afterCreation(k + 1));
            assertThat(auditCounts(k + 1)).isEqualTo("4/0/0");
            assertThat(vocabulary.phenotypes())
                    .extracting(ExpertVocabulary.Phenotype::code)
                    .containsExactly(ExpertVocabularyFixture.PHENOTYPE_A, ExpertVocabularyFixture.PHENOTYPE_B);
            assertThat(vocabulary.confidenceLevels())
                    .extracting(ExpertVocabulary.Confidence::code)
                    .containsExactly(ExpertVocabularyFixture.HIGH, ExpertVocabularyFixture.LOW);
        });
    }

    /**
     * A content change: release k+2 changes phenotype A's label and confidence level high's label. Those two rows carry
     * release k+2's id, the other two keep release k+1's, and the audit row counts 0, 2, 0. (The plan's case changes
     * "one confidence level's display_order"; with {@code display_order} the entry's index, from 0 (Erratum 2 to 5e,
     * E36), one level's order cannot move alone, so a move would change both levels and count 3. The main session's
     * choice: a label change of one level, which keeps the plan's count; noted for the next erratum. An order move is
     * {@link #aReleaseThatRetiresOneCodeAndSwapsTwoLevelsStampsThoseRows}.) Then a release k+3 changes phenotype A's
     * {@code relatesToMarker} alone and phenotype B's class label alone (review round 2, suggestion 1): both take k+3's
     * id, the levels keep theirs, and the audit row counts 0, 2, 0.
     */
    @Test
    void aReleaseThatChangesContentStampsOnlyTheRowsItChanges(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        int k = ExpertVocabularyFixture.currentNumber(tree);
        tree.addRelease("expert-vocabulary", ExpertVocabularyFixture.release(tree));

        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            tree.addRelease("expert-vocabulary", contentChange());

            transactions.load(tree);

            assertThat(rowsWhole()).containsExactlyElementsOf(afterContentChange(k + 1, k + 2));
            assertThat(auditCounts(k + 2)).isEqualTo("0/2/0");

            // Review round 2, suggestion 1: release k+3 changes phenotype A's relatesToMarker alone (ESBL to none) and
            // phenotype B's class label alone, so a content rule that ignored either column turns this red.
            tree.addRelease(
                    "expert-vocabulary",
                    ExpertVocabularyFixture.phenotype(
                                    ExpertVocabularyFixture.PHENOTYPE_A, entry -> entry.putNull("relatesToMarker"))
                            .andThen(ExpertVocabularyFixture.phenotype(
                                    ExpertVocabularyFixture.PHENOTYPE_B,
                                    entry -> entry.put("antibioticClassLabel", CLASS_RELABELLED))));

            transactions.load(tree);

            assertThat(rowsWhole())
                    .containsExactly(
                            "expert_confidence|TEST_CONFIDENCE_HIGH|" + HIGH_RELABELLED + "|0|true|r" + (k + 2),
                            "expert_confidence|TEST_CONFIDENCE_LOW|Test confidence low (test only)|1|true|r" + (k + 1),
                            "expert_phenotype|TEST_PHENOTYPE_A|" + RELABELLED + "|Test class label (test only)|-|true|r"
                                    + (k + 3),
                            "expert_phenotype|TEST_PHENOTYPE_B|Test phenotype B (test only)|" + CLASS_RELABELLED
                                    + "|-|true|r" + (k + 3));
            assertThat(auditCounts(k + 3)).isEqualTo("0/2/0");
            assertThat(vocabulary.phenotypes())
                    .extracting(
                            ExpertVocabulary.Phenotype::code,
                            ExpertVocabulary.Phenotype::antibioticClassLabel,
                            ExpertVocabulary.Phenotype::relatesToMarker)
                    .containsExactly(
                            org.assertj.core.groups.Tuple.tuple(
                                    ExpertVocabularyFixture.PHENOTYPE_A, "Test class label (test only)", null),
                            org.assertj.core.groups.Tuple.tuple(
                                    ExpertVocabularyFixture.PHENOTYPE_B, CLASS_RELABELLED, null));
        });
    }

    /** A note-only release k+3 changes no row and moves no id; its audit row counts 0, 0, 0. */
    @Test
    void aNoteOnlyReleaseChangesNoRow(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        int k = ExpertVocabularyFixture.currentNumber(tree);
        tree.addRelease("expert-vocabulary", ExpertVocabularyFixture.release(tree))
                .addRelease("expert-vocabulary", contentChange());

        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            List<String> before = rowsWhole();
            tree.addRelease("expert-vocabulary", MarkersFixture.noteOnly("Note only."));

            transactions.load(tree);

            assertThat(rowsWhole()).isEqualTo(before);
            assertThat(auditCounts(k + 3)).isEqualTo("0/0/0");
        });
    }

    /**
     * A skipped release: one load of releases k+1 to k+3 together gives exactly the rows and stamps of the three loads
     * above, one by one (each made in its own rolled-back transaction), and those are the content change's rows.
     */
    @Test
    void oneLoadOfThreeReleasesGivesTheRowsOfThreeLoads(@TempDir Path temp) throws IOException {
        ConfigTree stepwise = ConfigTree.copyOfRealConfig(Files.createDirectory(temp.resolve("stepwise")));
        ConfigTree together = ConfigTree.copyOfRealConfig(Files.createDirectory(temp.resolve("together")));
        int k = ExpertVocabularyFixture.currentNumber(together);
        AtomicReference<List<String>> oneByOne = new AtomicReference<>();
        AtomicReference<List<String>> inOneGo = new AtomicReference<>();

        transactions.rollbackAfter(() -> {
            stepwise.addRelease("expert-vocabulary", ExpertVocabularyFixture.release(stepwise));
            transactions.load(stepwise);
            stepwise.addRelease("expert-vocabulary", contentChange());
            transactions.load(stepwise);
            stepwise.addRelease("expert-vocabulary", MarkersFixture.noteOnly("Note only."));
            transactions.load(stepwise);
            oneByOne.set(rowsWhole());
        });
        together.addRelease("expert-vocabulary", ExpertVocabularyFixture.release(together))
                .addRelease("expert-vocabulary", contentChange())
                .addRelease("expert-vocabulary", MarkersFixture.noteOnly("Note only."));
        transactions.rollbackAfter(() -> {
            transactions.load(together);
            inOneGo.set(rowsWhole());
            // Review round 1, finding 10: the one load audits each release with its own counts.
            assertThat(auditCounts(k + 1)).isEqualTo("4/0/0");
            assertThat(auditCounts(k + 2)).isEqualTo("0/2/0");
            assertThat(auditCounts(k + 3)).isEqualTo("0/0/0");
        });

        assertThat(oneByOne.get()).containsExactlyElementsOf(afterContentChange(k + 1, k + 2));
        assertThat(inOneGo.get()).isEqualTo(oneByOne.get());
    }

    /**
     * A release that retires one code and swaps two codes' order (unit M6-U2b's review round 1, finding 6): with the
     * fixture release k+1 stored, release k+2 retires phenotype B and lists the levels low, high. Phenotype B and both
     * levels carry release k+2's id (B retired; each level's {@code display_order} moved), phenotype A keeps k+1's; the
     * audit row counts 0 added, 2 changed, 1 retired; the levels are answered in the new order. So a content rule that
     * ignored {@code active} or {@code display_order} turns this red. Rolled back.
     */
    @Test
    void aReleaseThatRetiresOneCodeAndSwapsTwoLevelsStampsThoseRows(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        int k = ExpertVocabularyFixture.currentNumber(tree);
        tree.addRelease("expert-vocabulary", ExpertVocabularyFixture.release(tree));

        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            tree.addRelease(
                    "expert-vocabulary",
                    ExpertVocabularyFixture.phenotype(
                                    ExpertVocabularyFixture.PHENOTYPE_B, entry -> entry.put("active", false))
                            .andThen(swappingTheTwoLevels()));

            transactions.load(tree);

            assertThat(rowsWhole())
                    .containsExactly(
                            "expert_confidence|TEST_CONFIDENCE_HIGH|Test confidence high (test only)|1|true|r"
                                    + (k + 2),
                            "expert_confidence|TEST_CONFIDENCE_LOW|Test confidence low (test only)|0|true|r" + (k + 2),
                            "expert_phenotype|TEST_PHENOTYPE_A|Test phenotype A (test only)|Test class label (test"
                                    + " only)|ESBL|true|r" + (k + 1),
                            "expert_phenotype|TEST_PHENOTYPE_B|Test phenotype B (test only)|Test class label (test"
                                    + " only)|-|false|r" + (k + 2));
            assertThat(auditCounts(k + 2)).isEqualTo("0/2/1");
            assertThat(vocabulary.confidenceLevels())
                    .extracting(ExpertVocabulary.Confidence::code)
                    .containsExactly(ExpertVocabularyFixture.LOW, ExpertVocabularyFixture.HIGH);
            assertThat(vocabulary.phenotypes())
                    .extracting(ExpertVocabulary.Phenotype::code, ExpertVocabulary.Phenotype::active)
                    .containsExactly(
                            org.assertj.core.groups.Tuple.tuple(ExpertVocabularyFixture.PHENOTYPE_A, true),
                            org.assertj.core.groups.Tuple.tuple(ExpertVocabularyFixture.PHENOTYPE_B, false));
        });
    }

    /**
     * A code moved from one list to the other is refused (unit M6-U2b's review round 1, finding 1; 5e (a), "Codes are
     * never dropped or reused"): with the fixture release k+1 stored, release k+2 lists {@code TEST_PHENOTYPE_B} as a
     * confidence level instead of a phenotype. Every code of k+1 is still somewhere in k+2, so only the list-by-list
     * check can refuse it. The refusal names the list; nothing of release k+2 is written (no release row, no audit row,
     * the phenotype row unchanged, no level row B). Rolled back.
     */
    @Test
    void aReleaseThatMovesAPhenotypeCodeIntoTheConfidenceLevelsIsRefused(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        int k = ExpertVocabularyFixture.currentNumber(tree);
        tree.addRelease("expert-vocabulary", ExpertVocabularyFixture.release(tree));

        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            List<String> before = rowsWhole();
            String releasesBefore = releasesAndAudit();
            tree.addRelease("expert-vocabulary", movingPhenotypeBIntoTheLevels());

            assertThatThrownBy(() -> transactions.load(tree))
                    .isInstanceOf(ConfigLoadException.class)
                    .hasMessage(ReferenceReleaseLoader.leavesOutOfList(
                            ReferenceKind.EXPERT_VOCABULARY,
                            k + 2,
                            ReferenceFields.TargetList.EXPERT_PHENOTYPE,
                            ExpertVocabularyFixture.PHENOTYPE_B));
            assertThat(before).hasSize(4);
            assertThat(rowsWhole()).isEqualTo(before);
            assertThat(releasesAndAudit()).isEqualTo(releasesBefore);
        });

        assertThat(rowsWhole()).isEmpty();
    }

    // ---- helpers ----

    /** The edit that swaps the last two confidence levels of a release (the fixture's high and low, appended last). */
    private static Consumer<ObjectNode> swappingTheTwoLevels() {
        return file -> {
            ArrayNode levels = (ArrayNode) file.get("confidenceLevels");
            int first = levels.size() - 2;
            JsonNode high = levels.get(first);
            JsonNode low = levels.get(first + 1);
            levels.set(first, low);
            levels.set(first + 1, high);
        };
    }

    /** The edit that takes {@code TEST_PHENOTYPE_B} out of the phenotypes and lists it last among the levels. */
    private static Consumer<ObjectNode> movingPhenotypeBIntoTheLevels() {
        return file -> {
            ArrayNode phenotypes = (ArrayNode) file.get("phenotypes");
            for (int i = phenotypes.size() - 1; i >= 0; i--) {
                if (phenotypes.get(i).get("code").asString().equals(ExpertVocabularyFixture.PHENOTYPE_B)) {
                    phenotypes.remove(i);
                }
            }
            ((ArrayNode) file.get("confidenceLevels"))
                    .addObject()
                    .put("code", ExpertVocabularyFixture.PHENOTYPE_B)
                    .put("label", "Test level from phenotype B (test only)")
                    .put("active", true);
        };
    }

    /** The expert-vocabulary releases stored and their audit rows, counted. */
    private String releasesAndAudit() {
        return jdbc.sql("""
                        SELECT (SELECT count(*) FROM reference_release WHERE kind = 'EXPERT_VOCABULARY') || '/'
                               || (SELECT count(*) FROM audit_event
                                    WHERE action = 'REFERENCE_RELEASE_LOADED' AND diff->>'kind' = 'EXPERT_VOCABULARY')
                        """).query(String.class).single();
    }

    private static Consumer<ObjectNode> contentChange() {
        return ExpertVocabularyFixture.phenotype(
                        ExpertVocabularyFixture.PHENOTYPE_A, entry -> entry.put("label", RELABELLED))
                .andThen(ExpertVocabularyFixture.level(
                        ExpertVocabularyFixture.HIGH, entry -> entry.put("label", HIGH_RELABELLED)));
    }

    /** The four rows after the creation release {@code created}, as {@link #rowsWhole} writes them. */
    private static List<String> afterCreation(int created) {
        List<String> rows = new ArrayList<>();
        rows.add("expert_confidence|TEST_CONFIDENCE_HIGH|Test confidence high (test only)|0|true|r" + created);
        rows.add("expert_confidence|TEST_CONFIDENCE_LOW|Test confidence low (test only)|1|true|r" + created);
        rows.add("expert_phenotype|TEST_PHENOTYPE_A|Test phenotype A (test only)|Test class label (test only)|ESBL"
                + "|true|r" + created);
        rows.add("expert_phenotype|TEST_PHENOTYPE_B|Test phenotype B (test only)|Test class label (test only)|-|true|r"
                + created);
        return rows;
    }

    /** The four rows after the content change {@code changed} over the creation {@code created}. */
    private static List<String> afterContentChange(int created, int changed) {
        List<String> rows = new ArrayList<>();
        rows.add("expert_confidence|TEST_CONFIDENCE_HIGH|" + HIGH_RELABELLED + "|0|true|r" + changed);
        rows.add("expert_confidence|TEST_CONFIDENCE_LOW|Test confidence low (test only)|1|true|r" + created);
        rows.add("expert_phenotype|TEST_PHENOTYPE_A|" + RELABELLED + "|Test class label (test only)|ESBL|true|r"
                + changed);
        rows.add("expert_phenotype|TEST_PHENOTYPE_B|Test phenotype B (test only)|Test class label (test only)|-|true|r"
                + created);
        return rows;
    }

    /** Both tables' rows whole, content and stamp: the levels, then the phenotypes, each by code. */
    private List<String> rowsWhole() {
        List<String> rows = new ArrayList<>(jdbc.sql("""
                        SELECT 'expert_confidence|' || c.code || '|' || c.label || '|' || c.display_order || '|'
                               || c.active || '|r' || coalesce(r.release::text, '-')
                          FROM expert_confidence c LEFT JOIN reference_release r ON r.id = c.release_id ORDER BY c.code
                        """).query(String.class).list());
        rows.addAll(jdbc.sql("""
                        SELECT 'expert_phenotype|' || p.code || '|' || p.label || '|' || p.antibiotic_class_label || '|'
                               || coalesce(p.relates_to_marker, '-') || '|' || p.active || '|r'
                               || coalesce(r.release::text, '-')
                          FROM expert_phenotype p LEFT JOIN reference_release r ON r.id = p.release_id ORDER BY p.code
                        """).query(String.class).list());
        return rows;
    }

    private String auditCounts(int release) {
        return jdbc.sql("""
                        SELECT (diff->>'added') || '/' || (diff->>'changed') || '/' || (diff->>'retired')
                          FROM audit_event
                         WHERE action = 'REFERENCE_RELEASE_LOADED' AND diff->>'kind' = 'EXPERT_VOCABULARY'
                               AND (diff->>'release')::int = :release
                        """).param("release", release).query(String.class).single();
    }
}
