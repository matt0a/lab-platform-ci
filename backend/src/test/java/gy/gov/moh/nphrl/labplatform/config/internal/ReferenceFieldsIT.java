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
 *       list of the same kind, E22's "wrong list"; for rows 4, 5, 7, 8 and 9 a code of a list of another kind, E22's
 *       "wrong kind"), and is refused with the same message.
 * </ul>
 *
 * <p>Rows 4 and 5 (M6.6) build on the test-only screening tests and vocabulary ({@link ScreeningTestsFixture},
 * {@link ExpertVocabularyFixture}): no screening-tests file ships and the shipped vocabulary is empty. Rows 6 to 10
 * (M6.7) build on the fixture cards ({@link CardsFixture}): no card release ships. Rows 7 and 9 share the field name
 * {@code antibioticCode} (E22's own table), so their messages read alike; each row's fixture puts its code where only
 * that row's values are taken from (an entry for row 7, an exclusion for row 9).
 *
 * <p>A row added to the table without its fixture here fails the parameter source by name, so each later step that
 * declares rows (M6.6, M6.7, M6.8) adds their fixtures. Shares the isolation tests' database, where release 1 of each
 * kind is stored: every load runs inside one rolled-back transaction ({@link ReferenceReleaseTx}), and every release
 * number is read from the tree. Plain reference data: organism, group, marker, antibiotic, screening-test and card codes
 * only; nothing ranks antibiotics or advises (D51, D73, D75).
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

    /**
     * The set-up of row 5 (M6.6) and rows 6 to 10 (M6.7): the test-only screening tests, stored by a screening-tests
     * release of the same load (that kind loads before the expert vocabulary and the cards, ReferenceKind's order). Row
     * 5 takes its wrong code from them; the fixture cards' screen entries name them.
     */
    private static final java.util.function.Consumer<ConfigTree> WITH_TEST_SCREENS =
            tree -> tree.addRelease("screening-tests", ScreeningTestsFixture.ensured());

    /** The set-up of rows 16 and 17 (M6.8): the fixture vocabulary, stored by a release of the same load. */
    private static final java.util.function.Consumer<ConfigTree> WITH_TEST_VOCABULARY =
            tree -> tree.addRelease("expert-vocabulary", ExpertVocabularyFixture.ensured());

    /** One fixture per declared row (rows 1 to 3 from M6.4b, rows 4 and 5 from M6.6, rows 6 to 10 from M6.7). */
    private static final Map<Row, Fixture> FIXTURES = Map.ofEntries(
            Map.entry(
                    ReferenceFields.ORGANISM_GROUP_CODE,
                    new Fixture(
                            code -> organismField("MORGANELLA_MORGANII", "groupCode", code),
                            "ENTEROBACTERALES",
                            "ESCHERICHIA_COLI")),
            Map.entry(
                    ReferenceFields.ORGANISM_REPLACED_BY,
                    new Fixture(
                            code -> organismField("MORGANELLA_MORGANII", "replacedBy", code),
                            "OTHER_ORGANISM",
                            "ENTEROBACTERALES")),
            Map.entry(
                    ReferenceFields.MARKER_ELIGIBLE_GROUPS,
                    new Fixture(code -> eligibleGroupsOf("VRE", code), "E_FAECALIS_FAECIUM", "ENTEROCOCCUS_FAECALIS")),
            // Row 4 (M6.6), on the test-only screening tests (no screening-tests file ships): screen A's marker. Wrong
            // kind: an antibiotic's code, stored by an earlier kind (antibiotics load first, ReferenceKind's order) and
            // no marker's, so a check that accepted a code of any stored list would let it through (review round 1,
            // finding 10; it was screen B's own code, which exists only in the referring file).
            Map.entry(
                    ReferenceFields.SCREEN_TEST_RELATES_TO_MARKER,
                    new Fixture(
                            code -> ScreeningTestsFixture.ensured()
                                    .andThen(ScreeningTestsFixture.entry(
                                            ScreeningTestsFixture.SCREEN_A,
                                            entry -> entry.put("relatesToMarker", code))),
                            "ESBL",
                            "AMP")),
            // Row 5 (M6.6), on the test-only vocabulary (the shipped release is empty): phenotype A's marker. Wrong
            // kind: a screening test's code, stored by a screening-tests release of the same load (that kind loads
            // first, ReferenceKind's order) and no marker's.
            Map.entry(
                    ReferenceFields.EXPERT_PHENOTYPE_RELATES_TO_MARKER,
                    new Fixture(
                            code -> ExpertVocabularyFixture.ensured()
                                    .andThen(ExpertVocabularyFixture.phenotype(
                                            ExpertVocabularyFixture.PHENOTYPE_A,
                                            entry -> entry.put("relatesToMarker", code))),
                            "ESBL",
                            ScreeningTestsFixture.SCREEN_B,
                            WITH_TEST_SCREENS)),
            // Rows 6 to 10 (M6.7), on the fixture cards (no card release ships), each in one field of TEST_GN1.
            // Row 6: its groups. Wrong list: an organism's code, of the organisms kind's other list.
            Map.entry(
                    ReferenceFields.CARD_GROUPS,
                    new Fixture(
                            code -> CardsFixture.ensured()
                                    .andThen(CardsFixture.card(
                                            CardsFixture.GN,
                                            card -> card.putArray("groups").add(code))),
                            "ENTEROBACTERALES",
                            "ESCHERICHIA_COLI",
                            WITH_TEST_SCREENS)),
            // Row 7: the antibiotic of its entry at position 1. Wrong kind: a screening test's code, no antibiotic's.
            Map.entry(
                    ReferenceFields.CARD_ENTRY_ANTIBIOTIC,
                    new Fixture(
                            code -> CardsFixture.ensured()
                                    .andThen(CardsFixture.entryAt(
                                            CardsFixture.GN, 1, entry -> entry.put("antibioticCode", code))),
                            "AMP",
                            ScreeningTestsFixture.SCREEN_B,
                            WITH_TEST_SCREENS)),
            // Row 8: the screening test of its entry at position 6. Wrong kind: an antibiotic's code, no screen's.
            Map.entry(
                    ReferenceFields.CARD_ENTRY_SCREEN_TEST,
                    new Fixture(
                            code -> CardsFixture.ensured()
                                    .andThen(CardsFixture.entryAt(
                                            CardsFixture.GN, 6, entry -> entry.put("screenTestCode", code))),
                            ScreeningTestsFixture.SCREEN_A,
                            "AMP",
                            WITH_TEST_SCREENS)),
            // Row 9: the antibiotic of its exclusion. Wrong kind: a screening test's code, no antibiotic's.
            Map.entry(
                    ReferenceFields.CARD_EXCLUSION_ANTIBIOTIC,
                    new Fixture(
                            code -> CardsFixture.ensured()
                                    .andThen(CardsFixture.firstExclusion(
                                            CardsFixture.GN, exclusion -> exclusion.put("antibioticCode", code))),
                            "AMP",
                            ScreeningTestsFixture.SCREEN_B,
                            WITH_TEST_SCREENS)),
            // Row 10: the organism of its exclusion. Wrong list: an organism group's code, of the kind's other list.
            Map.entry(
                    ReferenceFields.CARD_EXCLUSION_ORGANISM,
                    new Fixture(
                            code -> CardsFixture.ensured()
                                    .andThen(CardsFixture.firstExclusion(
                                            CardsFixture.GN, exclusion -> exclusion.put("organismCode", code))),
                            "KLEBSIELLA_PNEUMONIAE",
                            "ENTEROBACTERALES",
                            WITH_TEST_SCREENS)),
            // Rows 11 to 17 (M6.8), on test-only code-map releases over the shipped release 1 (decision D347): one map
            // of
            // the row's code kind, its outside value a test spelling, mapped inward only. Row 11. Wrong list: an
            // organism group's code, of the kind's other list.
            Map.entry(
                    ReferenceFields.CODE_MAP_ORGANISM,
                    new Fixture(codeMap("ORGANISM"), "ESCHERICHIA_COLI", "ENTEROBACTERALES")),
            // Row 12. Wrong kind: a screening test's code, stored by a release of the same load, no antibiotic's.
            Map.entry(
                    ReferenceFields.CODE_MAP_ANTIBIOTIC,
                    new Fixture(codeMap("ANTIBIOTIC"), "AMP", ScreeningTestsFixture.SCREEN_B, WITH_TEST_SCREENS)),
            // Row 13. Wrong kind: an antibiotic's code (in the facility code format too), no facility's.
            Map.entry(ReferenceFields.CODE_MAP_FACILITY, new Fixture(codeMap("FACILITY"), "GPH", "AMP")),
            // Row 14, on the fixture cards (no card release ships). Wrong kind: an antibiotic's code, no card's.
            Map.entry(
                    ReferenceFields.CODE_MAP_AST_CARD,
                    new Fixture(
                            codeMap("AST_CARD"),
                            CardsFixture.GN,
                            "AMP",
                            WITH_TEST_SCREENS.andThen(tree -> tree.addRelease("cards", CardsFixture.ensured())))),
            // Row 15. Wrong kind: an antibiotic's code, no screening test's.
            Map.entry(
                    ReferenceFields.CODE_MAP_SCREEN_TEST,
                    new Fixture(codeMap("SCREEN_TEST"), ScreeningTestsFixture.SCREEN_A, "AMP", WITH_TEST_SCREENS)),
            // Row 16, on the fixture vocabulary (the shipped release is empty). Wrong list: a code that exists only as
            // a confidence level (E22: the case an implementation checking by kind would let through).
            Map.entry(
                    ReferenceFields.CODE_MAP_EXPERT_PHENOTYPE,
                    new Fixture(
                            codeMap("EXPERT_PHENOTYPE"),
                            ExpertVocabularyFixture.PHENOTYPE_A,
                            ExpertVocabularyFixture.HIGH,
                            WITH_TEST_VOCABULARY)),
            // Row 17. Wrong list: a code that exists only as a phenotype.
            Map.entry(
                    ReferenceFields.CODE_MAP_EXPERT_CONFIDENCE,
                    new Fixture(
                            codeMap("EXPERT_CONFIDENCE"),
                            ExpertVocabularyFixture.HIGH,
                            ExpertVocabularyFixture.PHENOTYPE_A,
                            WITH_TEST_VOCABULARY)));

    /** The edit that maps one test-only outside value of {@code codeKind} to the given code (rows 11 to 17). */
    private static Function<String, java.util.function.Consumer<ObjectNode>> codeMap(String codeKind) {
        return code -> CodeMapsFixture.setting(codeKind, "WHONET", "TST-REFERENCE-VALUE", code);
    }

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
                        row.field() + " of " + row.referring() + " ("
                                + row.target().label() + ")",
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
