package gy.gov.moh.nphrl.labplatform.shared.logging;

import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers.Group;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers.Marker;
import java.lang.reflect.Constructor;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.event.Level;

/**
 * Presence and absence of synthetic markers in an output (Amendment 14, correction 2, step M2.6g). Each helper checks
 * the marker's group contract first, before it looks at the output (so also for an empty output), and again at the
 * moment it searches ({@link Marker#boundaryText()}), so it never searches for a text the scrubber would change by
 * itself. A failure names the marker and counts lines; it never shows the output.
 *
 * <p>The structural defence the absences rely on: (1) these helpers check the final text at the moment of use, and
 * {@link #holds} also checks, on the very line it found, that the scrubber alone would keep every part of the marker
 * that is not identifier-shaped, so a control written with these helpers cannot pass with an unsafe text, including
 * one made unsafe by the text a library or the command line writes directly beside the marker; (2) an absence and its
 * control use the same expression (one registry constant, or one local assigned once); (3) every whole-line absence
 * also asserts the line's fixed wording.
 */
@MarkerBoundary
public final class MarkerAssertions {

    private MarkerAssertions() {}

    /**
     * For an UNPROTECTED control: at least one line holds the marker's raw text, and on EVERY such line
     * {@code scrub(line)} still holds the text of each {@link Group#PLAIN} and {@link Group#COMMAND_LINE} part (of a
     * single marker or of a composed one: the survival check), and holds each {@link Group#IDENTIFIER_SHAPED} part's
     * replacement and not the part's text.
     */
    public static void holds(CharSequence output, Marker marker) {
        validate(output, marker);
        List<String> lines = linesWith(output, marker);
        if (lines.isEmpty()) {
            throw new AssertionError("no line holds the marker " + marker.name());
        }
        for (String line : lines) {
            String scrubbed = IdentifierScrubber.scrub(line);
            for (Marker part : marker.parts()) {
                if (part.group() == Group.IDENTIFIER_SHAPED) {
                    if (scrubbed.contains(part.boundaryText()) || !scrubbed.contains(part.expectedScrubbed())) {
                        throw new AssertionError("on a line that holds " + marker.name() + ", the scrubber would not"
                                + " replace its identifier-shaped part " + part.name());
                    }
                } else if (!scrubbed.contains(part.boundaryText())) {
                    throw new AssertionError("on a line that holds " + marker.name() + ", the scrubber would change"
                            + " its part " + part.name() + " together with the text beside it");
                }
            }
        }
    }

    /**
     * For a PROTECTED run in which an identifier must appear in its scrubbed form: a line holds the marker's expected
     * scrubbed form, and no line holds the raw text of any {@link Group#IDENTIFIER_SHAPED} part.
     */
    public static void holdsReplaced(CharSequence output, Marker marker) {
        validate(output, marker);
        boolean found = lines(output).stream().anyMatch(line -> line.contains(marker.expectedScrubbed()));
        if (!found) {
            throw new AssertionError("no line holds the scrubbed form of the marker " + marker.name());
        }
        for (Marker part : marker.parts()) {
            if (part.group() == Group.IDENTIFIER_SHAPED) {
                long raw = lines(output).stream()
                        .filter(line -> line.contains(part.boundaryText()))
                        .count();
                if (raw > 0) {
                    throw new AssertionError(raw + " line(s) hold the raw identifier-shaped part " + part.name()
                            + " of " + marker.name());
                }
            }
        }
    }

    /** No line holds the marker's raw text or the raw text of any of its parts. */
    public static void lacks(CharSequence output, Marker marker) {
        validate(output, marker);
        long whole = lines(output).stream()
                .filter(line -> line.contains(marker.boundaryText()))
                .count();
        if (whole > 0) {
            throw new AssertionError(whole + " line(s) hold the marker " + marker.name());
        }
        for (Marker part : marker.parts()) {
            long count = lines(output).stream()
                    .filter(line -> line.contains(part.boundaryText()))
                    .count();
            if (count > 0) {
                throw new AssertionError(count + " line(s) hold the part " + part.name() + " of " + marker.name());
            }
        }
    }

    /**
     * No run of {@code length} consecutive characters of the marker's text (of each part, for a composed marker) is in
     * the output, so no longer run is either: for a cut that must not leave part of a value behind (privacy review of
     * M2-U2a, finding 1). The failure names the marker and counts the runs found; it shows neither.
     */
    public static void lacksFragments(CharSequence output, Marker marker, int length) {
        validate(output, marker);
        if (length < 1) {
            throw new IllegalArgumentException("a fragment is at least one character long");
        }
        String text = Objects.requireNonNull(output, "output").toString();
        for (Marker part : marker.parts()) {
            int found = 0;
            for (int i = 0; i + length <= part.boundaryText().length(); i++) {
                if (text.contains(part.boundaryText().substring(i, i + length))) {
                    found++;
                }
            }
            if (found > 0) {
                throw new AssertionError(found + " run(s) of " + length + " characters of " + part.name() + " (of "
                        + marker.name() + ") in the output");
            }
        }
    }

    /** The lines that hold the marker's raw text, for a test that asserts more about them. */
    public static List<String> linesWith(CharSequence output, Marker marker) {
        validate(output, marker);
        return lines(output).stream()
                .filter(line -> line.contains(marker.boundaryText()))
                .toList();
    }

    // ---- For the in-JVM tests of M2.6a to M2.6c ----

    /** Logs the marker's text as the whole message of an event at {@code level}. */
    public static void log(Logger logger, Level level, Marker marker) {
        validate("", marker);
        logger.atLevel(level).log(marker.boundaryText());
    }

    /** A throwable of {@code type}, made through its {@code (String)} constructor, whose message is the marker's text. */
    public static <T extends Throwable> T exception(Class<T> type, Marker marker) {
        validate("", marker);
        try {
            Constructor<T> constructor = type.getConstructor(String.class);
            return constructor.newInstance(marker.boundaryText());
        } catch (ReflectiveOperationException e) {
            throw new IllegalArgumentException(type.getName() + " has no public (String) constructor", e);
        }
    }

    /**
     * Checks the marker's group contract, the whole marker's and each part's ({@code expectedScrubbed()} runs the
     * check), and that there is an output, FIRST, before any output is looked at (code review of M2-U2a, round 1,
     * finding 2: a check inside a stream's predicate never runs for an empty output, so an unsafe marker passed).
     */
    private static void validate(CharSequence output, Marker marker) {
        Objects.requireNonNull(output, "output");
        Objects.requireNonNull(marker, "marker").expectedScrubbed();
    }

    private static List<String> lines(CharSequence output) {
        return Objects.requireNonNull(output, "output").toString().lines().toList();
    }
}
