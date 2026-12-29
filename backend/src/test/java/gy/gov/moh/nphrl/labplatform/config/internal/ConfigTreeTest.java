package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@link ConfigTree#addRelease} (main-application plan, stage 6, step M6.0; 5e (a), "How a test makes a later
 * release"): a file operation on a copy of the real configuration, with no database. It writes the history copy byte
 * for byte, raises the release number read from the tree, writes release 1 with the test-only D12 note and no history
 * for a kind without a file, and refuses a current file without {@code x-release}: today's shipped antibiotic and
 * facility files, which carry no header until M6.2 and M6.3.
 *
 * <p>The fixture entries here are invented test codes; none names an antibiotic.
 */
class ConfigTreeTest {

    /** A kind with no shipped file (until M6.6), for the cases about a first release and its history. */
    private static final String NO_FILE_KIND = "screening-tests";

    private static final String NO_FILE = "reference/screening-tests.json";

    @Test
    void theStemsAreTheEightKindsInLoadingOrderWithTheirFiles() {
        assertThat(ConfigTree.RELEASE_STEMS)
                .containsExactly(
                        "facilities",
                        "antibiotics",
                        "organisms",
                        "markers",
                        "screening-tests",
                        "expert-vocabulary",
                        "cards",
                        "code-maps");
        assertThat(ConfigTree.RELEASE_STEMS.stream().map(ConfigTree::currentReleaseFile))
                .containsExactly(
                        "facilities.json",
                        "antibiotics.json",
                        "reference/organisms.json",
                        "reference/markers.json",
                        "reference/screening-tests.json",
                        "reference/expert-vocabulary.json",
                        "reference/cards.json",
                        "reference/code-maps.json");
        assertThat(ConfigTree.currentReleaseFile("antibiotics")).isEqualTo(ConfigFileReader.ANTIBIOTICS_FILE);
        assertThat(ConfigTree.currentReleaseFile("facilities")).isEqualTo(ConfigFileReader.FACILITIES_FILE);
        assertThat(ConfigTree.historyReleaseFile("antibiotics", 1)).isEqualTo("reference/history/antibiotics.r1.json");
        assertThat(ConfigTree.historyReleaseFile("code-maps", 12)).isEqualTo("reference/history/code-maps.r12.json");
        assertThatThrownBy(() -> ConfigTree.currentReleaseFile("antibiotic"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Not a reference kind's file stem: antibiotic");
        assertThatThrownBy(() -> ConfigTree.historyReleaseFile("markers", 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * M6.1: the stems this support uses are {@code ReferenceKind.fileStem()} of every value, in the enum's order (the
     * loading order), and the current and history files are the reader's. So the test support and the main code cannot
     * drift.
     */
    @Test
    void theStemsAreReferenceKindsFileStemsAndTheFilesAreTheReadersFiles() {
        assertThat(ConfigTree.RELEASE_STEMS)
                .containsExactlyElementsOf(Stream.of(ReferenceKind.values())
                        .map(ReferenceKind::fileStem)
                        .toList());
        for (ReferenceKind kind : ReferenceKind.values()) {
            assertThat(ConfigTree.currentReleaseFile(kind.fileStem()))
                    .as(kind.name())
                    .isEqualTo(ReferenceReleaseReader.currentFile(kind));
            assertThat(ConfigTree.historyReleaseFile(kind.fileStem(), 3))
                    .as(kind.name())
                    .isEqualTo(ReferenceReleaseReader.historyFile(kind, 3));
        }
    }

    @Test
    void aKindWithoutAFileGetsReleaseOneWithTheTestOnlyNoteAndNoHistory(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        // No file of this kind and no history (M6.1a ships config/reference/d51-words.txt, so the folder exists;
        // since M6.4 markers.json ships, so these cases use a kind with no shipped file: Erratum 2 to 5e, E35).
        assertThat(tree.path(NO_FILE)).doesNotExist();
        assertThat(tree.path("reference/history")).doesNotExist();

        tree.addRelease(
                NO_FILE_KIND, file -> file.putArray("entries").addObject().put("code", "TEST_MARKER_A"));

        ObjectNode written = tree.read(NO_FILE);
        assertThat(written.propertyNames()).containsExactly("x-illustrative", "x-release", "entries");
        assertThat(written.get("x-illustrative").asString())
                .isEqualTo(ConfigTree.FIXTURE_ILLUSTRATIVE_NOTE)
                .contains("Decision D12");
        ObjectNode header = (ObjectNode) written.get("x-release");
        assertThat(header.propertyNames())
                .containsExactly("number", "approvedByRole", "approvedOn", "confirmed", "note");
        assertThat(header.get("number").intValue()).isEqualTo(1);
        assertThat(header.get("approvedByRole").asString()).isEqualTo("BIOINFORMATICS_OFFICER");
        assertThat(header.get("confirmed").booleanValue()).isFalse();
        assertThat(written.get("entries").get(0).get("code").asString()).isEqualTo("TEST_MARKER_A");
        assertThat(tree.path("reference/history"))
                .as("no history for a first release")
                .doesNotExist();
    }

    @Test
    void eachLaterReleaseCopiesTheCurrentFileByteForByteAndRaisesTheNumber(@TempDir Path temp) throws IOException {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        tree.addRelease(
                NO_FILE_KIND, file -> file.putArray("entries").addObject().put("code", "TEST_MARKER_A"));
        // The same content on one line, as no JSON writer of this support would lay it out: so a history copy that
        // were written by serialising the file again, instead of copying it, would differ from it.
        Files.writeString(tree.path(NO_FILE), tree.read(NO_FILE).toString());
        byte[] release1 = Files.readAllBytes(tree.path(NO_FILE));
        assertThat(new String(release1, java.nio.charset.StandardCharsets.UTF_8))
                .doesNotContain("\n");

        tree.addRelease(NO_FILE_KIND, file -> {
            ((ObjectNode) file.get("x-release")).put("note", "Second fixture release.");
            ((ArrayNode) file.get("entries")).addObject().put("code", "TEST_MARKER_B");
        });
        byte[] release2 = Files.readAllBytes(tree.path(NO_FILE));
        tree.addRelease(NO_FILE_KIND, file -> ((ObjectNode) file.get("x-release")).put("note", "Third, note only."));

        assertThat(tree.path("reference/history/screening-tests.r1.json")).hasBinaryContent(release1);
        assertThat(tree.path("reference/history/screening-tests.r2.json")).hasBinaryContent(release2);
        assertThat(historyFiles(tree)).containsExactly("screening-tests.r1.json", "screening-tests.r2.json");
        ObjectNode current = tree.read(NO_FILE);
        assertThat(current.get("x-release").get("number").intValue()).isEqualTo(3);
        assertThat(current.get("x-release").get("note").asString()).isEqualTo("Third, note only.");
        List<String> codes = new java.util.ArrayList<>();
        current.get("entries").forEach(entry -> codes.add(entry.get("code").asString()));
        assertThat(codes)
                .as("every release repeats the entries of the one before it")
                .containsExactly("TEST_MARKER_A", "TEST_MARKER_B");
        assertThat(tree.read("reference/history/screening-tests.r2.json")
                        .get("x-release")
                        .get("number")
                        .intValue())
                .isEqualTo(2);
    }

    /**
     * A top-level kind with a header (here replaced by an in-place edit with one numbered 4): its history copy goes to
     * {@code reference/history}, and the current file stays at the top of the tree with the next number.
     */
    @Test
    void aTopLevelKindKeepsItsCurrentFileAndGetsItsHistoryCopyUnderReference(@TempDir Path temp) throws IOException {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        ConfigFileReader.ANTIBIOTICS_FILE,
                        file -> file.putObject("x-release")
                                .put("number", 4)
                                .put("approvedByRole", "BIOINFORMATICS_OFFICER")
                                .put("approvedOn", "2026-12-21")
                                .put("confirmed", false)
                                .put("note", "A planted header for this test."));
        byte[] before = Files.readAllBytes(tree.path(ConfigFileReader.ANTIBIOTICS_FILE));
        int entries =
                tree.read(ConfigFileReader.ANTIBIOTICS_FILE).get("antibiotics").size();

        tree.addRelease("antibiotics", file -> {});

        assertThat(tree.path("reference/history/antibiotics.r4.json")).hasBinaryContent(before);
        ObjectNode current = tree.read(ConfigFileReader.ANTIBIOTICS_FILE);
        assertThat(current.get("x-release").get("number").intValue()).isEqualTo(5);
        assertThat(current.get("antibiotics").size()).isEqualTo(entries);
        assertThat(tree.path("reference/antibiotics.json")).doesNotExist();
    }

    /**
     * A current file without {@code x-release} is refused, naming the file, and the tree is left as it was (no history
     * copy, the file unchanged). So this support could not be used on antibiotics before M6.2 or on facilities before
     * M6.3, whose shipped files carried no header. Since M6.2 the shipped antibiotic file has one, so each file is made
     * headerless here first, by an in-place edit of the copy.
     */
    @Test
    void aCurrentFileWithoutAReleaseHeaderIsRefused(@TempDir Path temp) throws IOException {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        List<String> referenceBefore = listing(tree.path("reference"));
        for (String kind : List.of("antibiotics", "facilities")) {
            String file = ConfigTree.currentReleaseFile(kind);
            tree.edit(file, content -> content.remove("x-release"));
            byte[] before = Files.readAllBytes(tree.path(file));

            assertThatThrownBy(() -> tree.addRelease(kind, content -> content.put("changed", true)))
                    .as(kind)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage(file + " has no \"x-release\" header with a release number of at least 1, so a later"
                            + " release cannot be made from it.");
            assertThat(tree.path(file)).hasBinaryContent(before);
        }
        // Nothing written under reference/ (it holds only what was shipped, M6.1a's word list; no history folder).
        assertThat(listing(tree.path("reference"))).isEqualTo(referenceBefore);
        assertThat(tree.path("reference/history")).doesNotExist();

        tree.addRelease(NO_FILE_KIND, content -> {});
        tree.edit(NO_FILE, content -> ((ObjectNode) content.get("x-release")).put("number", "1"));
        assertThatThrownBy(() -> tree.addRelease(NO_FILE_KIND, content -> {}))
                .as("a number that is not an integer")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith(NO_FILE + " has no \"x-release\" header");
        tree.edit(NO_FILE, content -> ((ObjectNode) content.get("x-release")).put("number", 0));
        assertThatThrownBy(() -> tree.addRelease(NO_FILE_KIND, content -> {}))
                .as("a number below 1")
                .isInstanceOf(IllegalStateException.class);
        assertThat(tree.path("reference/history")).doesNotExist();
    }

    /** A history copy is written once: an existing one is never overwritten. */
    @Test
    void anExistingHistoryCopyIsNeverOverwritten(@TempDir Path temp) throws IOException {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        tree.addRelease("markers", content -> {});
        tree.addRelease("markers", content -> {});
        byte[] history = Files.readAllBytes(tree.path("reference/history/markers.r1.json"));
        tree.edit("reference/markers.json", content -> ((ObjectNode) content.get("x-release")).put("number", 1));

        assertThatThrownBy(() -> tree.addRelease("markers", content -> {}))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("reference/history/markers.r1.json already exists: a history copy is written once, when"
                        + " the next release is made.");
        assertThat(tree.path("reference/history/markers.r1.json")).hasBinaryContent(history);
    }

    /** History copies without a current file are not a first release. */
    @Test
    void aKindWithHistoryButNoCurrentFileIsRefused(@TempDir Path temp) throws IOException {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        tree.addRelease("cards", content -> {});
        tree.addRelease("cards", content -> {});
        Files.delete(tree.path("reference/cards.json"));

        assertThatThrownBy(() -> tree.addRelease("cards", content -> {}))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("reference/cards.json is missing but history copies of cards exist: not a first release.");
        assertThat(tree.path("reference/cards.json")).doesNotExist();
    }

    private static List<String> historyFiles(ConfigTree tree) throws IOException {
        try (Stream<Path> files = Files.list(tree.path("reference/history"))) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }

    /** The names in {@code folder}, sorted; empty if it does not exist. */
    private static List<String> listing(Path folder) throws IOException {
        if (!Files.isDirectory(folder)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(folder)) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }
}
