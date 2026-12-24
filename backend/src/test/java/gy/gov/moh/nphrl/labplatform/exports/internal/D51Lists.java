package gy.gov.moh.nphrl.labplatform.exports.internal;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The shared D51 word lists (plan S3b.12, "The D51 word lists"), read exactly as the frontend's {@code src/test/d51.ts}
 * reads them: one alternative per line, stripped, blank lines and lines starting with {@code #} ignored, joined with
 * {@code |}, matched case-insensitively. Read relative to the Maven module ({@code backend/}), as
 * {@code SchemaConventionCheckerTest} reads its shared cases.
 */
final class D51Lists {

    static final String BANNED_WORDS = "banned-words.txt";
    static final String TREATMENT_WORDS = "treatment-words.txt";

    /**
     * Export-only (decided after code review round 2): the resistance class and agent names the shared lists leave out
     * because screens show the form's phenotype labels ("Inducible clindamycin resistance"). A culture export may name
     * them only inside the exact pinned phenotype meaning cells ({@code CultureColumn.PHENOTYPE_MEANINGS}); no other
     * cell, header, summary line, <i>Columns</i> text or file name. {@code carbapenem} also catches "carbapenemase" and
     * "carbapenem-resistant"; the carbapenem agents not listed here (meropenem, imipenem, ertapenem, doripenem) are on
     * the shared banned list.
     */
    static final Pattern EXPORT_ONLY = Pattern.compile(
            "clindamycin|methicillin|carbapenem|faropenem|tebipenem|biapenem|panipenem", Pattern.CASE_INSENSITIVE);

    private D51Lists() {}

    /**
     * The drawn strings a D51 scan reads (plan S3b.13, "D51 scans: narrowed, not weakened"): every drawn string's text,
     * except a string drawn by the antibiogram's key-name painter ({@code agentName} true) whose text equals one of the
     * reference names exactly. Any other string, a key-name string that is not exactly a name among them, stays in.
     *
     * @param names the reference names, read from {@code antibiotics.json} or the API, never from the document scanned
     */
    static java.util.List<String> outsideAgentNames(
            java.util.List<SummaryPdfWriter.Drawn> drawn, java.util.Collection<String> names) {
        return drawn.stream()
                .filter(text -> !(text.agentName() && names.contains(text.text())))
                .map(SummaryPdfWriter.Drawn::text)
                .toList();
    }

    /** One list as a pattern. */
    static Pattern pattern(String file) {
        try {
            String alternatives =
                    Files.readAllLines(Path.of("src/test/resources/d51", file), StandardCharsets.UTF_8).stream()
                            .map(String::strip)
                            .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                            .collect(Collectors.joining("|"));
            if (alternatives.isEmpty()) {
                throw new IllegalStateException("The D51 list " + file + " is empty.");
            }
            return Pattern.compile(alternatives, Pattern.CASE_INSENSITIVE);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
