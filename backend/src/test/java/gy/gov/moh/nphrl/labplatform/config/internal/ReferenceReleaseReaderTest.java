package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.config.ApprovingRole;
import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.ReleaseFile;
import gy.gov.moh.nphrl.labplatform.shared.CanonicalJson;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@link ReferenceReleaseReader} (main-application plan, stage 6, step M6.1; 5e (a)), reader-level: files only, no
 * database. Each case builds its release files on a copy of the real configuration with {@link ConfigTree#addRelease},
 * starting from no markers file at all ({@link #freshMarkers}), so the release numbers below are the case's own and do
 * not move when M6.4 ships {@code markers.json}.
 *
 * <p>The markers are culture v3's six phenotypes, read from the shipped form ({@link MarkersFixture}); a test-only code
 * is named as such. Nothing here names an antibiotic as a choice or ranks anything.
 */
class ReferenceReleaseReaderTest {

    private static final String CURRENT = "reference/markers.json";

    // ---- what a valid tree reads as ----

    @Test
    void threeReleasesAreReadOldestFirstWithEachFilesHeaderChecksumAndCodes(@TempDir Path temp) {
        ConfigTree tree = freshMarkers(temp);
        tree.addRelease("markers", MarkersFixture.release(tree))
                .addRelease("markers", MarkersFixture.noteOnly("Second, note only."))
                .addRelease("markers", MarkersFixture.noteOnly("Third, note only."));

        List<ReleaseFile> markers = read(tree).get(ReferenceKind.MARKERS);

        assertThat(markers).extracting(ReleaseFile::number).containsExactly(1, 2, 3);
        assertThat(markers)
                .extracting(ReleaseFile::path)
                .containsExactly("reference/history/markers.r1.json", "reference/history/markers.r2.json", CURRENT);
        for (ReleaseFile file : markers) {
            assertThat(file.kind()).isEqualTo(ReferenceKind.MARKERS);
            assertThat(file.header().number()).isEqualTo(file.number());
            assertThat(file.checksum())
                    .as("the SHA-256 of the file's canonical JSON, as the form versions'")
                    .isEqualTo(CanonicalJson.sha256(CanonicalJson.write(tree.read(file.path()))));
            assertThat(file.codes())
                    .as("culture v3's phenotypes, in file order")
                    .containsExactly("ESBL", "CRE", "MBL", "MRSA", "VRE", "ICR");
        }
        assertThat(markers.get(2).header())
                .isEqualTo(new ConfigFiles.ReleaseHeader(
                        3,
                        ApprovingRole.BIOINFORMATICS_OFFICER,
                        LocalDate.of(2026, 12, 21),
                        false,
                        "Third, note only."));
        assertThat(markers.get(0).checksum()).isNotEqualTo(markers.get(1).checksum());
    }

    /**
     * Every shipped release file is read without refusal, history copies included (5e (a), step 1: a later reader
     * change must not refuse a published release). In M6.1 no shipped file is of an enabled kind, so the list is empty;
     * from M6.2 on it is not, and the numbers run from 1.
     */
    @Test
    void everyShippedReleaseFileIsReadAndEveryEnabledKindIsAnswered() {
        Map<ReferenceKind, List<ReleaseFile>> shipped =
                new ReferenceReleaseReader(new PathMatchingResourcePatternResolver(), "classpath:config/").read();

        assertThat(shipped.keySet()).isEqualTo(ReferenceReleaseReader.ENABLED.keySet());
        shipped.forEach((kind, files) -> assertThat(files)
                .as(kind.name())
                .extracting(ReleaseFile::number)
                .containsExactlyElementsOf(
                        IntStream.rangeClosed(1, files.size()).boxed().toList()));
    }

    // ---- the numbers ----

    @Test
    void aMissingHistoryCopyInTheMiddleIsRefused(@TempDir Path temp) {
        ConfigTree tree = threeReleases(temp);
        delete(tree, "reference/history/markers.r2.json");

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.missing(ReferenceKind.MARKERS, 2, Set.of(1, 3)));
    }

    @Test
    void aCurrentFileThatSkipsAheadIsRefusedWithTheSameMessage(@TempDir Path temp) {
        ConfigTree tree = freshMarkers(temp);
        tree.addRelease("markers", MarkersFixture.release(tree))
                .addRelease("markers", file -> ((ObjectNode) file.get("x-release")).put("number", 3));

        assertThat(tree.path("reference/history/markers.r1.json")).exists();
        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.missing(ReferenceKind.MARKERS, 2, Set.of(1, 3)));
    }

    @Test
    void aNumberingGapAtTheStartIsRefused(@TempDir Path temp) {
        ConfigTree tree = threeReleases(temp);
        delete(tree, "reference/history/markers.r1.json");

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.missing(ReferenceKind.MARKERS, 1, Set.of(2, 3)));
    }

    @Test
    void aHistoryFileNumberedAboveTheCurrentOneIsRefused(@TempDir Path temp) {
        ConfigTree tree = freshMarkers(temp);
        tree.addRelease("markers", MarkersFixture.release(tree))
                .addRelease("markers", MarkersFixture.noteOnly("Second."));
        ObjectNode third = tree.read(CURRENT);
        ((ObjectNode) third.get("x-release")).put("number", 3);
        tree.write("reference/history/markers.r3.json", third);

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.historyAbove(ReferenceKind.MARKERS, 3, 2));
    }

    @Test
    void aHistoryCopyWhoseHeaderNumberIsNotItsNamesIsRefused(@TempDir Path temp) {
        ConfigTree tree = threeReleases(temp);
        tree.edit("reference/history/markers.r2.json", file -> ((ObjectNode) file.get("x-release")).put("number", 1));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.historyNumber("reference/history/markers.r2.json"));
    }

    @Test
    void historyCopiesWithoutACurrentFileAreRefused(@TempDir Path temp) {
        ConfigTree tree = threeReleases(temp);
        delete(tree, CURRENT);

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.currentMissing(ReferenceKind.MARKERS));
    }

    // ---- the header ----

    @Test
    void aFileWithoutTheReleaseHeaderIsRefusedNamingTheFile(@TempDir Path temp) {
        ConfigTree tree = oneRelease(temp);
        tree.edit(CURRENT, file -> file.remove("x-release"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.headerMissing(CURRENT));
    }

    @Test
    void eachMissingHeaderFieldIsRefused(@TempDir Path temp) throws IOException {
        for (String field : List.of("number", "approvedByRole", "approvedOn", "confirmed", "note")) {
            Path folder = Files.createDirectory(temp.resolve(field));
            ConfigTree tree = oneRelease(folder);
            tree.edit(CURRENT, file -> ((ObjectNode) file.get("x-release")).remove(field));

            assertThatThrownBy(() -> read(tree))
                    .as(field)
                    .isInstanceOf(ConfigLoadException.class)
                    .hasMessage(ReferenceReleaseReader.headerShape(CURRENT));
        }
    }

    @Test
    void anUnknownHeaderFieldAndAMalformedDateAreRefused(@TempDir Path temp) throws IOException {
        ConfigTree extra = oneRelease(Files.createDirectory(temp.resolve("extra")));
        extra.edit(CURRENT, file -> ((ObjectNode) file.get("x-release")).put("approvedBy", "someone"));
        assertThatThrownBy(() -> read(extra))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.headerShape(CURRENT));

        ConfigTree date = oneRelease(Files.createDirectory(temp.resolve("date")));
        date.edit(CURRENT, file -> ((ObjectNode) file.get("x-release")).put("approvedOn", "21/12/2026"));
        assertThatThrownBy(() -> read(date))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.headerShape(CURRENT));

        // YYYY-MM-DD exactly: the signed and five-digit years ISO parsing takes are refused too, and no parse exception
        // (whose text would quote the value) is attached (unit M6-U1a's reviews).
        for (String value : List.of("+12026-12-21", "-2026-12-21", "2026-13-40")) {
            ConfigTree signed = oneRelease(Files.createDirectory(temp.resolve("date-" + value.hashCode())));
            signed.edit(CURRENT, file -> ((ObjectNode) file.get("x-release")).put("approvedOn", value));
            assertThatThrownBy(() -> read(signed))
                    .as(value)
                    .isInstanceOf(ConfigLoadException.class)
                    .hasMessage(ReferenceReleaseReader.headerShape(CURRENT))
                    .hasNoCause();
        }
    }

    @Test
    void anUnknownRoleIsRefused(@TempDir Path temp) {
        ConfigTree tree = oneRelease(temp);
        tree.edit(CURRENT, file -> ((ObjectNode) file.get("x-release")).put("approvedByRole", "LAB_HEAD"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.roleUnknown(CURRENT));
    }

    @Test
    void aNoteOf501CharactersIsRefusedAndOneOf500IsRead(@TempDir Path temp) throws IOException {
        ConfigTree longest = oneRelease(Files.createDirectory(temp.resolve("longest")));
        longest.edit(CURRENT, file -> ((ObjectNode) file.get("x-release")).put("note", "n".repeat(500)));
        assertThat(read(longest).get(ReferenceKind.MARKERS).getFirst().header().note())
                .hasSize(500);

        ConfigTree tooLong = oneRelease(Files.createDirectory(temp.resolve("too-long")));
        tooLong.edit(CURRENT, file -> ((ObjectNode) file.get("x-release")).put("note", "n".repeat(501)));
        assertThatThrownBy(() -> read(tooLong))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.noteTooLong(CURRENT));
    }

    // ---- the illustrative note of the six new kinds ----

    @Test
    void aNewKindsFileWithoutTheIllustrativeNoteOrWithoutDecisionD12IsRefused(@TempDir Path temp) throws IOException {
        ConfigTree without = oneRelease(Files.createDirectory(temp.resolve("without")));
        without.edit(CURRENT, file -> file.remove("x-illustrative"));
        assertThatThrownBy(() -> read(without))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.illustrative(CURRENT));

        ConfigTree noDecision = oneRelease(Files.createDirectory(temp.resolve("no-decision")));
        noDecision.edit(CURRENT, file -> file.put("x-illustrative", "Illustrative values: a test-only fixture."));
        assertThatThrownBy(() -> read(noDecision))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.illustrative(CURRENT));
    }

    // ---- files of no kind ----

    @Test
    void aReleaseFileOfAnUnknownKindIsRefused(@TempDir Path temp) throws IOException {
        ConfigTree history = oneRelease(Files.createDirectory(temp.resolve("history")));
        Files.createDirectories(history.path("reference/history"));
        history.write("reference/history/widgets.r1.json", history.read(CURRENT));
        assertThatThrownBy(() -> read(history))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.unknownFile("reference/history/widgets.r1.json"));

        // A release number of more than nine digits is no kind's file name: the fixed message, not an overflow.
        ConfigTree huge = oneRelease(Files.createDirectory(temp.resolve("huge")));
        Files.createDirectories(huge.path("reference/history"));
        huge.write("reference/history/markers.r99999999999.json", huge.read(CURRENT));
        assertThatThrownBy(() -> read(huge))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.unknownFile("reference/history/markers.r99999999999.json"));

        ConfigTree current = oneRelease(Files.createDirectory(temp.resolve("current")));
        current.write("reference/widgets.json", current.read(CURRENT));
        assertThatThrownBy(() -> read(current))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.unknownFile("reference/widgets.json"));

        // A top-level kind's current file stays at the top: under reference/ it is no kind's file.
        ConfigTree misplaced = oneRelease(Files.createDirectory(temp.resolve("misplaced")));
        misplaced.write("reference/antibiotics.json", misplaced.read(CURRENT));
        assertThatThrownBy(() -> read(misplaced))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.unknownFile("reference/antibiotics.json"));
    }

    // ---- the markers parser of M6.1: the shape of 5e (c) (Erratum 1, E6) ----

    /**
     * Each tree is a valid markers file with exactly one fault, after a valid header and note, so the refusal can only
     * come from the parser's rule that the fault breaks (E8).
     */
    @Test
    void aMarkersEntryNeedsExactlyItsFiveKeysAStandardNameAndEachGroupOnce(@TempDir Path temp) throws IOException {
        ConfigTree noStandardName = oneRelease(Files.createDirectory(temp.resolve("no-standard-name")));
        noStandardName.edit(CURRENT, file -> ((ObjectNode) file.get("markers").get(0)).remove("standardName"));
        assertThatThrownBy(() -> read(noStandardName))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.markersShape(CURRENT));

        ConfigTree extraKey = oneRelease(Files.createDirectory(temp.resolve("extra-key")));
        extraKey.edit(CURRENT, file -> ((ObjectNode) file.get("markers").get(0)).put("comment", "a key of no shape"));
        assertThatThrownBy(() -> read(extraKey))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.markersShape(CURRENT));

        ConfigTree groupTwice = oneRelease(Files.createDirectory(temp.resolve("group-twice")));
        groupTwice.edit(CURRENT, file -> {
            ArrayNode groups = (ArrayNode) file.get("markers").get(0).get("eligibleGroups");
            assertThat(groups)
                    .as("the first marker has an eligible group to repeat")
                    .isNotEmpty();
            groups.add(groups.get(0).asString());
        });
        assertThatThrownBy(() -> read(groupTwice))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.markersShape(CURRENT));
    }

    @Test
    void theMarkersFixtureIsReadWithEveryEntryWhole(@TempDir Path temp) {
        ConfigTree tree = oneRelease(temp);
        ObjectNode file = tree.read(CURRENT);

        assertThat(file.propertyNames()).containsExactlyInAnyOrder("x-illustrative", "x-release", "markers");
        for (var entry : file.get("markers")) {
            assertThat(entry.propertyNames())
                    .containsExactlyInAnyOrder("code", "label", "standardName", "eligibleGroups", "active");
        }
        assertThat(read(tree).get(ReferenceKind.MARKERS)).hasSize(1);
    }

    @Test
    void aMarkersReleaseNeedsAMarkersArrayOfCodedEntriesEachCodeOnce(@TempDir Path temp) throws IOException {
        ConfigTree noArray = oneRelease(Files.createDirectory(temp.resolve("no-array")));
        noArray.edit(CURRENT, file -> file.remove("markers"));
        assertThatThrownBy(() -> read(noArray))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.markersShape(CURRENT));

        ConfigTree badCode = oneRelease(Files.createDirectory(temp.resolve("bad-code")));
        badCode.edit(CURRENT, file -> ((ObjectNode) file.get("markers").get(0)).put("code", "esbl"));
        assertThatThrownBy(() -> read(badCode))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.markersShape(CURRENT));

        ConfigTree twice = oneRelease(Files.createDirectory(temp.resolve("twice")));
        twice.edit(CURRENT, file -> ((ObjectNode) file.get("markers").get(1)).put("code", "ESBL"));
        assertThatThrownBy(() -> read(twice))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.markerTwice("ESBL", CURRENT));
    }

    // ---- helpers ----

    private static Map<ReferenceKind, List<ReleaseFile>> read(ConfigTree tree) {
        return new ReferenceReleaseReader(new PathMatchingResourcePatternResolver(), tree.location()).read();
    }

    /**
     * A copy of the real configuration with no markers file at all (none ships before M6.4; removed if one does), and
     * asserted gone, so that the literal release numbers of these cases hold before and after M6.4 (Erratum 1, E8).
     */
    static ConfigTree freshMarkers(Path directory) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(directory);
        delete(tree, CURRENT);
        Path history = tree.path("reference/history");
        if (Files.isDirectory(history)) {
            for (Path file : markersHistory(history)) {
                try {
                    Files.delete(file);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
            assertThat(markersHistory(history))
                    .as("no markers history copy is left")
                    .isEmpty();
        }
        assertThat(tree.path(CURRENT)).as("no current markers file is left").doesNotExist();
        return tree;
    }

    private static List<Path> markersHistory(Path history) {
        try (Stream<Path> files = Files.list(history)) {
            return files.filter(file -> file.getFileName().toString().startsWith("markers.r"))
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static ConfigTree oneRelease(Path directory) {
        ConfigTree tree = freshMarkers(directory);
        return tree.addRelease("markers", MarkersFixture.release(tree));
    }

    private static ConfigTree threeReleases(Path directory) {
        return oneRelease(directory)
                .addRelease("markers", MarkersFixture.noteOnly("Second, note only."))
                .addRelease("markers", MarkersFixture.noteOnly("Third, note only."));
    }

    private static void delete(ConfigTree tree, String relative) {
        try {
            Files.deleteIfExists(tree.path(relative));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
