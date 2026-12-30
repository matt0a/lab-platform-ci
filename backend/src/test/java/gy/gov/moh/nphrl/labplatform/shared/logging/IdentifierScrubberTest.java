package gy.gov.moh.nphrl.labplatform.shared.logging;

import static gy.gov.moh.nphrl.labplatform.shared.logging.IdentifierScrubber.ACCESSION_NUMBER;
import static gy.gov.moh.nphrl.labplatform.shared.logging.IdentifierScrubber.PATIENT_CODE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import gy.gov.moh.nphrl.labplatform.accessioning.AccessionNumbers;
import gy.gov.moh.nphrl.labplatform.accessioning.internal.Patient;
import gy.gov.moh.nphrl.labplatform.accessioning.internal.Sample;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * {@link IdentifierScrubber} (plan M2.6b, Amendment 13, measure 2): every valid patient code and accession number, and
 * the wider shapes around them, are replaced; the formats the application accepts (the constants, the database CHECKs,
 * the request patterns) are read and shown to accept only strings the scrubber replaces, so a format widened later
 * without the scrubber fails here; colour sequences inside a value neither hide it nor are lost. All values are
 * synthetic.
 */
class IdentifierScrubberTest {

    /** The alphabet of patient codes: 2 to 9 and A to Z without I, L and O. */
    private static final String ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";

    private static final String RED = "\u001B[31m";
    private static final String BOLD = "\u001B[1m";
    private static final String RESET = "\u001B[0m";
    private static final String DEFAULT = "\u001B[0;39m";

    /** One colour sequence, as the tests write them. */
    private static final Pattern COLOUR = Pattern.compile("\\x1B\\[[0-9;]*m");

    // ---- The formats the application accepts ----

    @Test
    void everyPatientCodeTheFormatAcceptsIsReplaced() {
        // Every printable ASCII character in each of the six places; those the format accepts must be replaced.
        for (int place = 0; place < 6; place++) {
            Set<Character> accepted = new TreeSet<>();
            for (char c = 0x20; c < 0x7F; c++) {
                StringBuilder code = new StringBuilder("P-777777");
                code.setCharAt(2 + place, c);
                if (Patient.PATIENT_CODE.matcher(code).matches()) {
                    accepted.add(c);
                    assertThat(IdentifierScrubber.scrub(code.toString()))
                            .as("place %d, character %s", place, c)
                            .isEqualTo(PATIENT_CODE);
                }
            }
            // Not vacuous: the whole alphabet, all 31 characters, was generated and accepted in this place.
            assertThat(accepted)
                    .as("place %d", place)
                    .hasSize(31)
                    .isEqualTo(ALPHABET.chars().mapToObj(c -> (char) c).collect(Collectors.toCollection(TreeSet::new)));
        }
    }

    @Test
    void everyAccessionNumberTheFormatsAcceptIsReplaced() {
        int generated = 0;
        for (LocalDate day = LocalDate.of(2000, 1, 1); day.getYear() < 2100; day = day.plusDays(37)) {
            for (int sequence = 1; sequence <= AccessionNumbers.MAX_SEQUENCE; sequence += 433) {
                String accession = AccessionNumbers.format(day, sequence);
                assertThat(AccessionNumbers.FORMAT.matcher(accession).matches()).isTrue();
                assertThat(Sample.ACCESSION_NO.matcher(accession).matches()).isTrue();
                assertThat(IdentifierScrubber.scrub(accession)).as(accession).isEqualTo(ACCESSION_NUMBER);
                generated++;
            }
        }
        // The ends of the ranges, and a day that is not a date (the format does not check the day).
        for (String edge :
                List.of("NPHRL-000101-0001", "NPHRL-991231-9999", "NPHRL-000000-0000", "NPHRL-261399-0001")) {
            assertThat(AccessionNumbers.FORMAT.matcher(edge).matches()).isTrue();
            assertThat(IdentifierScrubber.scrub(edge)).as(edge).isEqualTo(ACCESSION_NUMBER);
        }
        assertThat(generated).isGreaterThan(20_000);
    }

    @Test
    void theFormatConstantsAcceptOnlyStringsTheScrubberReplaces() {
        assertCovered("Patient.PATIENT_CODE", Patient.PATIENT_CODE.pattern());
        assertCovered("AccessionNumbers.FORMAT", AccessionNumbers.FORMAT.pattern());
        assertCovered("Sample.ACCESSION_NO", Sample.ACCESSION_NO.pattern());
    }

    @Test
    void theDatabaseChecksAcceptOnlyStringsTheScrubberReplaces() throws IOException {
        Pattern check = Pattern.compile(
                "CHECK\\s*\\(\\s*(patient_code|accession_no)\\s*~\\s*'([^']*)'\\s*\\)", Pattern.CASE_INSENSITIVE);
        Map<String, String> found = new LinkedHashMap<>();
        Resource[] migrations = new PathMatchingResourcePatternResolver().getResources("classpath*:db/migration/*.sql");
        assertThat(migrations).as("migrations on the class path").hasSizeGreaterThan(5);
        for (Resource migration : migrations) {
            String sql;
            try (InputStream in = migration.getInputStream()) {
                sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            Matcher matcher = check.matcher(sql);
            while (matcher.find()) {
                found.put(migration.getFilename() + " " + matcher.group(1), matcher.group(2));
            }
        }
        // Not vacuous: the two CHECKs of V5 were read.
        assertThat(found)
                .containsEntry("V5__create_accessioning_results_qc_audit.sql patient_code", "^P-[2-9A-HJKMNP-Z]{6}$")
                .containsEntry(
                        "V5__create_accessioning_results_qc_audit.sql accession_no", "^NPHRL-[0-9]{6}-[0-9]{4}$");
        found.forEach(IdentifierScrubberTest::assertCovered);
    }

    @Test
    void theRequestPatternsAcceptOnlyStringsTheScrubberReplaces() {
        JavaClasses production = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("gy.gov.moh.nphrl.labplatform");
        Map<String, String> found = new LinkedHashMap<>();
        for (JavaClass type : production) {
            for (JavaField field : type.getFields()) {
                if (field.isAnnotatedWith(jakarta.validation.constraints.Pattern.class)) {
                    String regexp = field.getAnnotationOfType(jakarta.validation.constraints.Pattern.class)
                            .regexp();
                    if (regexp.contains("NPHRL") || regexp.contains("P-")) {
                        found.put(type.getSimpleName() + "." + field.getName(), regexp);
                    }
                }
            }
        }
        // Not vacuous: each request that carries an identifier was read.
        assertThat(found)
                .containsKeys(
                        "LookupSampleRequest.accessionNo",
                        "RegisterSampleRequest.accessionNo",
                        "RegisterSampleRequest.patientCode",
                        "EnterResultRequest.accessionNo");
        found.forEach(IdentifierScrubberTest::assertCovered);
    }

    // ---- The wider shapes ----

    @Test
    void theOutOfFormatSentinelsOfThePrivacyTestsAreReplaced() {
        assertThat(IdentifierScrubber.scrub("P-0OIL1Q")).isEqualTo(PATIENT_CODE);
        assertThat(IdentifierScrubber.scrub("NPHRL-261399-0001")).isEqualTo(ACCESSION_NUMBER);
    }

    @Test
    void lowerCaseIsReplaced() {
        assertThat(IdentifierScrubber.scrub("p-7f3k9q")).isEqualTo(PATIENT_CODE);
        assertThat(IdentifierScrubber.scrub("nphrl-261208-0012")).isEqualTo(ACCESSION_NUMBER);
        assertThat(IdentifierScrubber.scrub("NpHrL-261208-0012")).isEqualTo(ACCESSION_NUMBER);
    }

    @ParameterizedTest
    @ValueSource(strings = {"%2D", "%2d"})
    void theEncodedHyphenIsReplaced(String hyphen) {
        assertThat(IdentifierScrubber.scrub("P" + hyphen + "7F3K9Q")).isEqualTo(PATIENT_CODE);
        assertThat(IdentifierScrubber.scrub("NPHRL" + hyphen + "261208" + hyphen + "0012"))
                .isEqualTo(ACCESSION_NUMBER);
        assertThat(IdentifierScrubber.scrub("NPHRL-261208" + hyphen + "0012")).isEqualTo(ACCESSION_NUMBER);
        assertThat(IdentifierScrubber.scrub("/api/v1/samples/by-accession/NPHRL" + hyphen + "261208" + hyphen + "0012"))
                .isEqualTo("/api/v1/samples/by-accession/" + ACCESSION_NUMBER);
    }

    @Test
    void noWordBoundaryIsNeeded() {
        assertThat(IdentifierScrubber.scrub("abcP-7F3K9Q")).isEqualTo("abc" + PATIENT_CODE);
        assertThat(IdentifierScrubber.scrub("P-7F3K9Qxyz")).isEqualTo(PATIENT_CODE + "xyz");
        assertThat(IdentifierScrubber.scrub("abcP-7F3K9Qxyz")).isEqualTo("abc" + PATIENT_CODE + "xyz");
        assertThat(IdentifierScrubber.scrub("xNPHRL-261208-0012y")).isEqualTo("x" + ACCESSION_NUMBER + "y");
        assertThat(IdentifierScrubber.scrub("sample_NPHRL-261208-00123")).isEqualTo("sample_" + ACCESSION_NUMBER + "3");
    }

    @Test
    void twoValuesInOneTextAreBothReplaced() {
        assertThat(IdentifierScrubber.scrub("first P-7F3K9Q then P-2M4N6Q, NPHRL-261208-0012 and NPHRL-261117-0007"))
                .isEqualTo("first " + PATIENT_CODE + " then " + PATIENT_CODE + ", " + ACCESSION_NUMBER + " and "
                        + ACCESSION_NUMBER);
        assertThat(IdentifierScrubber.scrub("P-7F3K9QP-2M4N6Q")).isEqualTo(PATIENT_CODE + PATIENT_CODE);
    }

    @Test
    void overlappingValuesAreMergedAndReplacedOnceWithNothingLeft() {
        // Privacy review N2: a valid patient code P-7FNPHR whose last letters begin an accession number. Both spans are
        // found over the original text and merged; the merged span holds both kinds and becomes the accession-number
        // text, once. Before the merge, "P-7F" was left in the line.
        assertThat(IdentifierScrubber.scrub("P-7FNPHRL-261208-0012")).isEqualTo(ACCESSION_NUMBER);
        assertThat(IdentifierScrubber.scrub("P-ABNPHRL-261208-0012")).isEqualTo(ACCESSION_NUMBER);
        // Two values sharing a boundary character: the code's last letter is the accession number's first.
        assertThat(IdentifierScrubber.scrub("x P-7F3K9NPHRL-261208-0012 y")).isEqualTo("x " + ACCESSION_NUMBER + " y");
        assertThat(IdentifierScrubber.scrub("P-7F3KNPHRL-261208-0012")).isEqualTo(ACCESSION_NUMBER);
        // Values that only touch are replaced separately.
        assertThat(IdentifierScrubber.scrub("P-7F3K9QNPHRL-261208-0012")).isEqualTo(PATIENT_CODE + ACCESSION_NUMBER);
        assertThat(IdentifierScrubber.scrub("NPHRL-261208-0012P-7F3K9Q")).isEqualTo(ACCESSION_NUMBER + PATIENT_CODE);
        // The reverse case (an accession number whose tail begins a patient code) cannot be built: an accession number
        // ends in digits and a patient code starts with P and a hyphen. Nor can two patient codes or two accession
        // numbers overlap: a hyphen is not among a code's six characters, and N is not a digit.
    }

    @Test
    void colourSequencesInsideAMergedSpanFollowTheReplacementInTheirOrder() {
        String coloured = RED + "P-7F" + DEFAULT + "NPHRL-261208" + BOLD + "-0012" + RESET + " after";
        String scrubbed = IdentifierScrubber.scrub(coloured);

        assertThat(scrubbed).isEqualTo(RED + ACCESSION_NUMBER + DEFAULT + BOLD + RESET + " after");
        assertThat(withoutColours(scrubbed)).isEqualTo(ACCESSION_NUMBER + " after");
        assertThat(colours(scrubbed)).isEqualTo(colours(coloured));
    }

    /**
     * Privacy review N1: a hostile run of 100,000 colour sequences after a {@code P} or an {@code N}, and inside an
     * identifier. The repetitions are possessive, so nothing overflows the stack: nothing is thrown, the value inside is
     * replaced with every sequence kept, and a run that is no value is returned as it is.
     */
    @Test
    void aLongRunOfColourSequencesNeitherOverflowsNorHidesAValue() {
        String run = RED.repeat(100_000);

        String inPatientCode = "P-7F" + run + "3K9Q";
        String scrubbedCode = assertDoesNotThrow(() -> IdentifierScrubber.scrub(inPatientCode));
        assertThat(withoutColours(scrubbedCode)).isEqualTo(PATIENT_CODE);
        assertThat(scrubbedCode).isEqualTo(PATIENT_CODE + run);

        String afterP = "P" + run + "-7F3K9Q";
        assertThat(assertDoesNotThrow(() -> IdentifierScrubber.scrub(afterP))).isEqualTo(PATIENT_CODE + run);

        String inAccession = "N" + run + "PHRL-261208-0012";
        assertThat(assertDoesNotThrow(() -> IdentifierScrubber.scrub(inAccession)))
                .isEqualTo(ACCESSION_NUMBER + run);

        String noValue = "P" + run + " and N" + run + " - nothing";
        assertThat(assertDoesNotThrow(() -> IdentifierScrubber.scrub(noValue))).isSameAs(noValue);
    }

    @Test
    void overMatchingIsAcceptedAndStated() {
        assertThat(IdentifierScrubber.scrub("two p-values")).isEqualTo("two " + PATIENT_CODE);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "no identifier here",
                "2026-12-11T10:15:30.123-04:00  INFO 4242 --- [           main] g.g.m.n.l.LabPlatformApplication : Started",
                "HikariPool-1 - Start completed.",
                "P-7F3K9",
                "NPHRL-261208-001",
                "NPHRL-26120-0012",
                "P_7F3K9Q",
                "100%",
                "http-nio-8080-exec-1"
            })
    void aTextWithoutAMatchIsReturnedAsTheSameObject(String text) {
        assertThat(IdentifierScrubber.scrub(text)).isSameAs(text);
    }

    @Test
    void nullStaysNull() {
        assertThat(IdentifierScrubber.scrub(null)).isNull();
    }

    // ---- Colour sequences are transparent ----

    @ParameterizedTest
    @ValueSource(strings = {"P-7F3K9Q", "NPHRL-261208-0012", "P%2D7F3K9Q", "NPHRL%2d261208%2D0012"})
    void colourSequencesAroundAWholeValue(String value) {
        assertColoured(value, RED + value + DEFAULT);
    }

    @Test
    void colourSequencesBetweenThePrefixAndTheRest() {
        assertColoured("P-7F3K9Q", RED + "P-" + DEFAULT + BOLD + "7F3K9Q" + RESET);
        assertColoured("NPHRL-261208-0012", RED + "NPHRL-" + DEFAULT + "261208-" + BOLD + "0012" + RESET);
        // Spring Boot's %clr(P-){red} followed by the message.
        assertColoured("P-7F3K9Q", RED + "P-" + DEFAULT + "7F3K9Q");
    }

    @ParameterizedTest
    @ValueSource(strings = {"P-7F3K9Q", "NPHRL-261208-0012", "P%2D7F3K9Q", "NPHRL%2D261208%2d0012", "p-7f3k9q"})
    void colourSequencesBetweenEveryTwoCharacters(String value) {
        StringBuilder coloured = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            if (i > 0) {
                coloured.append(i % 2 == 0 ? RED : BOLD).append(i % 3 == 0 ? DEFAULT : "");
            }
            coloured.append(value.charAt(i));
        }
        assertColoured(value, coloured.toString());
    }

    @Test
    void nestedColourSequencesWithAResetInsideAColouredSpan() {
        assertColoured("P-7F3K9Q", RED + "P-7F" + RESET + BOLD + "3K" + RESET + "9Q" + DEFAULT);
        assertColoured("NPHRL-261208-0012", BOLD + "NP" + RED + "HRL-26" + RESET + "1208-0" + RESET + "012" + DEFAULT);
    }

    @Test
    void textAroundAColouredValueIsKept() {
        String text = "before " + RED + "P-" + DEFAULT + "7F3K9Q after";
        assertThat(IdentifierScrubber.scrub(text)).isEqualTo("before " + RED + PATIENT_CODE + DEFAULT + " after");
    }

    /**
     * {@code coloured} is {@code value} with colour sequences around or inside it: no character of the value is left,
     * the replacement text is there, and every colour sequence of the input is still there, in its order.
     */
    private static void assertColoured(String value, String coloured) {
        String replacement =
                value.toUpperCase(java.util.Locale.ROOT).startsWith("NPHRL") ? ACCESSION_NUMBER : PATIENT_CODE;
        String scrubbed = IdentifierScrubber.scrub(coloured);

        assertThat(withoutColours(scrubbed))
                .as("only the replacement text is left")
                .isEqualTo(replacement);
        assertThat(colours(scrubbed)).as("the colour sequences, in their order").isEqualTo(colours(coloured));
        // Not vacuous: the input held colour sequences, and without them it is the value.
        assertThat(colours(coloured)).isNotEmpty();
        assertThat(withoutColours(coloured)).isEqualTo(value);
    }

    private static String withoutColours(String text) {
        return COLOUR.matcher(text).replaceAll("");
    }

    private static List<String> colours(String text) {
        List<String> found = new ArrayList<>();
        Matcher matcher = COLOUR.matcher(text);
        while (matcher.find()) {
            found.add(matcher.group());
        }
        return found;
    }

    // ---- Reading a format ----

    /** The scrubber's shapes, position by position, as plain ASCII (the {@code %2D} form is not needed here). */
    private static final List<List<Set<Character>>> SHAPES = List.of(
            shape(List.of(chars("Pp"), chars("-")), 6, chars(letterOrDigit())),
            shapeOf(
                    chars("Nn"),
                    chars("Pp"),
                    chars("Hh"),
                    chars("Rr"),
                    chars("Ll"),
                    chars("-"),
                    digits(),
                    digits(),
                    digits(),
                    digits(),
                    digits(),
                    digits(),
                    chars("-"),
                    digits(),
                    digits(),
                    digits(),
                    digits()));

    /**
     * {@code regex} accepts only strings the scrubber replaces whole: read position by position by {@link FormatReader},
     * each position's characters lie inside one shape's characters at the same position, and the strings generated from
     * it (every allowed character in each place) are each replaced by the real scrubber.
     */
    private static void assertCovered(String name, String regex) {
        List<Set<Character>> positions = FormatReader.positions(name, regex);
        boolean covered = SHAPES.stream()
                .anyMatch(shape -> shape.size() == positions.size()
                        && IntStream.range(0, shape.size())
                                .allMatch(i -> shape.get(i).containsAll(positions.get(i))));
        assertThat(covered)
                .as(
                        "%s (%s) accepts only strings of the scrubber's shapes; if a format was widened, widen"
                                + " IdentifierScrubber first",
                        name, regex)
                .isTrue();
        String first = positions.stream()
                .map(set -> String.valueOf(set.iterator().next()))
                .collect(Collectors.joining());
        for (int place = 0; place < positions.size(); place++) {
            for (char c : positions.get(place)) {
                StringBuilder generated = new StringBuilder(first);
                generated.setCharAt(place, c);
                assertThat(Pattern.matches(regex.replace("^", "").replace("$", ""), generated))
                        .as("%s accepts the generated %s", name, generated)
                        .isTrue();
                String scrubbed = IdentifierScrubber.scrub(generated.toString());
                assertThat(scrubbed).as("%s: %s", name, generated).isIn(PATIENT_CODE, ACCESSION_NUMBER);
            }
        }
    }

    // ---- safeCut (privacy review of M2-U2a, finding 1) ----

    /** A cut inside a value moves back to the value's start, at every offset; a cut outside any value stays. */
    @Test
    void aCutInsideAValueMovesBackToItsStart() {
        for (String value : List.of("P-7F3K9Q", "NPHRL-261208-0012")) {
            String text = "note " + value + " after";
            int start = text.indexOf(value);
            for (int k = 1; k < value.length(); k++) {
                assertThat(IdentifierScrubber.safeCut(text, start + k))
                        .as("%s, offset %d", value, k)
                        .isEqualTo(start);
            }
            assertThat(IdentifierScrubber.safeCut(text, start))
                    .as("at the value's start")
                    .isEqualTo(start);
            assertThat(IdentifierScrubber.safeCut(text, start + value.length()))
                    .as("at the value's end")
                    .isEqualTo(start + value.length());
            assertThat(IdentifierScrubber.safeCut(text, 2))
                    .as("before the value")
                    .isEqualTo(2);
        }
        String plain = "no value in this text - at all";
        assertThat(IdentifierScrubber.safeCut(plain, 10)).isEqualTo(10);
        assertThat(IdentifierScrubber.safeCut(null, 3)).isEqualTo(3);
        assertThat(IdentifierScrubber.safeCut("P-7F3K9Q", 0)).isZero();
        assertThat(IdentifierScrubber.safeCut("P-7F3K9Q", 8)).isEqualTo(8);
    }

    /** Overlapping values are one run: a cut inside the later one moves back to the start of the earlier one. */
    @Test
    void aCutInsideOverlappingValuesMovesBackToTheStartOfTheMergedRun() {
        String text = "x P-7FNPHRL-261208-0012 y"; // a patient code whose last letters begin an accession number
        assertThat(IdentifierScrubber.safeCut(text, text.indexOf("261208"))).isEqualTo(text.indexOf("P-7F"));
    }

    /** A colour sequence inside a value is part of it: a cut at the sequence's bracket moves back too. */
    @Test
    void aCutAtAColourSequenceInsideAValueMovesBack() {
        String text = "note P-7F3K" + RED + "9Q after";
        assertThat(IdentifierScrubber.safeCut(text, text.indexOf('['))).isEqualTo(text.indexOf("P-7F"));
    }

    /**
     * Reads the simple regular expressions the application uses for its identifiers: literal letters, digits and
     * hyphens, character classes of single characters and ranges, {@code {n}} repetition, plain groups, and the whole
     * pattern optional ({@code (...)?}, whose empty alternative is no identifier); {@code ^} and {@code $} at the ends.
     * Anything else (alternation, {@code *}, {@code +}, {@code ?} elsewhere, {@code .}, an escape, a negated class, a
     * range of counts) is refused, so a format written another way fails here and is looked at.
     */
    static final class FormatReader {

        private final String name;
        private final String text;
        private int at;

        private FormatReader(String name, String text) {
            this.name = name;
            this.text = text;
        }

        static List<Set<Character>> positions(String name, String regex) {
            String body = regex;
            if (body.startsWith("^")) {
                body = body.substring(1);
            }
            if (body.endsWith("$")) {
                body = body.substring(0, body.length() - 1);
            }
            if (body.startsWith("(") && body.endsWith(")?") && closesAtTheEnd(body.substring(0, body.length() - 1))) {
                body = body.substring(1, body.length() - 2);
            }
            FormatReader reader = new FormatReader(name, body);
            List<Set<Character>> positions = reader.sequence();
            if (reader.at != body.length()) {
                reader.refuse();
            }
            assertThat(positions).as("%s reads as at least one position", name).isNotEmpty();
            return positions;
        }

        /** True if the group opened at index 0 closes at the last index and not before. */
        private static boolean closesAtTheEnd(String group) {
            int depth = 0;
            boolean inClass = false;
            for (int i = 0; i < group.length(); i++) {
                char c = group.charAt(i);
                if (inClass) {
                    inClass = c != ']';
                } else if (c == '[') {
                    inClass = true;
                } else if (c == '(') {
                    depth++;
                } else if (c == ')') {
                    depth--;
                    if (depth == 0 && i != group.length() - 1) {
                        return false;
                    }
                }
            }
            return depth == 0;
        }

        private List<Set<Character>> sequence() {
            List<Set<Character>> positions = new ArrayList<>();
            while (at < text.length() && text.charAt(at) != ')') {
                char c = text.charAt(at);
                if (c == '(') {
                    at++;
                    List<Set<Character>> group = sequence();
                    if (at >= text.length() || text.charAt(at) != ')') {
                        refuse();
                    }
                    at++;
                    if (at < text.length() && "?*+{".indexOf(text.charAt(at)) >= 0) {
                        refuse();
                    }
                    positions.addAll(group);
                } else {
                    Set<Character> atom = c == '[' ? characterClass() : literal();
                    int times = repetition();
                    for (int i = 0; i < times; i++) {
                        positions.add(atom);
                    }
                }
            }
            return positions;
        }

        private Set<Character> literal() {
            char c = text.charAt(at);
            if (!(Character.isLetterOrDigit(c) && c < 0x80) && c != '-') {
                refuse();
            }
            at++;
            return Set.of(c);
        }

        private Set<Character> characterClass() {
            at++; // [
            if (at < text.length() && text.charAt(at) == '^') {
                refuse();
            }
            Set<Character> members = new LinkedHashSet<>();
            while (at < text.length() && text.charAt(at) != ']') {
                char from = text.charAt(at);
                if (from == '\\' || from == '[') {
                    refuse();
                }
                if (at + 2 < text.length() && text.charAt(at + 1) == '-' && text.charAt(at + 2) != ']') {
                    char to = text.charAt(at + 2);
                    if (to < from) {
                        refuse();
                    }
                    for (char member = from; member <= to; member++) {
                        members.add(member);
                    }
                    at += 3;
                } else {
                    members.add(from);
                    at++;
                }
            }
            if (at >= text.length()) {
                refuse();
            }
            at++; // ]
            return members;
        }

        /** {@code {n}} after an atom: n; nothing: 1; any other quantifier: refused. */
        private int repetition() {
            if (at >= text.length()) {
                return 1;
            }
            char c = text.charAt(at);
            if (c == '?' || c == '*' || c == '+') {
                refuse();
            }
            if (c != '{') {
                return 1;
            }
            int close = text.indexOf('}', at);
            if (close < 0) {
                refuse();
            }
            String count = text.substring(at + 1, close);
            if (!count.matches("[0-9]{1,2}")) {
                refuse();
            }
            at = close + 1;
            return Integer.parseInt(count);
        }

        private void refuse() {
            fail(
                    "%s: the scrubber test cannot read this format at index %d (%s); read it here before relying on it",
                    name, at, text);
        }
    }

    // ---- Shapes ----

    private static List<Set<Character>> shape(List<Set<Character>> head, int times, Set<Character> repeated) {
        List<Set<Character>> positions = new ArrayList<>(head);
        for (int i = 0; i < times; i++) {
            positions.add(repeated);
        }
        return List.copyOf(positions);
    }

    @SafeVarargs
    private static List<Set<Character>> shapeOf(Set<Character>... positions) {
        return List.of(positions);
    }

    private static Set<Character> chars(String members) {
        return members.chars().mapToObj(c -> (char) c).collect(Collectors.toUnmodifiableSet());
    }

    private static Set<Character> digits() {
        return chars("0123456789");
    }

    private static String letterOrDigit() {
        StringBuilder all = new StringBuilder();
        for (char c = '0'; c <= '9'; c++) {
            all.append(c);
        }
        for (char c = 'A'; c <= 'Z'; c++) {
            all.append(c).append(Character.toLowerCase(c));
        }
        return all.toString();
    }

    // ==== Plan M2.6t (Amendment 25): look-alike dashes and invisible characters ====

    private static final String PATIENT = ScrubbingEncoderTest.PATIENT;
    private static final String ACCESSION = ScrubbingEncoderTest.ACCESSION;

    /** The hyphens' places: the patient code's one, the accession number's two. */
    private static final int PATIENT_HYPHEN = PATIENT.indexOf('-');

    private static final int ACCESSION_FIRST_HYPHEN = ACCESSION.indexOf('-');
    private static final int ACCESSION_SECOND_HYPHEN = ACCESSION.lastIndexOf('-');

    /** The percent-encoded dashes the plan names (D-a), as written. */
    private static final List<String> ENCODED_DASH_FORMS = List.of(
            "%2D",
            "%E2%80%90", "%E2%80%91", "%E2%80%92", "%E2%80%93", "%E2%80%94", "%E2%80%95", "%E2%88%92", "%EF%BC%8D");

    /** The percent-encoded format characters the plan names (D-b), the soft hyphen first. */
    private static final List<String> ENCODED_FORMAT_FORMS = List.of(
            "%C2%AD", "%E2%80%8B", "%E2%80%8C", "%E2%80%8D", "%E2%80%8E", "%E2%80%8F", "%E2%81%A0", "%EF%BB%BF");

    /** Every code point of a general category, enumerated from the JDK. */
    static List<Integer> codePoints(int type) {
        return IntStream.rangeClosed(0, Character.MAX_CODE_POINT)
                .filter(codePoint -> Character.getType(codePoint) == type)
                .boxed()
                .toList();
    }

    private static String character(int codePoint) {
        return new String(Character.toChars(codePoint));
    }

    private static String name(String text) {
        return text.codePoints()
                .mapToObj(c -> c < 0x20 || c > 0x7E ? String.format("U+%04X", c) : String.valueOf((char) c))
                .collect(Collectors.joining());
    }

    /** {@code value} with the character at {@code index} replaced by {@code with}. */
    private static String replacedAt(String value, int index, String with) {
        return value.substring(0, index) + with + value.substring(index + 1);
    }

    /** {@code value} with {@code with} inserted before the character at {@code index}. */
    private static String insertedAt(String value, int index, String with) {
        return value.substring(0, index) + with + value.substring(index);
    }

    /** Each form in upper and in lower case: hex digits are taken in either case. */
    private static List<String> bothCases(List<String> forms) {
        List<String> both = new ArrayList<>();
        for (String form : forms) {
            both.add(form.toUpperCase(java.util.Locale.ROOT));
            both.add(form.toLowerCase(java.util.Locale.ROOT));
        }
        return both;
    }

    /** T1's dashes: every Pd code point, U+2212, and each percent-encoded dash in both hex cases. */
    static List<String> dashes() {
        List<String> dashes = new ArrayList<>();
        codePoints(Character.DASH_PUNCTUATION).forEach(codePoint -> dashes.add(character(codePoint)));
        dashes.add(character(0x2212));
        dashes.addAll(bothCases(ENCODED_DASH_FORMS));
        return dashes;
    }

    /** T1's texts, each a whole value, by its placeholder. */
    static Map<String, String> t1Texts() {
        Map<String, String> texts = new LinkedHashMap<>();
        for (String dash : dashes()) {
            texts.put(replacedAt(PATIENT, PATIENT_HYPHEN, dash), PATIENT_CODE);
            texts.put(replacedAt(ACCESSION, ACCESSION_FIRST_HYPHEN, dash), ACCESSION_NUMBER);
            texts.put(replacedAt(ACCESSION, ACCESSION_SECOND_HYPHEN, dash), ACCESSION_NUMBER);
            // Both hyphens replaced by the same character (round 2, finding 9): the second first, so the index holds.
            texts.put(
                    replacedAt(replacedAt(ACCESSION, ACCESSION_SECOND_HYPHEN, dash), ACCESSION_FIRST_HYPHEN, dash),
                    ACCESSION_NUMBER);
        }
        return texts;
    }

    /** T1a's soft-hyphen slots (D-c): alone, encoded in both cases, before and after a dash, two, and with company. */
    static List<String> softHyphenSlots() {
        List<String> slots = new ArrayList<>();
        slots.add("\u00AD");
        slots.addAll(bothCases(List.of("%C2%AD")));
        slots.add("\u00AD-");
        slots.add("-\u00AD");
        slots.add("\u00AD\u2013");
        slots.add("\u2013\u00AD");
        slots.add("\u00AD\u00AD");
        slots.add("\u200B\u00AD" + RED);
        slots.add(RED + "\u00AD\u200B" + RESET);
        slots.add("\u00AD%E2%80%8B-");
        return slots;
    }

    static Map<String, String> t1aTexts() {
        Map<String, String> texts = new LinkedHashMap<>();
        for (String slot : softHyphenSlots()) {
            texts.put(replacedAt(PATIENT, PATIENT_HYPHEN, slot), PATIENT_CODE);
            texts.put(replacedAt(ACCESSION, ACCESSION_FIRST_HYPHEN, slot), ACCESSION_NUMBER);
            texts.put(replacedAt(ACCESSION, ACCESSION_SECOND_HYPHEN, slot), ACCESSION_NUMBER);
        }
        return texts;
    }

    /** T2's texts: every Cf code point at every position between two characters, alone and in a coloured run. */
    static Map<String, String> t2Texts() {
        Map<String, String> texts = new LinkedHashMap<>();
        List<String> insertions = new ArrayList<>();
        for (int codePoint : codePoints(Character.FORMAT)) {
            String format = character(codePoint);
            insertions.add(format);
            insertions.add(format + RED + format + RESET);
        }
        insertions.addAll(bothCases(ENCODED_FORMAT_FORMS));
        for (String insertion : insertions) {
            for (int position = 1; position < PATIENT.length(); position++) {
                texts.put(insertedAt(PATIENT, position, insertion), PATIENT_CODE);
            }
            for (int position = 1; position < ACCESSION.length(); position++) {
                texts.put(insertedAt(ACCESSION, position, insertion), ACCESSION_NUMBER);
            }
        }
        return texts;
    }

    /** T3's stated limits: not replaced. */
    static List<String> t3Texts() {
        String fullWidthDigits = ACCESSION
                .chars()
                .mapToObj(c -> Character.isDigit(c) ? character(0xFF10 + (c - '0')) : String.valueOf((char) c))
                .collect(Collectors.joining());
        return List.of(
                "P\u2013\u20117F3K9Q",
                "P--7F3K9Q",
                "P\u200B7F3K9Q",
                "P 7F3K9Q",
                "P_7F3K9Q",
                fullWidthDigits,
                "P-\uFF17F\uFF13K\uFF19Q",
                "\u0420-7F3K9Q",
                "P%252D7F3K9Q",
                "P%E2\u200B%80%937F3K9Q",
                "P-7F\u034F3K9Q",
                // Second reader of M2-U6, suggestion 2: the limits the documents now state.
                "P\u02D77F3K9Q",
                "P\u207B7F3K9Q",
                "P\u208B7F3K9Q",
                "P\u20437F3K9Q",
                "P\u27967F3K9Q",
                "P%E2%B8%BA7F3K9Q",
                "P-7F\uFE0F3K9Q",
                "P-7F\uFE003K9Q");
    }

    @Test
    void t1EveryDashInEveryHyphenPlaceIsReplaced() {
        assertAllReplaced(t1Texts());
    }

    @Test
    void t1aASoftHyphenInAHyphenPlaceIsReplaced() {
        assertAllReplaced(t1aTexts());
    }

    @Test
    void t2EveryFormatCharacterInsideAValueIsReplaced() {
        assertThat(codePoints(Character.FORMAT)).as("Cf code points enumerated").hasSizeGreaterThan(150);
        assertAllReplaced(t2Texts());
    }

    @Test
    void t3TheStatedLimitsAreNotReplaced() {
        for (String text : t3Texts()) {
            assertThat(IdentifierScrubber.scrub(text)).as(name(text)).isSameAs(text);
        }
    }

    /**
     * Each text, a whole value, becomes its placeholder followed by the colour-setting sequences (final byte {@code m})
     * that stood in it, in order (D-f; second reader of M2-U6, finding 1: the coloured rows of T1a and T2).
     */
    private static void assertAllReplaced(Map<String, String> texts) {
        List<String> missed = new ArrayList<>();
        for (Map.Entry<String, String> text : texts.entrySet()) {
            if (!expectedReplacement(text.getKey(), text.getValue()).equals(IdentifierScrubber.scrub(text.getKey()))) {
                missed.add(name(text.getKey()));
            }
        }
        assertThat(texts).as("texts").isNotEmpty();
        assertThat(missed)
                .as("not replaced by exactly the placeholder and its colour-setting sequences")
                .isEmpty();
    }

    /** A colour-setting sequence: a control sequence whose final byte is {@code m}. */
    private static final Pattern COLOUR_SETTING = Pattern.compile("\\x1B\\[[\\x30-\\x3F]*+[\\x20-\\x2F]*+m");

    /** {@code placeholder} followed by the colour-setting sequences of {@code value}, in order. */
    private static String expectedReplacement(String value, String placeholder) {
        StringBuilder expected = new StringBuilder(placeholder);
        Matcher sequences = COLOUR_SETTING.matcher(value);
        while (sequences.find()) {
            expected.append(sequences.group());
        }
        return expected.toString();
    }

    // ---- T4, the replacement (D-f) ----

    static List<String> t4Texts() {
        return List.of(
                "P-7F\u200B" + RED + "3K9Q",
                "P-7F\u001B[2K3K9Q",
                "P-7F\u001B[31m3K9Q",
                "P-7F\u001B[1 m3K9Q",
                "a - b",
                "plain text",
                "\u001B[1P-7F3K9Q");
    }

    @Test
    void t4FormatCharactersInsideASpanAreDroppedAndColourSettingSequencesKept() {
        assertThat(IdentifierScrubber.scrub("P-7F\u200B" + RED + "3K9Q")).isEqualTo(PATIENT_CODE + RED);
    }

    /** Only colour-setting sequences (final byte {@code m}) are written again after a placeholder; the final byte decides. */
    @Test
    void t4ANonColourSequenceInsideASpanIsDropped() {
        assertThat(IdentifierScrubber.scrub("P-7F\u001B[2K3K9Q")).isEqualTo(PATIENT_CODE);
        assertThat(IdentifierScrubber.scrub("P-7F\u001B[31m3K9Q")).isEqualTo(PATIENT_CODE + "\u001B[31m");
        assertThat(IdentifierScrubber.scrub("P-7F\u001B[1 m3K9Q")).isEqualTo(PATIENT_CODE + "\u001B[1 m");
    }

    @Test
    void t4TextsWithoutAShapeAreTheSameObject() {
        String withADash = "a - b";
        String withoutAFastPathCharacter = "plain text \u200B";
        assertThat(IdentifierScrubber.scrub(withADash)).isSameAs(withADash);
        assertThat(IdentifierScrubber.scrub(withoutAFastPathCharacter)).isSameAs(withoutAFastPathCharacter);
        assertThat(IdentifierScrubber.mayHoldAShape(withoutAFastPathCharacter)).isFalse();
    }

    /**
     * Round 2, finding 1: a value whose first letter is a colour sequence's final byte is still found. The span starts
     * at the {@code P}, so the sequence's first three characters stay outside it. Today's behaviour, pinned.
     */
    @Test
    void t4AValueBeginningAtASequencesFinalByteIsReplaced() {
        assertThat(IdentifierScrubber.scrub("\u001B[1P-7F3K9Q")).isEqualTo("\u001B[1" + PATIENT_CODE);
    }

    // ---- T7, D-i on the final output ----

    /**
     * Codex's example of round 6 of Amendment 25: before D-f, the widened gap took in the whole sequence ESC {@code [1P}
     * and wrote it again after the placeholder, printing the {@code P} that today's scrubber removes. Exactly the
     * placeholder now.
     */
    private static final String ROUND_SIX = "P\u200B\u001B[1P-7F3K9Q";

    @Test
    void t7TheRoundSixExampleScrubsToThePlaceholderAlone() {
        assertThat(IdentifierScrubber.scrub(ROUND_SIX)).isEqualTo(PATIENT_CODE);
        assertThat(Reference.scrub(ROUND_SIX)).isEqualTo("P\u200B\u001B[1" + PATIENT_CODE);
        assertKeepsNothingTheReferenceRemoves(ROUND_SIX);
    }

    /**
     * D-i on today's texts and the new ones (plan M2.6t, T7): every character that the scrubber of before Amendment 25
     * removes is removed from the FINAL output too. Checked position by position through {@code kept}, which is tied
     * to the real output: {@code scrub} must equal the kept characters in order with each span's placeholder at its
     * start. The texts are this class's earlier cases, T1 to T4, and a fixed-seed sample of short texts made of shape
     * characters, dashes, format characters and sequences.
     */
    @Test
    void t7NothingTodaysScrubberRemovesIsKept() {
        List<String> corpus = new ArrayList<>(List.of(
                ROUND_SIX,
                "first P-7F3K9Q then P-2M4N6Q, NPHRL-261208-0012 and NPHRL-261117-0007",
                "P-7F3K9QP-2M4N6Q",
                "P-7FNPHRL-261208-0012",
                "P-ABNPHRL-261208-0012",
                "x P-7F3K9NPHRL-261208-0012 y",
                "P-7F3KNPHRL-261208-0012",
                "P-7F3K9QNPHRL-261208-0012",
                "NPHRL-261208-0012P-7F3K9Q",
                RED + "P-7F" + DEFAULT + "NPHRL-261208" + BOLD + "-0012" + RESET + " after",
                "two p-values",
                "P%2D7F3K9Q",
                "NPHRL%2d261208%2D0012",
                "P" + "\u001B[1P".repeat(20) + "-7F3K9Q",
                "N\u001B[1P-7F3K9Q"));
        corpus.addAll(t1Texts().keySet());
        corpus.addAll(t1aTexts().keySet());
        corpus.addAll(t3Texts());
        corpus.addAll(t4Texts());
        corpus.addAll(sample(20_000));
        // T2's texts: one Cf code point of each kind is enough here; T2 itself covers all of them.
        for (Map.Entry<String, String> text : t2Texts().entrySet()) {
            if (text.getKey().contains("\u200B") || text.getKey().contains("\u00AD")) {
                corpus.add(text.getKey());
            }
        }

        for (String text : corpus) {
            assertKeepsNothingTheReferenceRemoves(text);
        }
    }

    private static void assertKeepsNothingTheReferenceRemoves(String text) {
        List<IdentifierScrubber.Span> spans = IdentifierScrubber.merged(text);
        java.util.BitSet kept = IdentifierScrubber.kept(text);
        assertThat(rebuilt(text, spans, kept))
                .as("kept is the real output: " + name(text))
                .isEqualTo(IdentifierScrubber.scrub(text));
        java.util.BitSet removedByToday = Reference.kept(text);
        removedByToday.flip(0, text.length());
        removedByToday.and(kept);
        assertThat(removedByToday.isEmpty())
                .as("characters today's scrubber removes, kept: " + name(text) + " at " + removedByToday)
                .isTrue();
    }

    /** The output that {@code kept} and the spans describe: each span's placeholder at its start, then the kept text. */
    private static String rebuilt(String text, List<IdentifierScrubber.Span> spans, java.util.BitSet kept) {
        StringBuilder out = new StringBuilder();
        int next = 0;
        for (int i = 0; i < text.length(); i++) {
            if (next < spans.size() && spans.get(next).start() == i) {
                out.append(spans.get(next).accession() ? ACCESSION_NUMBER : PATIENT_CODE);
                next++;
            }
            if (kept.get(i)) {
                out.append(text.charAt(i));
            }
        }
        return out.toString();
    }

    /** Short texts made of shape characters, dashes, format characters and sequences, from a fixed seed. */
    private static List<String> sample(int count) {
        List<String> tokens = List.of(
                "P",
                "p",
                "N",
                "n",
                "H",
                "R",
                "L",
                "7",
                "F",
                "3",
                "K",
                "9",
                "Q",
                "2",
                "6",
                "1",
                "0",
                "8",
                "-",
                "%",
                "D",
                "d",
                "E",
                "C",
                "A",
                "B",
                " ",
                "\u001B[1P",
                "\u001B[31m",
                "\u001B[2K",
                "\u001B[",
                "\u001B[1 m",
                "\u001B[0N",
                "\u2013",
                "\u2011",
                "\u2212",
                "\u00AD",
                "\u200B",
                "\uFEFF",
                "%E2%80%93",
                "%C2%AD",
                "%E2%80%8B",
                "\uDB40\uDC01",
                "P-",
                "NPHRL-",
                "-7F3K9Q",
                "261208-0012");
        java.util.Random random = new java.util.Random(20261217L);
        List<String> texts = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            StringBuilder text = new StringBuilder();
            int length = 1 + random.nextInt(24);
            for (int j = 0; j < length; j++) {
                text.append(tokens.get(random.nextInt(tokens.size())));
            }
            texts.add(text.toString());
        }
        return texts;
    }

    /**
     * A reference copy of the scrubber as it was before Amendment 25 (on {@code main-app/design}, {@code 6a94bca9}):
     * its patterns, its fast path ({@code -} or {@code %}), the same search and merge, and its rule of writing EVERY
     * colour sequence of a span again after the placeholder. Only what T7 compares is copied: the kept positions.
     */
    static final class Reference {

        private static final String COLOUR_SEQUENCE = "\\x1B\\[[\\x30-\\x3F]*+[\\x20-\\x2F]*+[\\x40-\\x7E]";
        private static final Pattern COLOUR = Pattern.compile(COLOUR_SEQUENCE);
        private static final String GAP = "(?:" + COLOUR_SEQUENCE + ")*+";
        private static final String HYPHEN = "(?:-|%" + GAP + "2" + GAP + "[Dd])";
        private static final Pattern PATIENT_CODE_SHAPE = Pattern.compile(
                String.join(GAP, "[Pp]", HYPHEN, String.join(GAP, java.util.Collections.nCopies(6, "[A-Za-z0-9]"))));
        private static final Pattern ACCESSION_NUMBER_SHAPE = Pattern.compile(String.join(
                GAP,
                "[Nn]",
                "[Pp]",
                "[Hh]",
                "[Rr]",
                "[Ll]",
                HYPHEN,
                String.join(GAP, java.util.Collections.nCopies(6, "[0-9]")),
                HYPHEN,
                String.join(GAP, java.util.Collections.nCopies(4, "[0-9]"))));

        private Reference() {}

        /** The positions today's scrubber writes: outside its spans, and every sequence wholly inside one. */
        static java.util.BitSet kept(String text) {
            java.util.BitSet kept = new java.util.BitSet(text.length());
            kept.set(0, text.length());
            for (int[] span : merged(text)) {
                kept.clear(span[0], span[1]);
                Matcher sequences = COLOUR.matcher(text).region(span[0], span[1]);
                while (sequences.find()) {
                    kept.set(sequences.start(), sequences.end());
                }
            }
            return kept;
        }

        /** Today's output, rebuilt from its kept positions (for the round-six example's expected text). */
        static String scrub(String text) {
            List<int[]> spans = merged(text);
            java.util.BitSet kept = kept(text);
            StringBuilder out = new StringBuilder();
            int next = 0;
            for (int i = 0; i < text.length(); i++) {
                if (next < spans.size() && spans.get(next)[0] == i) {
                    out.append(spans.get(next)[2] == 1 ? ACCESSION_NUMBER : PATIENT_CODE);
                    next++;
                }
                if (kept.get(i)) {
                    out.append(text.charAt(i));
                }
            }
            return out.toString();
        }

        /** Today's merged spans: {start, end, 1 if an accession number is among the matches}. */
        private static List<int[]> merged(String text) {
            if (text.indexOf('-') < 0 && text.indexOf('%') < 0) {
                return List.of();
            }
            List<int[]> spans = new ArrayList<>();
            collect(text, ACCESSION_NUMBER_SHAPE, 1, spans);
            collect(text, PATIENT_CODE_SHAPE, 0, spans);
            spans.sort(java.util.Comparator.comparingInt(span -> span[0]));
            List<int[]> merged = new ArrayList<>();
            int index = 0;
            while (index < spans.size()) {
                int[] first = spans.get(index++);
                int[] run = first.clone();
                while (index < spans.size() && spans.get(index)[0] < run[1]) {
                    int[] overlapping = spans.get(index++);
                    run[1] = Math.max(run[1], overlapping[1]);
                    run[2] |= overlapping[2];
                }
                merged.add(run);
            }
            return merged;
        }

        private static void collect(String text, Pattern shape, int accession, List<int[]> spans) {
            Matcher match = shape.matcher(text);
            int from = 0;
            while (from < text.length() && match.find(from)) {
                spans.add(new int[] {match.start(), match.end(), accession});
                from = match.start() + 1;
            }
        }
    }

    // ==== Plan M2.6u (Amendment 25): safeCut and the time bound ====

    /**
     * T5, {@code safeCut} direct: for each look-alike value, a cut at every position strictly inside it moves back to
     * its start. The values are {@link ScrubbingEncoderTest#PATIENT_LOOK_ALIKE} and
     * {@link ScrubbingEncoderTest#ACCESSION_LOOK_ALIKE}.
     */
    @Test
    void t5ACutInsideALookAlikeValueMovesBackToItsStart() {
        for (String value :
                List.of(ScrubbingEncoderTest.PATIENT_LOOK_ALIKE, ScrubbingEncoderTest.ACCESSION_LOOK_ALIKE)) {
            String text = "note " + value + " after";
            int start = text.indexOf(value);
            for (int k = 1; k < value.length(); k++) {
                assertThat(IdentifierScrubber.safeCut(text, start + k))
                        .as("%s, offset %d", name(value), k)
                        .isEqualTo(start);
            }
            assertThat(IdentifierScrubber.safeCut(text, start + value.length())).isEqualTo(start + value.length());
        }
    }

    /** T6's large size; the small one is an eighth of it. */
    private static final int MILLION = 1_000_000;

    private static final int EIGHTH = MILLION / 8;

    /**
     * T6's bound on growth: the time per character at the large size is at most this many times that at the small
     * size. A linear search gives about 1, a quadratic one about 8 (the sizes differ eightfold).
     */
    private static final double GROWTH_BOUND = 3.0;

    /** T6's absolute ceiling per text, all its runs together: generous, so that a slow machine does not turn it red. */
    private static final Duration CEILING = Duration.ofSeconds(60);

    /** {@code prefix}, then {@code unit} repeated, cut to exactly {@code size} characters. */
    private static String sized(int size, String prefix, String unit) {
        StringBuilder text = new StringBuilder(size + unit.length()).append(prefix);
        while (text.length() < size) {
            text.append(unit);
        }
        text.setLength(size);
        return text.toString();
    }

    private static final String OVERLAPPING = "P-, U+FEFF, five letters, repeated, and a closing letter";

    /**
     * T6's texts (plan M2.6u) at {@code size} characters, each holding a fast-path character (D-g), so each reaches the
     * regex. The fourth is the one with a match, exactly one placeholder: eight characters repeated and the closing
     * letter, so it is the longest such text not above {@code size} (999,993 characters for a million; the gate's
     * measurement found the first version's count of nine characters wrong).
     */
    static Map<String, String> t6Texts(int size) {
        Map<String, String> texts = new LinkedHashMap<>();
        texts.put("P- then U+200B to the end", sized(size, "P-", "\u200B"));
        texts.put("P- then U+00AD and U+200B alternating", sized(size, "P-", "\u00AD\u200B"));
        texts.put("NPHRL, U+2013, five digits, U+00AD, repeated", sized(size, "", "NPHRL\u201312345\u00AD"));
        texts.put(OVERLAPPING, "P-\uFEFFabcde".repeat((size - 1) / 8) + "f");
        texts.put("P-, then U+200B with ESC [0m between every two", sized(size, "P-\u200B", "\u001B[0m\u200B"));
        return texts;
    }

    /**
     * The fewest nanoseconds of {@code runs} scrubs of {@code text}, checking each output: exactly one placeholder for
     * the overlapping text, the same object for every other.
     */
    private static long fastest(String name, String text, int runs) {
        long fastest = Long.MAX_VALUE;
        for (int run = 0; run < runs; run++) {
            long start = System.nanoTime();
            String scrubbed = IdentifierScrubber.scrub(text);
            fastest = Math.min(fastest, System.nanoTime() - start);
            if (name.equals(OVERLAPPING)) {
                // Each P begins a match whose sixth letter is the next P; the matches overlap by one and merge.
                assertThat(scrubbed).as(name).isEqualTo(PATIENT_CODE);
            } else {
                assertThat(scrubbed).as(name).isSameAs(text);
            }
        }
        return fastest;
    }

    /**
     * T6 (plan M2.6u; second reader of M2-U6, suggestion 3), a bound against hostile text that a slow machine does not
     * break. Each text is scrubbed at an eighth of a million characters and at a million, without a
     * {@code StackOverflowError} (the gaps are possessive, F11). The bound is on growth: the time per character at a
     * million is at most {@value #GROWTH_BOUND} times that at an eighth (linear about 1, quadratic about 8). The
     * absolute ceiling, 60 seconds per text for all its runs, only catches a search that does not end.
     *
     * <p>The small size runs five times first, which also warms the code up, and the large three times; the fastest
     * of each counts. The times are printed, one line per text, for the step's evidence (the laptop's and the GitHub
     * run's side by side). The claim is about these texts, not linearity in general (F9).
     *
     * <p>Measured at the gate (17 Dec 2026, laptop): 7 to 31 ms at an eighth, 58 to 254 ms at a million, growth x0.99 to
     * x1.03. In a fresh JVM per size (16,000 to 2,048,000 characters) every text stays under 0.7 s, while F9's run of
     * colour sequences ending in {@code P} takes 27 s at 128,000 characters and times out at 256,000, as the scrubber
     * before Amendment 25 did ({@code deviations.md} of unit M2-U6).
     */
    @Test
    void t6EachHostileTextIsScrubbedInTimeThatGrowsLinearly() {
        Map<String, String> small = t6Texts(EIGHTH);
        Map<String, String> large = t6Texts(MILLION);
        for (String name : large.keySet()) {
            String smallText = small.get(name);
            String largeText = large.get(name);
            assertThat(smallText.length()).as(name).isBetween(EIGHTH - 8, EIGHTH);
            assertThat(largeText.length()).as(name).isBetween(MILLION - 8, MILLION);
            assertThat(IdentifierScrubber.mayHoldAShape(smallText)).as(name).isTrue();
            assertThat(IdentifierScrubber.mayHoldAShape(largeText)).as(name).isTrue();

            long[] nanos = assertTimeoutPreemptively(
                    CEILING, () -> new long[] {fastest(name, smallText, 5), fastest(name, largeText, 3)}, name);
            double growth =
                    ((double) nanos[1] / largeText.length()) / ((double) Math.max(nanos[0], 1L) / smallText.length());
            String figures = String.format(
                    java.util.Locale.ROOT,
                    "T6 %s: %.1f ms at %d characters, %.1f ms at %d; time per character x%.2f",
                    name,
                    nanos[0] / 1e6,
                    smallText.length(),
                    nanos[1] / 1e6,
                    largeText.length(),
                    growth);
            System.out.println(figures);
            assertThat(growth).as(figures).isLessThanOrEqualTo(GROWTH_BOUND);
        }
    }
}
