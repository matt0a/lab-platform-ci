package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.ReleaseFile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import tools.jackson.databind.node.ObjectNode;

/**
 * CI stops an in-place edit of a published reference release (main-application plan, stage 6, 5e (a); step M6.1), as
 * {@link PublishedChecksumsTest} does for the form versions. The start's own check compares a file with the checksum in
 * {@code reference_release}, but every CI database is fresh and can never see an in-place edit; this unit test can.
 *
 * <p>{@link #PUBLISHED} pins the canonical checksum of every shipped release, current and history, by kind and number
 * ({@code <stem>/r<N>}). It fails when a published file is edited, when a history copy differs from what its release
 * was when it was current, when a release has no line, and when a line has no file. Each step that ships or publishes a
 * release adds its line, as step 4 of 5e (a)'s publishing procedure says: M6.2 the first (antibiotics release 1), then
 * M6.3, M6.4, M6.6 and M6.8. Its pinned checksums are literals, so a change of the checksum algorithm in both the reader
 * and the store would still fail here.
 *
 * <p>The three fixture cases below carry the proof that the comparison fails for each of its reasons.
 */
class PublishedReleaseChecksumsTest {

    /** One line per shipped release: {@code <stem>/r<N>} to the SHA-256 of its canonical JSON. */
    private static final Map<String, String> PUBLISHED = Map.ofEntries(
            // M6.2: antibiotics.json, release 1 (its header corrected in place before the unit merged, D320).
            Map.entry("antibiotics/r1", "eea8596f88460ee934e81da72a54d49efdfd25e089a0c63116bb9209c2686252"),
            // M6.3: facilities.json, release 1 (its header corrected in place before the unit merged, D320).
            Map.entry("facilities/r1", "7c74437b1acf741697d46f29a279fad57188d4e81cdc59bbd8743b6920e5a202"),
            // M6.4: reference/organisms.json and reference/markers.json, release 1 each (notes corrected before the
            // unit merged, D323).
            Map.entry("organisms/r1", "dcd99843fff64f4fa49bdbfa2f35e3f00c35e369b46283083118333489af634a"),
            Map.entry("markers/r1", "58c974146b8985980b19294ef89fde37db4bd32de2a1cb87df2f559a343345a0"),
            // M6.6: reference/expert-vocabulary.json, release 1 (both lists empty, M7-Q5). No screening-tests line:
            // that file does not ship yet (open question M6-Q3); its line comes with it.
            Map.entry("expert-vocabulary/r1", "20e0a7b85fde7a7ccc8f5449b3f16b48aef2bf0a4d243a926138160f4719c5bc"),
            // M6.8: reference/code-maps.json, release 1 (the 17 antibiotics' WHONET codes; shipped by decision D347).
            Map.entry("code-maps/r1", "925d0c520223015a2de7406f1569f633852bc7ab822c18720cb8e159923ef448"));

    @Test
    void everyShippedReleaseKeepsItsPublishedChecksumAndEveryLineHasItsFile() {
        assertThat(findings(PUBLISHED, files("classpath:config/"))).isEmpty();
    }

    // ---- the comparison's own cases, on a fixture tree of three releases of one kind ----

    /**
     * The fixture tree is a copy of the shipped configuration with three markers releases added, so it holds every
     * shipped release too (since M6.2, antibiotics release 1): its releases are the pinned lines' and the three markers.
     */
    @Test
    void theFixtureTreeAgreesWithItsOwnLines(@TempDir Path temp) {
        ConfigTree tree = threeMarkersReleases(temp);
        Map<String, String> lines = files(tree.location());
        java.util.Set<String> expected = new java.util.TreeSet<>(PUBLISHED.keySet());
        expected.addAll(List.of("markers/r1", "markers/r2", "markers/r3"));

        assertThat(lines.keySet()).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(findings(lines, files(tree.location()))).isEmpty();
    }

    @Test
    void anEditedHistoryCopyFails(@TempDir Path temp) {
        ConfigTree tree = threeMarkersReleases(temp);
        Map<String, String> lines = files(tree.location());

        tree.edit(
                "reference/history/markers.r1.json",
                file -> ((ObjectNode) file.get("x-release")).put("note", "Edited after it was published."));

        assertThat(findings(lines, files(tree.location())))
                .containsExactly("markers/r1: the file differs from its published checksum");
    }

    @Test
    void aReleaseWithoutALineFails(@TempDir Path temp) {
        ConfigTree tree = threeMarkersReleases(temp);
        Map<String, String> lines = new HashMap<>(files(tree.location()));
        lines.remove("markers/r3");

        assertThat(findings(lines, files(tree.location()))).containsExactly("markers/r3: no published line");
    }

    @Test
    void aLineForAReleaseWithNoFileFails(@TempDir Path temp) {
        ConfigTree tree = threeMarkersReleases(temp);
        Map<String, String> lines = new HashMap<>(files(tree.location()));
        lines.put("markers/r4", "0".repeat(64));

        assertThat(findings(lines, files(tree.location())))
                .containsExactly("markers/r4: a published line with no file");
    }

    // ---- helpers ----

    /** Every release file at {@code location}, current and history, as {@code <stem>/r<N>} to its checksum. */
    static Map<String, String> files(String location) {
        Map<String, String> files = new TreeMap<>();
        Map<ReferenceKind, List<ReleaseFile>> releases =
                new ReferenceReleaseReader(new PathMatchingResourcePatternResolver(), location).read();
        releases.forEach((kind, list) ->
                list.forEach(file -> files.put(kind.fileStem() + "/r" + file.number(), file.checksum())));
        return files;
    }

    /** What differs between the pinned lines and the files, one line per release, in key order. */
    static List<String> findings(Map<String, String> published, Map<String, String> files) {
        List<String> findings = new ArrayList<>();
        Map<String, String> all = new TreeMap<>(published);
        files.forEach(all::putIfAbsent);
        for (String release : all.keySet()) {
            String line = published.get(release);
            String file = files.get(release);
            if (line == null) {
                findings.add(release + ": no published line");
            } else if (file == null) {
                findings.add(release + ": a published line with no file");
            } else if (!line.equals(file)) {
                findings.add(release + ": the file differs from its published checksum");
            }
        }
        return findings;
    }

    private static ConfigTree threeMarkersReleases(Path directory) {
        ConfigTree tree = ReferenceReleaseReaderTest.freshMarkers(directory);
        return tree.addRelease("markers", MarkersFixture.release(tree))
                .addRelease("markers", MarkersFixture.noteOnly("Second, note only."))
                .addRelease("markers", MarkersFixture.noteOnly("Third, note only."));
    }
}
