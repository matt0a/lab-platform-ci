package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.ReleaseFile;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@link ReferenceTextScan} (main-application plan, stage 6, 5e (h); step M6.1a): every text field of a release file,
 * names included, is scanned with the main-code D51 word list, and a hit refuses the file with a fixed message naming
 * the kind, the release and the field. The refused cases are shaped like the release files of the kinds they name (a
 * markers note, an organism group label, an expert wording, an antibiotic name, a card name); the scan reads every
 * text field the same way, so the shape of a kind not yet read as releases needs no reader here.
 *
 * <p>Synthetic, test-only texts. Nothing here names an antibiotic as a choice except the refused texts, which exist to
 * be refused.
 */
class ReferenceTextScanTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String CURRENT = "reference/markers.json";

    // ---- refused, naming the kind, the release and the field ----

    @Test
    void aReleaseNoteWithFirstLineIsRefused() {
        JsonNode file = json("""
                {"x-illustrative": "Illustrative values (Decision D12): a test-only release.",
                 "x-release": {"number": 2, "approvedByRole": "BIOINFORMATICS_OFFICER", "approvedOn": "2026-12-23",
                               "confirmed": false, "note": "Adds a first-line agent."},
                 "markers": []}""");

        assertRefused(file, ReferenceKind.MARKERS, 2, "/x-release/note");
    }

    @Test
    void recommendedInAnOrganismGroupLabelIsRefused() {
        JsonNode file = json("""
                {"groups": [{"code": "ENTEROBACTERALES", "label": [{"text": "Enterobacterales", "italic": true}]},
                            {"code": "TEST_GROUP", "label": [{"text": "Recommended group", "italic": false}]}]}""");

        assertRefused(file, ReferenceKind.ORGANISMS, 1, "/groups/1/label/0/text");
    }

    @Test
    void aTreatmentWordInAnExpertWordingIsRefused() {
        JsonNode file = json("""
                {"phenotypes": [{"code": "TEST_PHENOTYPE", "wording": "Treat as resistant to every agent."}]}""");

        assertRefused(file, ReferenceKind.EXPERT_VOCABULARY, 3, "/phenotypes/0/wording");
    }

    @Test
    void firstLineInAnAntibioticNameIsRefused() {
        JsonNode file = json("""
                {"antibiotics": [{"code": "CRO", "name": "Ceftriaxone (first-line)", "aware": "WATCH",
                                  "active": true}]}""");

        assertRefused(file, ReferenceKind.ANTIBIOTICS, 2, "/antibiotics/0/name");
    }

    @Test
    void recommendedInACardNameIsRefused() {
        JsonNode file = json("""
                {"cards": [{"code": "TEST_GN1", "name": "Recommended Gram-negative card", "active": true}]}""");

        assertRefused(file, ReferenceKind.CARDS, 1, "/cards/0/name");
    }

    @Test
    void theMessageNamesTheKindReleaseFieldAndFileAndRepeatsNoWording() {
        assertThat(ReferenceTextScan.refused(ReferenceKind.MARKERS, 2, "/x-release/note", CURRENT))
                .isEqualTo("Release 2 of markers holds, in /x-release/note, a word that reference data never uses"
                        + " (treatment, isolation or prescribing advice, ranking, or naming an antibiotic as a choice;"
                        + " config/reference/d51-words.txt): reference/markers.json.");
    }

    // ---- passes ----

    /**
     * Agent names, organism names, phenotype labels and codes pass: the list holds no agent or class name, and a code is
     * not a word ({@code TREAT_CODE} has no word boundary after "treat").
     */
    @Test
    void agentNamesLabelsAndCodesPass() {
        JsonNode file = json("""
                {"antibiotics": [{"code": "CRO", "name": "Ceftriaxone", "aware": "WATCH", "active": true},
                                 {"code": "VAN", "name": "Vancomycin", "aware": "WATCH", "active": true}],
                 "markers": [{"code": "ICR", "label": "Inducible clindamycin resistance"},
                             {"code": "TREAT_CODE", "label": "Carbapenem-resistant Enterobacterales"}]}""");

        assertThatCode(() -> ReferenceTextScan.scan(file, ReferenceKind.ANTIBIOTICS, 1, "antibiotics.json"))
                .doesNotThrowAnyException();
    }

    /**
     * Every text field of every shipped release file passes, history copies included (5e (a), step 1: a word-list
     * change that would refuse a published release fails CI here). In M6.1a no shipped file is of a kind read as
     * releases yet, so the reader lists none; the two lists that become releases in M6.2 and M6.3 are scanned as files
     * here already, so a later word-list change that would refuse them is caught before they are published.
     */
    @Test
    void everyTextFieldOfEveryShippedReleaseFilePasses() {
        Map<ReferenceKind, List<ReleaseFile>> shipped =
                new ReferenceReleaseReader(new PathMatchingResourcePatternResolver(), "classpath:config/").read();
        for (List<ReleaseFile> files : shipped.values()) {
            for (ReleaseFile file : files) {
                assertThatCode(() -> ReferenceTextScan.scan(file.content(), file.kind(), file.number(), file.path()))
                        .as(file.path())
                        .doesNotThrowAnyException();
            }
        }
        for (ReferenceKind kind : List.of(ReferenceKind.ANTIBIOTICS, ReferenceKind.FACILITIES)) {
            String path = ReferenceReleaseReader.currentFile(kind);
            JsonNode file = shipped(path);
            assertThatCode(() -> ReferenceTextScan.scan(file, kind, 1, path))
                    .as(path)
                    .doesNotThrowAnyException();
        }
    }

    // ---- the reader scans history copies too ----

    /**
     * In a tree two releases ahead, the history copy of release 2 holds "first-line" in its note: the reader refuses the
     * tree, naming release 2 (reader-level, no database). On a start this is step 1, before any release is processed,
     * so nothing is written.
     */
    @Test
    void theReaderScansHistoryCopiesAndRefusesNamingTheRelease(@TempDir Path temp) {
        ConfigTree tree = ReferenceReleaseReaderTest.freshMarkers(temp);
        tree.addRelease("markers", MarkersFixture.release(tree))
                .addRelease("markers", MarkersFixture.noteOnly("Marks the first-line agents."))
                .addRelease("markers", MarkersFixture.noteOnly("Third, note only."));
        String history = ReferenceReleaseReader.historyFile(ReferenceKind.MARKERS, 2);
        assertThat(tree.read(history).at("/x-release/note").asString()).contains("first-line");

        assertThatThrownBy(() ->
                        new ReferenceReleaseReader(new PathMatchingResourcePatternResolver(), tree.location()).read())
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceTextScan.refused(ReferenceKind.MARKERS, 2, "/x-release/note", history));
    }

    // ---- helpers ----

    private static void assertRefused(JsonNode file, ReferenceKind kind, int release, String field) {
        String path = "a release file";
        assertThatThrownBy(() -> ReferenceTextScan.scan(file, kind, release, path))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceTextScan.refused(kind, release, field, path));
    }

    private static ObjectNode json(String text) {
        return (ObjectNode) JSON.readTree(text);
    }

    /** A shipped configuration file, read from the source tree (as {@link ConfigTree} copies it). */
    private static JsonNode shipped(String path) {
        try {
            return JSON.readTree(Files.readString(ConfigTree.SOURCE.resolve(path), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
