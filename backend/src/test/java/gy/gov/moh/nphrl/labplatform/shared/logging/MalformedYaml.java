package gy.gov.moh.nphrl.labplatform.shared.logging;

import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers.Marker;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The four malformed configuration files of step M2.6q (Amendment 22, change (d)), one for each kind of failure the
 * configuration loader can meet in SnakeYAML: the scanner's, the parser's, the composer's and a duplicate key. They are
 * written at test time into a test's own folder and never kept in the repository: {@code CommittedSecretsScanTest} must
 * be able to read every configuration file under the test resources, so that no parser message can hide a secret (Codex
 * round 1 on M2-U1, finding 2).
 *
 * <p>Each file's third line holds {@link SyntheticMarkers#YAML_FAILURE_NOTE} and a patient code, and SnakeYAML fails on
 * that line. The tests that use a file write out the line and column it fails at. The text is composed here, in one
 * place, and leaves the marker only in {@link #write}.
 */
@MarkerBoundary
public final class MalformedYaml {

    /** The kind of failure a file causes, by the SnakeYAML stage that throws it. */
    public enum Kind {
        /** A mapping value where none is allowed: {@code ScannerException}. */
        SCANNER,
        /** A sequence entry inside a mapping: {@code ParserException}. */
        PARSER,
        /** An alias to an anchor that does not exist: {@code ComposerException}. */
        COMPOSER,
        /** The same key twice, which Spring Boot's loader refuses: {@code DuplicateKeyException}. */
        DUPLICATE
    }

    private MalformedYaml() {}

    /** The file's text, as one composed marker: fixed YAML around the markers. */
    private static Marker text(Kind kind) {
        return switch (kind) {
            case SCANNER ->
                SyntheticMarkers.compose(
                        "labplatform:\n  note: ordinary\n  broken: value: ",
                        SyntheticMarkers.YAML_FAILURE_VALUES,
                        "\n");
            case PARSER ->
                SyntheticMarkers.compose(
                        "labplatform:\n  note: ordinary\n- ", SyntheticMarkers.YAML_FAILURE_VALUES, "\n");
            case COMPOSER ->
                SyntheticMarkers.compose(
                        "labplatform:\n  note: ordinary\n  key ",
                        SyntheticMarkers.IdentifierShaped.PATIENT,
                        ": *",
                        SyntheticMarkers.YAML_FAILURE_NOTE,
                        "\n");
            case DUPLICATE ->
                SyntheticMarkers.compose(
                        "labplatform:\n  ",
                        SyntheticMarkers.YAML_FAILURE_VALUES,
                        ": one\n  ",
                        SyntheticMarkers.YAML_FAILURE_VALUES,
                        ": two\n");
        };
    }

    /**
     * Writes the file of {@code kind} to {@code file} in UTF-8 and returns {@code file}. This is the one place the text
     * leaves the marker: {@code writeString} is a sink allowed in this file only ({@code SyntheticMarkersTest.FILE_SINKS}).
     */
    public static Path write(Path file, Kind kind) throws IOException {
        Files.writeString(file, text(kind).boundaryText(), StandardCharsets.UTF_8);
        return file;
    }
}
