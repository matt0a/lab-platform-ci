package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.config.ReferenceCodes;
import gy.gov.moh.nphrl.labplatform.config.ReferenceCodes.CodeKind;
import gy.gov.moh.nphrl.labplatform.config.ReferenceCodes.CodeSystem;
import gy.gov.moh.nphrl.labplatform.config.ReferenceCodes.Resolution;
import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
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
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The code maps as data, through {@link ReferenceCodes} (main-application plan, stage 6, 5e (g); step M6.8,
 * "ReferenceCodesIT"), on the isolation tests' shared database. Release 1 of the code maps ships (decision D347): each of
 * the 17 antibiotic codes is its own WHONET code, both ways; the first case reads it as the startup load stored it.
 * Every other case builds its releases on top of it with {@link ConfigTree#addRelease} from {@link CodeMapsFixture}'s
 * test-only spellings (antibiotic spellings in {@value CodeMapsFixture#TREE_SYSTEM}, beside the shipped WHONET rows),
 * loaded inside one rolled-back transaction ({@link ReferenceReleaseTx}). Release numbers are read from the tree (k is
 * the tree's current code-map release, 1 today), ids from the table, and the shipped rows from the shipped file by a
 * plain JSON parser.
 */
@ExtendWith(OutputCaptureExtension.class)
class ReferenceCodesIT extends DepartmentIsolationIT {

    private static final String NOTE = "A note-only code-maps release of ReferenceCodesIT (test only).";

    private static final Path SHIPPED = Path.of("src/main/resources/config/reference/code-maps.json");

    private static final Path ANTIBIOTICS = Path.of("src/main/resources/config/antibiotics.json");

    private static final JsonMapper PLAIN = JsonMapper.builder().build();

    private static final CodeSystem FIXTURE = CodeSystem.valueOf(CodeMapsFixture.TREE_SYSTEM);

    @Autowired
    private ReferenceCodes codes;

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

    /**
     * Decision D347: the shipped release 1, stored by the startup load, is the current code-map release; each of the 17
     * antibiotics of the antibiotic list resolves from its own code as its WHONET code (in any spelling the
     * normalisation folds together), and its WHONET code going out is its own code. Nothing else is mapped: another code
     * system or kind gives nothing. The file holds exactly one entry per antibiotic of the list, in the list's order.
     */
    @Test
    void theShippedReleaseMapsEachAntibioticToItsOwnWhonetCode() throws IOException {
        JsonNode file = PLAIN.readTree(Files.readString(SHIPPED));
        List<String> antibiotics = new ArrayList<>();
        PLAIN.readTree(Files.readString(ANTIBIOTICS))
                .get("antibiotics")
                .forEach(antibiotic -> antibiotics.add(antibiotic.get("code").asString()));
        List<String> mapped = new ArrayList<>();
        for (JsonNode entry : file.get("maps")) {
            assertThat(entry.get("codeKind").asString()).isEqualTo("ANTIBIOTIC");
            assertThat(entry.get("codeSystem").asString()).isEqualTo("WHONET");
            assertThat(entry.get("direction").asString()).isEqualTo("BOTH");
            assertThat(entry.get("externalValue").asString())
                    .isEqualTo(entry.get("platformCode").asString());
            mapped.add(entry.get("platformCode").asString());
        }
        assertThat(antibiotics).hasSize(17);
        assertThat(mapped).as("one entry per antibiotic, in the list's order").containsExactlyElementsOf(antibiotics);
        assertThat(file.at("/x-release/number").intValue()).isEqualTo(1);
        assertThat(file.at("/x-release/confirmed").booleanValue())
                .as("not yet confirmed")
                .isFalse();
        assertThat(file.at("/x-release/approvedByRole").asString()).isEqualTo("BIOINFORMATICS_OFFICER");

        UUID release = storedRelease(1);
        assertThat(count("SELECT count(*) FROM reference_release WHERE kind = 'CODE_MAPS'"))
                .as("the shipped release only")
                .isOne();
        assertThat(codes.currentMapRelease()).isEqualTo(release);
        for (String code : antibiotics) {
            assertThat(codes.resolve(CodeKind.ANTIBIOTIC, CodeSystem.WHONET, code))
                    .as(code)
                    .isEqualTo(new Resolution.Mapped(code, release));
            assertThat(codes.resolve(
                            CodeKind.ANTIBIOTIC, CodeSystem.WHONET, " " + code.toLowerCase(java.util.Locale.ROOT)))
                    .as("%s, folded", code)
                    .isEqualTo(new Resolution.Mapped(code, release));
            assertThat(codes.external(CodeKind.ANTIBIOTIC, CodeSystem.WHONET, code))
                    .as(code)
                    .contains(code);
            assertThat(codes.resolve(CodeKind.ANTIBIOTIC, CodeSystem.DISALAB, code))
                    .as("%s in another system", code)
                    .isEqualTo(new Resolution.Unmapped());
            assertThat(codes.resolve(CodeKind.ORGANISM, CodeSystem.WHONET, code))
                    .as("%s as another kind", code)
                    .isEqualTo(new Resolution.Unmapped());
        }
        assertThat(rowsOf(1)).hasSize(17);
    }

    /** Mapped: the base release maps AMP's test spelling, in every spelling the normalisation folds together. */
    @Test
    void aMappedValueResolvesThroughTheNormalisation(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        int k = CodeMapsFixture.currentNumber(tree);
        tree.addRelease("code-maps", CodeMapsFixture.base());

        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            UUID release = storedRelease(k + 1);

            assertThat(codes.currentMapRelease()).isEqualTo(release);
            for (String spelling : List.of(
                    "TST-AMP",
                    "tst-amp",
                    "  Tst-Amp ",
                    "TST\u2013AMP",
                    "TST\u2011AMP",
                    "TST-A\u200BMP",
                    "\uFF34ST-AMP")) {
                assertThat(codes.resolve(CodeKind.ANTIBIOTIC, FIXTURE, spelling))
                        .as("spelling %s", spelling.length())
                        .isEqualTo(new Resolution.Mapped("AMP", release));
            }
            assertThat(codes.resolve(CodeKind.ORGANISM, CodeSystem.VITEK_NAME, "test ORGANISM name a (TEST ONLY)"))
                    .isEqualTo(new Resolution.Mapped("ESCHERICHIA_COLI", release));
            assertThat(codes.resolve(CodeKind.ANTIBIOTIC, CodeSystem.WHONET, "AMP"))
                    .as("the shipped row, carried into the new release")
                    .isEqualTo(new Resolution.Mapped("AMP", release));
        });
    }

    /** Unmapped: an unknown value, another system or kind, null, and a value that normalises to nothing. */
    @Test
    void anythingTheCurrentReleaseDoesNotMapInwardIsUnmapped(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        tree.addRelease("code-maps", CodeMapsFixture.base());
        Resolution unmapped = new Resolution.Unmapped();

        transactions.rollbackAfter(() -> {
            transactions.load(tree);

            assertThat(codes.resolve(CodeKind.ANTIBIOTIC, FIXTURE, "TST-NOT-MAPPED"))
                    .isEqualTo(unmapped);
            assertThat(codes.resolve(CodeKind.ANTIBIOTIC, CodeSystem.WHONET, CodeMapsFixture.AMP_VALUE))
                    .as("another code system")
                    .isEqualTo(unmapped);
            assertThat(codes.resolve(CodeKind.ORGANISM, FIXTURE, CodeMapsFixture.AMP_VALUE))
                    .as("another code kind")
                    .isEqualTo(unmapped);
            assertThat(codes.resolve(CodeKind.ANTIBIOTIC, FIXTURE, null)).isEqualTo(unmapped);
            assertThat(codes.resolve(CodeKind.ANTIBIOTIC, FIXTURE, " \u200B ")).isEqualTo(unmapped);
            assertThat(codes.resolve(CodeKind.ANTIBIOTIC, FIXTURE, "AMP"))
                    .as("the platform code itself is no outside value in a system that does not map it so")
                    .isEqualTo(unmapped);
        });
    }

    /**
     * Inactive: an organisms release retires MORGANELLA_MORGANII, and a code-map release maps a test spelling to it; the
     * spelling resolves as {@code Inactive} with the code-map release's id (a map to a retired code is accepted: Erratum 1
     * to 5e, E22's fault 2 for M6.8), while an active code of the same release resolves as {@code Mapped}. (An organism,
     * not an antibiotic: the current culture form may use active antibiotics only, so a retired LNZ refuses the load,
     * while the forms' organism check asks only that the code exist, M6.5.)
     */
    @Test
    void aMapToAPlatformCodeRetiredInItsListResolvesAsInactive(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        int k = CodeMapsFixture.currentNumber(tree);
        tree.addRelease("organisms", retiring("organisms", "MORGANELLA_MORGANII"))
                .addRelease(
                        "code-maps",
                        CodeMapsFixture.base()
                                .andThen(CodeMapsFixture.adding(
                                        "ORGANISM", "WHONET", "TST-MMO", "MORGANELLA_MORGANII", "BOTH")));

        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            UUID release = storedRelease(k + 1);

            assertThat(codes.resolve(CodeKind.ORGANISM, CodeSystem.WHONET, "tst-mmo"))
                    .isEqualTo(new Resolution.Inactive("MORGANELLA_MORGANII", release));
            assertThat(codes.external(CodeKind.ORGANISM, CodeSystem.WHONET, "MORGANELLA_MORGANII"))
                    .as("a retired code keeps its outside code")
                    .contains("TST-MMO");
            assertThat(codes.resolve(CodeKind.ANTIBIOTIC, FIXTURE, "tst-cip"))
                    .isEqualTo(new Resolution.Mapped("CIP", release));
        });
    }

    /**
     * Outbound: a platform code's outside code is the release's own spelling, from an entry that maps outward, per code
     * system; an inward-only entry gives none, and an outward-only entry does not resolve inward.
     */
    @Test
    void theOutsideCodeOfAPlatformCodeComesFromAnEntryThatMapsOutward(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        tree.addRelease(
                "code-maps",
                CodeMapsFixture.base()
                        .andThen(CodeMapsFixture.adding(
                                "ORGANISM", "WHONET", "Tst-Outward-Code", "ESCHERICHIA_COLI", "OUTBOUND")));

        transactions.rollbackAfter(() -> {
            transactions.load(tree);

            assertThat(codes.external(CodeKind.ANTIBIOTIC, FIXTURE, "CIP")).contains("TST-CIP");
            assertThat(codes.external(CodeKind.ANTIBIOTIC, CodeSystem.WHONET, "CIP"))
                    .as("the shipped WHONET code, in its own system")
                    .contains("CIP");
            assertThat(codes.external(CodeKind.ANTIBIOTIC, CodeSystem.VITEK_CODE, "CIP"))
                    .isEmpty();
            assertThat(codes.external(CodeKind.ANTIBIOTIC, FIXTURE, null)).isEmpty();
            assertThat(codes.external(CodeKind.ORGANISM, CodeSystem.WHONET, "ESCHERICHIA_COLI"))
                    .as("the release's spelling, not its normalised form")
                    .contains("Tst-Outward-Code");
            assertThat(codes.external(CodeKind.ORGANISM, CodeSystem.VITEK_NAME, "ESCHERICHIA_COLI"))
                    .as("an inward-only entry has no outside code")
                    .isEmpty();
            assertThat(codes.resolve(CodeKind.ORGANISM, CodeSystem.WHONET, "Tst-Outward-Code"))
                    .as("an outward-only entry does not resolve inward")
                    .isEqualTo(new Resolution.Unmapped());
        });
    }

    /**
     * Unit M6-U3's code review round 1, finding 2 (plan M6.8's two keys): two outward-only maps may share one outside
     * value (two platform codes sent out under one outside code). The release loads (the inward key does not cover
     * them), each platform code goes out as its own spelling, the value resolves to nothing inward, and the counts see
     * two entries: release k+1 counts the base's 4 and these 2 as added, and a note-only release k+2 counts nothing.
     */
    @Test
    void twoOutwardOnlyMapsSharingOneOutsideValueAreStoredAndCountedApart(@TempDir Path temp) throws IOException {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        int k = CodeMapsFixture.currentNumber(tree);
        int shipped = shippedRows();
        tree.addRelease(
                        "code-maps",
                        CodeMapsFixture.base()
                                .andThen(CodeMapsFixture.adding(
                                        "ORGANISM", "WHONET", "TST-SHARED-OUT", "ESCHERICHIA_COLI", "OUTBOUND"))
                                .andThen(CodeMapsFixture.adding(
                                        "ORGANISM", "WHONET", "tst-shared-out", "KLEBSIELLA_PNEUMONIAE", "OUTBOUND")))
                .addRelease("code-maps", MarkersFixture.noteOnly(NOTE));

        transactions.rollbackAfter(() -> {
            transactions.load(tree);

            assertThat(codes.external(CodeKind.ORGANISM, CodeSystem.WHONET, "ESCHERICHIA_COLI"))
                    .contains("TST-SHARED-OUT");
            assertThat(codes.external(CodeKind.ORGANISM, CodeSystem.WHONET, "KLEBSIELLA_PNEUMONIAE"))
                    .contains("tst-shared-out");
            assertThat(codes.resolve(CodeKind.ORGANISM, CodeSystem.WHONET, "TST-SHARED-OUT"))
                    .as("outward-only maps do not resolve inward")
                    .isEqualTo(new Resolution.Unmapped());
            assertThat(rowsOf(k + 1)).hasSize(shipped + 6);
            assertThat(auditCounts(k + 1)).isEqualTo("6/0/0");
            assertThat(auditCounts(k + 2)).isEqualTo("0/0/0");
        });
    }

    /**
     * Unit M6-U3's code review confirm round, finding 2: an outward-only map is the one outward map of its platform code,
     * so a revised outside code for that platform code (here a test WHONET-style organism code) is one change: release
     * k+2 counts 0 added, 1 changed, 0 left out, and the platform code goes out with its new code. An inward map's new
     * platform code is still a change too (the skipped-release case's k+4).
     */
    @Test
    void aRevisedOutsideCodeOfAnOutwardOnlyMapCountsAsOneChange(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        int k = CodeMapsFixture.currentNumber(tree);
        tree.addRelease(
                        "code-maps",
                        CodeMapsFixture.base()
                                .andThen(CodeMapsFixture.adding(
                                        "ORGANISM", "WHONET", "TST-OUT-1", "ESCHERICHIA_COLI", "OUTBOUND")))
                .addRelease("code-maps", CodeMapsFixture.revaluing("TST-OUT-1", "TST-OUT-2"));

        transactions.rollbackAfter(() -> {
            transactions.load(tree);

            assertThat(auditCounts(k + 1)).isEqualTo("5/0/0");
            assertThat(auditCounts(k + 2)).isEqualTo("0/1/0");
            assertThat(codes.external(CodeKind.ORGANISM, CodeSystem.WHONET, "ESCHERICHIA_COLI"))
                    .contains("TST-OUT-2");
        });
    }

    /** Two outside values map to one platform code. */
    @Test
    void twoOutsideValuesResolveToOnePlatformCode(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        int k = CodeMapsFixture.currentNumber(tree);
        tree.addRelease(
                "code-maps",
                CodeMapsFixture.base()
                        .andThen(CodeMapsFixture.adding(
                                "ORGANISM",
                                "VITEK_NAME",
                                "Test organism name B (test only)",
                                "ESCHERICHIA_COLI",
                                "INBOUND")));

        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            UUID release = storedRelease(k + 1);

            assertThat(codes.resolve(CodeKind.ORGANISM, CodeSystem.VITEK_NAME, CodeMapsFixture.ECOLI_NAME))
                    .isEqualTo(new Resolution.Mapped("ESCHERICHIA_COLI", release));
            assertThat(codes.resolve(CodeKind.ORGANISM, CodeSystem.VITEK_NAME, "Test organism name B (test only)"))
                    .isEqualTo(new Resolution.Mapped("ESCHERICHIA_COLI", release));
        });
    }

    /**
     * A row removed in a later release no longer resolves: release k+2 leaves out AMP's test map; the value is then
     * unmapped and AMP has no outside code in that system (its shipped WHONET code stays), while release k+1's rows still
     * hold it. Release k+1 counts 4 added (against the shipped release); release k+2 counts 0 added, 0 changed and 1
     * left out (the audit row's {@code retired}). No "leaves out" refusal (5e (a)).
     */
    @Test
    void aRowRemovedInALaterReleaseNoLongerResolves(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        int k = CodeMapsFixture.currentNumber(tree);
        tree.addRelease("code-maps", CodeMapsFixture.base())
                .addRelease("code-maps", CodeMapsFixture.removing(CodeMapsFixture.AMP_VALUE));

        transactions.rollbackAfter(() -> {
            transactions.load(tree);

            assertThat(codes.resolve(CodeKind.ANTIBIOTIC, FIXTURE, CodeMapsFixture.AMP_VALUE))
                    .isEqualTo(new Resolution.Unmapped());
            assertThat(codes.external(CodeKind.ANTIBIOTIC, FIXTURE, "AMP")).isEmpty();
            assertThat(codes.external(CodeKind.ANTIBIOTIC, CodeSystem.WHONET, "AMP"))
                    .contains("AMP");
            assertThat(fixturePlatformCodesOf(k + 1)).containsExactly("AMP", "CIP", "ESCHERICHIA_COLI", "GEN");
            assertThat(fixturePlatformCodesOf(k + 2)).containsExactly("CIP", "ESCHERICHIA_COLI", "GEN");
            assertThat(auditCounts(k + 1)).isEqualTo("4/0/0");
            assertThat(auditCounts(k + 2)).isEqualTo("0/0/1");
        });
    }

    /**
     * A note-only code-map release resolves exactly as before (the same platform code, now by the new release, whose
     * rows are a copy of the old: the shipped 17 and the base's 4), and its audit row counts 0 added, 0 changed and 0 left
     * out (5e (a)).
     */
    @Test
    void aNoteOnlyReleaseResolvesAsBeforeAndCountsNothing(@TempDir Path temp) throws IOException {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        int k = CodeMapsFixture.currentNumber(tree);
        int shipped = shippedRows();
        tree.addRelease("code-maps", CodeMapsFixture.base()).addRelease("code-maps", MarkersFixture.noteOnly(NOTE));

        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            UUID release = storedRelease(k + 2);

            assertThat(codes.currentMapRelease()).isEqualTo(release);
            assertThat(codes.resolve(CodeKind.ANTIBIOTIC, FIXTURE, CodeMapsFixture.GEN_VALUE))
                    .isEqualTo(new Resolution.Mapped("GEN", release));
            assertThat(rowsOf(k + 2)).isEqualTo(rowsOf(k + 1)).hasSize(shipped + 4);
            assertThat(auditCounts(k + 2)).isEqualTo("0/0/0");
        });
    }

    /**
     * A start that skips a release, all in one load: release k+1 the base, k+2 removes one map row, k+3 note-only, and
     * k+4 repoints one value (changed), and adds one (added). The removed row no longer resolves; each release counts
     * against the one before it (k+1: the base's 4 added against the shipped release; k+2: 1 left out; k+3: nothing;
     * k+4: 1 added, 1 changed); each holds its own full set, the shipped rows included.
     */
    @Test
    void aStartThatSkipsAReleaseCountsEachReleaseAgainstTheOneBefore(@TempDir Path temp) throws IOException {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        int k = CodeMapsFixture.currentNumber(tree);
        int shipped = shippedRows();
        tree.addRelease("code-maps", CodeMapsFixture.base())
                .addRelease("code-maps", CodeMapsFixture.removing(CodeMapsFixture.GEN_VALUE))
                .addRelease("code-maps", MarkersFixture.noteOnly(NOTE))
                .addRelease(
                        "code-maps",
                        CodeMapsFixture.repointing(CodeMapsFixture.CIP_VALUE, "NOR", "BOTH")
                                .andThen(CodeMapsFixture.adding(
                                        "ORGANISM",
                                        "VITEK_NAME",
                                        "Test organism name C (test only)",
                                        "KLEBSIELLA_PNEUMONIAE",
                                        "INBOUND")));

        transactions.rollbackAfter(() -> {
            transactions.load(tree);

            assertThat(codes.resolve(CodeKind.ANTIBIOTIC, FIXTURE, CodeMapsFixture.GEN_VALUE))
                    .isEqualTo(new Resolution.Unmapped());
            assertThat(auditCounts(k + 1)).isEqualTo("4/0/0");
            assertThat(auditCounts(k + 2)).isEqualTo("0/0/1");
            assertThat(auditCounts(k + 3)).isEqualTo("0/0/0");
            assertThat(auditCounts(k + 4)).isEqualTo("1/1/0");
            assertThat(rowsOf(k + 3)).isEqualTo(rowsOf(k + 2)).hasSize(shipped + 3);
            assertThat(rowsOf(k + 4)).hasSize(shipped + 4);
            assertThat(fixturePlatformCodesOf(k + 1)).contains("GEN");
            assertThat(codes.resolve(CodeKind.ANTIBIOTIC, FIXTURE, CodeMapsFixture.CIP_VALUE))
                    .isEqualTo(new Resolution.Mapped("NOR", storedRelease(k + 4)));
        });
    }

    /**
     * A code-map row changed by SQL after its release was stored: the next load of the same tree (S = N) is refused with
     * the membership message, the row not repaired, and no release or audit row written (5e (a), step 3: membership
     * rows are written only by the loader).
     */
    @Test
    void aHandEditedCodeMapRowIsRefused(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        int k = CodeMapsFixture.currentNumber(tree);
        tree.addRelease("code-maps", CodeMapsFixture.base());

        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            jdbc.sql("UPDATE reference_code_map SET platform_code = 'OXA' WHERE release_id = :release"
                            + " AND normalised_value = 'tst-amp'")
                    .param("release", storedRelease(k + 1))
                    .update();
            transactions.afterSqlEdit();
            long releasesBefore = count("SELECT count(*) FROM reference_release");
            long auditBefore = count("SELECT count(*) FROM audit_event");

            assertThatThrownBy(() -> transactions.load(tree))
                    .isInstanceOf(ConfigLoadException.class)
                    .hasMessage(ReferenceReleaseLoader.membershipDiffers(ReferenceKind.CODE_MAPS, k + 1));
            assertThat(fixturePlatformCodesOf(k + 1)).containsExactly("CIP", "ESCHERICHIA_COLI", "GEN", "OXA");
            assertThat(count("SELECT count(*) FROM reference_release")).isEqualTo(releasesBefore);
            assertThat(count("SELECT count(*) FROM audit_event")).isEqualTo(auditBefore);
        });
    }

    /**
     * {@code resolve} never logs its argument, mapped, unmapped or refused without reading a map (a marker and U+1E9E,
     * which has no plain form); nor does {@code external} (5e (g); log capture).
     */
    @Test
    void resolveNeverLogsItsArgument(CapturedOutput output, @TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        tree.addRelease(
                "code-maps",
                CodeMapsFixture.base()
                        .andThen(
                                CodeMapsFixture.adding("ANTIBIOTIC", "DISALAB", "TST-UNLOGGED-MAPPED", "OXA", "BOTH")));
        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            int before = output.getAll().length();

            codes.resolve(CodeKind.ORGANISM, CodeSystem.DISALAB, "TST-UNLOGGED-UNMAPPED");
            codes.resolve(CodeKind.ORGANISM, CodeSystem.DISALAB, "TST-UNLOGGED-REFUSED-\u1E9E");
            codes.resolve(CodeKind.ANTIBIOTIC, CodeSystem.DISALAB, "tst-unlogged-mapped");
            codes.external(CodeKind.ANTIBIOTIC, CodeSystem.DISALAB, "OXA");
            codes.external(CodeKind.ANTIBIOTIC, CodeSystem.WHONET, "TST_UNLOGGED_PLATFORM");

            assertThat(codes.resolve(CodeKind.ANTIBIOTIC, CodeSystem.DISALAB, "tst-unlogged-mapped"))
                    .as("the mapped value did resolve, so the case covers a hit too")
                    .isInstanceOf(Resolution.Mapped.class);
            assertThat(output.getAll().substring(before)).doesNotContainIgnoringCase("unlogged");
        });
    }

    // ---- helpers ----

    /** The edit that retires {@code code} in a list whose array is named {@code array} ({@code active: false}). */
    private static Consumer<ObjectNode> retiring(String array, String code) {
        return file -> {
            for (JsonNode entry : file.get(array)) {
                if (entry.get("code").asString().equals(code)) {
                    ((ObjectNode) entry).put("active", false);
                }
            }
        };
    }

    /** The number of map entries of the shipped release 1, read from the file. */
    private static int shippedRows() throws IOException {
        return PLAIN.readTree(Files.readString(SHIPPED)).get("maps").size();
    }

    private long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    private UUID storedRelease(int release) {
        return jdbc.sql("SELECT id FROM reference_release WHERE kind = 'CODE_MAPS' AND release = :release")
                .param("release", release)
                .query(UUID.class)
                .single();
    }

    /**
     * The platform codes of code-map release {@code release}, ordered, of the fixture's rows only: every row but the
     * shipped release's antibiotic WHONET rows (no fixture of this class maps an antibiotic in WHONET).
     */
    private List<String> fixturePlatformCodesOf(int release) {
        return jdbc.sql("""
                        SELECT m.platform_code FROM reference_code_map m JOIN reference_release r ON r.id = m.release_id
                         WHERE r.kind = 'CODE_MAPS' AND r.release = :release
                           AND NOT (m.code_kind = 'ANTIBIOTIC' AND m.code_system = 'WHONET') ORDER BY 1
                        """).param("release", release).query(String.class).list();
    }

    /** Every row of code-map release {@code release} but its ids, ordered. */
    private List<String> rowsOf(int release) {
        return jdbc.sql("""
                        SELECT concat_ws('|', m.code_kind, m.code_system, m.external_value, m.normalised_value,
                                         m.platform_code, m.direction)
                          FROM reference_code_map m JOIN reference_release r ON r.id = m.release_id
                         WHERE r.kind = 'CODE_MAPS' AND r.release = :release ORDER BY 1
                        """).param("release", release).query(String.class).list();
    }

    /** The audit row's {@code added/changed/retired} of code-map release {@code release}. */
    private String auditCounts(int release) {
        return jdbc.sql("""
                        SELECT (diff->>'added') || '/' || (diff->>'changed') || '/' || (diff->>'retired')
                          FROM audit_event
                         WHERE action = 'REFERENCE_RELEASE_LOADED' AND diff->>'kind' = 'CODE_MAPS'
                               AND (diff->>'release')::int = :release
                        """).param("release", release).query(String.class).single();
    }
}
