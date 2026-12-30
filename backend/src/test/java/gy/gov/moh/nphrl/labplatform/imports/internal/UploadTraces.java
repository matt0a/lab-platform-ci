package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusSamples;
import gy.gov.moh.nphrl.labplatform.imports.corpus.HostileFiles;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * The upload cases' scans for what must be absent (main-application plan 5c (k), Erratum 5's E142; the privacy review
 * of unit S5-U4d, round 1, notes 4 and 5), each with its positive control: what an answer must never repeat of the
 * request, and what of the body must never reach {@code java.io.tmpdir}. Shared by the socket cases and
 * {@code ImportDeadlinesIT}. Test support only; it prints nothing of what it scans.
 */
final class UploadTraces {

    /** The body's first accession number: in the template's first data row, so inside any half body sent. */
    static final String BODY_MARKER = CorpusSamples.HAEM_CHEM.getFirst().accessionNo();

    private UploadTraces() {}

    /** The two query values and the corpus's Haem/Chem accession numbers: what an answer must never repeat. */
    static List<String> sentMarkers() {
        List<String> markers = new ArrayList<>(List.of("haem-chem", "glucose"));
        CorpusSamples.HAEM_CHEM.forEach(sample -> markers.add(sample.accessionNo()));
        return markers;
    }

    /**
     * The answer repeats none of the markers the request holds. The control: the request holds both query values and at
     * least one accession number (E142), so a scan that found nothing to look for fails.
     */
    static void assertRepeatsNothingSent(String answer, String request) {
        List<String> sentHere = sentMarkers().stream().filter(request::contains).toList();
        assertThat(sentHere)
                .as("the control: the request holds both query values and at least one accession number")
                .contains("haem-chem", "glucose")
                .hasSizeGreaterThan(2);
        for (String marker : sentHere) {
            assertThat(answer).as("the answer repeats nothing sent").doesNotContain(marker);
        }
    }

    /**
     * The answer holds no {@link HostileFiles#MARKERS} match (Erratum 6 to section 5c, E181 (c)): a value cell or a
     * released-at time of a marker file, which {@link #assertRepeatsNothingSent} does not look for. The control: what was
     * sent holds one. A failure names neither the answer nor what was sent.
     */
    static void assertHoldsNoMarker(String answer, byte[] sent) {
        assertThat(HostileFiles.MARKERS
                        .matcher(new String(sent, StandardCharsets.ISO_8859_1))
                        .find())
                .as("the control: what was sent holds a marker")
                .isTrue();
        assertThat(HostileFiles.MARKERS.matcher(answer).find())
                .as("a marker of the body in the answer")
                .isFalse();
    }

    /** {@code java.io.tmpdir}. */
    static Path temporaryFolder() {
        return Path.of(System.getProperty("java.io.tmpdir"));
    }

    /** The regular files under {@code root}, three levels down; a file another process removes meanwhile is skipped. */
    static Set<String> files(Path root) throws IOException {
        Set<String> found = new TreeSet<>();
        if (!Files.isDirectory(root)) {
            return found;
        }
        Files.walkFileTree(root, EnumSet.noneOf(FileVisitOption.class), 3, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (attributes.isRegularFile()) {
                    found.add(file.toString());
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException failure) {
                return FileVisitResult.CONTINUE;
            }
        });
        return found;
    }

    /**
     * The files of {@code java.io.tmpdir} that appeared since {@code before} and hold {@link #BODY_MARKER} (the builder's
     * reading of E12's "unchanged" for a folder other processes share on a laptop; Tomcat's work folder, the
     * application's own, is compared exactly). Its limits (privacy review round 1, note 5): a file created and deleted
     * inside the request, an append to a file that existed before, and a locked file are not seen.
     */
    static Set<String> newFilesHoldingTheBody(Set<String> before) throws IOException {
        Set<String> holding = new HashSet<>();
        for (String name : files(temporaryFolder())) {
            if (before.contains(name)) {
                continue;
            }
            Path file = Path.of(name);
            try {
                if (Files.isRegularFile(file)
                        && Files.size(file) < 16L * 1024 * 1024
                        && new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1).contains(BODY_MARKER)) {
                    holding.add(name);
                }
            } catch (IOException goneOrLocked) {
                // Another process's file, removed or locked meanwhile: not the upload's.
            }
        }
        return holding;
    }

    /**
     * No new temporary file holds the body, then the control (E142; privacy review round 1, note 5): a file holding the
     * marker planted at the folder's top level and one planted one level down are both found by the same scan.
     */
    static void assertNoNewTemporaryFileHoldsTheBody(Set<String> before) throws IOException {
        assertThat(newFilesHoldingTheBody(before))
                .as("no new temporary file holds the body")
                .isEmpty();

        Path top = Files.createTempFile("s5-u4d-control", ".txt");
        Path folder = Files.createTempDirectory("s5-u4d-control");
        Path deeper = folder.resolve("control.txt");
        try {
            Files.writeString(top, BODY_MARKER, StandardCharsets.US_ASCII);
            Files.writeString(deeper, BODY_MARKER, StandardCharsets.US_ASCII);
            assertThat(newFilesHoldingTheBody(before))
                    .as("the control: planted files at the top and one level down are found")
                    .contains(top.toString(), deeper.toString());
        } finally {
            Files.deleteIfExists(deeper);
            Files.deleteIfExists(folder);
            Files.deleteIfExists(top);
        }
    }
}
