package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.internal.ReferenceFields.Row;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The declared reference table, row by row (main-application plan, stage 6, 5e (a), "References between code lists",
 * added by Erratum 1 to 5e, E22; step M6.4b): two cases for every row {@link ReferenceFields#ROWS} declares.
 *
 * <ul>
 *   <li><b>The declaration case:</b> the tree is two releases of the referring kind ahead of the database; release k+1
 *       puts an unknown code in the row's field of one entry, and release k+2, the current one, puts back a valid one.
 *       The load is refused with the cross-kind message naming release k+1, the row's field and its target list. The
 *       field is named in the message, so a fixture that put the code in another declared field could not pass for
 *       this row; and the current release is valid, so a check run on the current release only lets the load through.
 *   <li><b>The target-list case:</b> one release puts in the field a code that exists only in the wrong list (the other
 *       list of the same kind, E22's "wrong list"; for rows 4 and 5, M6.6, a screening test's code, E22's "wrong
 *       kind"), and is refused with the same message.
 * </ul>
 *
 * <p>Rows 4 and 5 (M6.6) build on the test-only screening tests and vocabulary ({@link ScreeningTestsFixture},
 * {@link ExpertVocabularyFixture}): no screening-tests file ships and the shipped vocabulary is empty.
 *
 * <p>A row added to the table without its fixture here fails the parameter source by name, so each later step that
 * declares rows (M6.6, M6.7, M6.8) adds their fixtures. Shares the isolation tests' database, where release 1 of each
 * kind is stored: every load runs inside one rolled-back transaction ({@link ReferenceReleaseTx}), and every release
 * number is read from the tree. Plain reference data: organism and group codes and resistance markers only (D51, D73,
 * D75).
 */
class ReferenceFieldsIT extends DepartmentIsolationIT {

    /** A code that no list of any kind holds. */
    private static final String UNKNOWN = "NO_SUCH_CODE";

    /**
     * What a row's cases write: {@code put} writes one code into the row's field of one entry of the referring kind's
     * file; {@code valid} is a code the target list holds (the current release of the declaration case); {@code wrong}
     * a code that exists only in another list (E22's "wrong list" for the other list of the same kind, "wrong kind" for
     * a list of another kind); {@code setup} prepares the tree before either case's releases (for a wrong code of
     * another kind, the release that puts it in its list).
     */
    record Fixture(
            Function<String, java.util.function.Consumer<ObjectNode>> put,
            String valid,
            String wrong,
            java.util.function.Consumer<ConfigTree> setup) {

        Fixture(Function<String, java.util.function.Consumer<ObjectNode>> put, String valid, String wrong) {
            this(put, valid, wrong, tree -> {});
        }
    }

    /** One fixture per declared row (rows 1 to 3 from M6.4b, rows 4 and 5 from M6.6). */
    private static final Map<Row, Fixture> FIXTURES = Map.of(
            ReferenceFields.ORGANISM_GROUP_CODE,
            new Fixture(
                    code -> organismField("MORGANELLA_MORGANII", "groupCode", code),
                    "ENTEROBACTERALES",
                    "ESCHERICHIA_COLI"),
            ReferenceFields.ORGANISM_REPLACED_BY,
            new Fixture(
                    code -> organismField("MORGANELLA_MORGANII", "replacedBy", code),
                    "OTHER_ORGANISM",
                    "ENTEROBACTERALES"),
            ReferenceFields.MARKER_ELIGIBLE_GROUPS,
            new Fixture(code -> eligibleGroupsOf("VRE", code), "E_FAECALIS_FAECIUM", "ENTEROCOCCUS_FAECALIS"),
            // Row 4 (M6.6), on the test-only screening tests (no screening-tests file ships): screen A's marker. Wrong
            // kind: screen B's own code, a screening test's code in the same release's list and no marker's.
            ReferenceFields.SCREEN_TEST_RELATES_TO_MARKER,
            new Fixture(
                    code -> ScreeningTestsFixture.ensured()
                            .andThen(ScreeningTestsFixture.entry(
                                    ScreeningTestsFixture.SCREEN_A, entry -> entry.put("relatesToMarker", code))),
                    "ESBL",
                    ScreeningTestsFixture.SCREEN_B),
            // Row 5 (M6.6), on the test-only vocabulary (the shipped release is empty): phenotype A's marker. Wrong
            // kind: a screening test's code, stored by a screening-tests release of the same load (that kind loads
            // first, ReferenceKind's order) and no marker's.
            ReferenceFields.EXPERT_PHENOTYPE_RELATES_TO_MARKER,
            new Fixture(
                    code -> ExpertVocabularyFixture.ensured()
                            .andThen(ExpertVocabularyFixture.phenotype(
                                    ExpertVocabularyFixture.PHENOTYPE_A, entry -> entry.put("relatesToMarker", code))),
                    "ESBL",
                    ScreeningTestsFixture.SCREEN_B,
                    tree -> tree.addRelease("screening-tests", ScreeningTestsFixture.ensured())));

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

    static Stream<Arguments> declaredRows() {
        return ReferenceFields.ROWS.stream()
                .map(row -> Arguments.of(
                        row.field() + " of " + row.referring(),
                        row,
                        Objects.requireNonNull(FIXTURES.get(row), () -> "No fixture for the declared row " + row)));
    }

    /** Release k+1 holds an unknown code in the row's field; release k+2, the current one, is valid: refused at k+1. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("declaredRows")
    void anUnknownCodeInAnUnseenIntermediateReleaseIsRefusedNamingThatRelease(
            String name, Row row, Fixture fixture, @TempDir Path temp) {
        String stem = row.kind().fileStem();
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        fixture.setup().accept(tree);
        int current = currentNumber(tree, row.kind());
        tree.addRelease(stem, fixture.put().apply(UNKNOWN))
                .addRelease(stem, fixture.put().apply(fixture.valid()));
        List<Integer> before = releaseNumbers(row.kind());

        transactions.rollbackAfter(() -> assertThatThrownBy(() -> transactions.load(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseLoader.unknownReference(
                        row.kind(), current + 1, UNKNOWN, row.field(), row.target())));

        assertThat(releaseNumbers(row.kind())).isEqualTo(before);
    }

    /** A code that exists only in the other list of the same kind: refused, naming the field and the target list. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("declaredRows")
    void aCodeOfTheWrongListIsRefused(String name, Row row, Fixture fixture, @TempDir Path temp) {
        String stem = row.kind().fileStem();
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        fixture.setup().accept(tree);
        int current = currentNumber(tree, row.kind());
        tree.addRelease(stem, fixture.put().apply(fixture.wrong()));
        List<Integer> before = releaseNumbers(row.kind());

        transactions.rollbackAfter(() -> assertThatThrownBy(() -> transactions.load(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseLoader.unknownReference(
                        row.kind(), current + 1, fixture.wrong(), row.field(), row.target())));

        assertThat(releaseNumbers(row.kind())).isEqualTo(before);
    }

    // ---- the fixtures' edits ----

    /** Sets {@code field} of the organism {@code code} to {@code value}. */
    private static java.util.function.Consumer<ObjectNode> organismField(String code, String field, String value) {
        return file -> {
            for (JsonNode entry : file.get("organisms")) {
                if (entry.get("code").asString().equals(code)) {
                    ((ObjectNode) entry).put(field, value);
                }
            }
        };
    }

    /** Sets the eligible groups of the marker {@code code} to the one group {@code value}. */
    private static java.util.function.Consumer<ObjectNode> eligibleGroupsOf(String code, String value) {
        return file -> {
            for (JsonNode entry : file.get("markers")) {
                if (entry.get("code").asString().equals(code)) {
                    ArrayNode groups = ((ObjectNode) entry).putArray("eligibleGroups");
                    groups.add(value);
                }
            }
        };
    }

    /**
     * The release number of the tree's current file of {@code kind} (read from the tree, never written in a test); 0
     * when the tree has no file of the kind (screening tests, from M6.6: no file ships yet).
     */
    private static int currentNumber(ConfigTree tree, ReferenceKind kind) {
        String current = ReferenceReleaseReader.currentFile(kind);
        return Files.exists(tree.path(current))
                ? tree.read(current).at("/x-release/number").intValue()
                : 0;
    }

    private List<Integer> releaseNumbers(ReferenceKind kind) {
        return jdbc.sql("SELECT release FROM reference_release WHERE kind = :kind ORDER BY release")
                .param("kind", kind.name())
                .query(Integer.class)
                .list();
    }
}
