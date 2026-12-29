package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;

/**
 * The main-code D51 word list of reference data ({@code config/reference/d51-words.txt}, main-application plan, stage
 * 6, 5e (h); step M6.1a, its three parts from step M6.9c, Erratum 3 to 5e, E62) cannot drift from the tests' shared
 * D51 lists ({@code src/test/resources/d51/}), and no line reaches a reference-only part unseen:
 *
 * <ul>
 *   <li><b>part (i)</b>, the lines before the first marker line, equals {@code treatment-words.txt} line for line, then
 *       {@code banned-words.txt} line for line with only the antibiotic agent lines named below left out (the ranking
 *       and choice words stay). A line added to either test list without part (i), or to part (i) alone, fails;
 *   <li><b>each marker line</b> ({@link ReferenceTextScan#EVERY_KIND_MARKER},
 *       {@link ReferenceTextScan#EXPERT_VOCABULARY_MARKER}) stands exactly once, part (ii)'s first;
 *   <li><b>parts (ii) and (iii)</b> hold exactly the lines named here ({@link #EVERY_KIND_LINES},
 *       {@link #EXPERT_VOCABULARY_LINES}), in their order. A line added to either part without its name here fails.
 * </ul>
 *
 * Lines are compared as the lists are read (stripped; blank and {@code #} lines ignored, the two marker lines apart),
 * in order, by a reader of this test's own, and once more as the scan reads them ({@link ReferenceTextScan#parts}).
 */
class ReferenceWordListTest {

    private static final Path MAIN = Path.of("src/main/resources", ReferenceTextScan.WORD_LIST);
    private static final Path TREATMENT = Path.of("src/test/resources/d51/treatment-words.txt");
    private static final Path BANNED = Path.of("src/test/resources/d51/banned-words.txt");

    /**
     * The lines of {@code banned-words.txt} the main copy leaves out, by name: antibiotic agent names, which reference
     * lists hold as names and must not refuse. {@code banned-words.txt} lists no class name (its header says why), so
     * none is named here.
     */
    static final List<String> AGENT_LINES = List.of(
            "amoxicillin",
            "ampicillin",
            "ceftriaxone",
            "cefotaxime",
            "ceftazidime",
            "meropenem",
            "imipenem",
            "ertapenem",
            "vancomycin",
            "ciprofloxacin",
            "gentamicin",
            "amikacin",
            "colistin",
            "linezolid",
            "piperacillin",
            "cotrimoxazole",
            "trimethoprim",
            "nitrofurantoin",
            "oxacillin",
            "cefoxitin",
            "cefepime",
            "cefuroxime",
            "cefazolin",
            "cefalexin",
            "cephalexin",
            "ceftaroline",
            "cefiderocol",
            "aztreonam",
            "doripenem",
            "tobramycin",
            "levofloxacin",
            "moxifloxacin",
            "ofloxacin",
            "norfloxacin",
            "azithromycin",
            "erythromycin",
            "clarithromycin",
            "doxycycline",
            "minocycline",
            "tetracycline",
            "tigecycline",
            "fosfomycin",
            "metronidazole",
            "rifampicin",
            "rifampin",
            "daptomycin",
            "teicoplanin",
            "penicillin",
            "flucloxacillin",
            "cloxacillin",
            "tazobactam",
            "sulbactam",
            "clavulanate",
            "sulfamethoxazole",
            "chloramphenicol",
            "polymyxin");

    /**
     * Part (ii), reference-only lines for every kind, by name and in order (Erratum 3 to 5e, E62): the lines of
     * families 1 to 3 that turned a test of the shared lists red in step M6.9d's trial. One did: {@code choice(s)}
     * alone, in the frontend's {@code d51.test.ts}, the scan helper's own test and no page's (Erratum 4 to 5e, E162).
     */
    static final List<String> EVERY_KIND_LINES = List.of("\\bchoices?\\b");

    /**
     * Part (iii), reference-only lines for the expert vocabulary only, by name and in order: E62's family 4, the alert
     * and severity wordings (decision D337 (6); step M6.9c).
     */
    static final List<String> EXPERT_VOCABULARY_LINES = List.of(
            "\\balerts?\\b", "\\bwarnings?\\b", "\\burgent\\b", "\\bcritical\\b", "\\bsevere\\b", "\\bseverity\\b");

    @Test
    void partOneIsTheTreatmentListThenTheBannedListLessItsNamedAgentLines() {
        assertThat(part(1)).containsExactlyElementsOf(expected(lines(TREATMENT), lines(BANNED)));
    }

    @Test
    void eachMarkerLineStandsOnceAndPartTwosComesFirst() {
        List<String> raw = rawLines(MAIN);
        assertThat(Collections.frequency(raw, ReferenceTextScan.EVERY_KIND_MARKER))
                .isOne();
        assertThat(Collections.frequency(raw, ReferenceTextScan.EXPERT_VOCABULARY_MARKER))
                .isOne();
        assertThat(raw.indexOf(ReferenceTextScan.EVERY_KIND_MARKER))
                .isLessThan(raw.indexOf(ReferenceTextScan.EXPERT_VOCABULARY_MARKER));
        assertThat(rawLines(TREATMENT))
                .as("the shared lists never hold a marker line")
                .noneMatch(line -> line.startsWith("#@"));
        assertThat(rawLines(BANNED)).noneMatch(line -> line.startsWith("#@"));
    }

    @Test
    void partsTwoAndThreeHoldExactlyTheLinesNamedHereInTheirOrder() {
        assertThat(part(2)).containsExactlyElementsOf(EVERY_KIND_LINES);
        assertThat(part(3)).containsExactlyElementsOf(EXPERT_VOCABULARY_LINES);
    }

    @Test
    void theScanReadsTheSamePartsFromTheClasspath() {
        ReferenceTextScan.Parts parts = ReferenceTextScan.parts(
                new DefaultResourceLoader().getResource(ReferenceTextScan.WORD_LIST_LOCATION),
                ReferenceTextScan.WORD_LIST);
        assertThat(parts.shared()).as("part (i)").containsExactlyElementsOf(part(1));
        assertThat(parts.everyKind()).as("part (ii)").containsExactlyElementsOf(part(2));
        assertThat(parts.expertVocabulary()).as("part (iii)").containsExactlyElementsOf(part(3));
    }

    @Test
    void theRankingAndChoiceLinesAreInPartOneAndNoAgentLineIsInAnyPart() {
        assertThat(part(1)).contains("recommend", "first[- ]choice", "first[- ]line", "best (drug|antibiotic)");
        for (int part = 1; part <= 3; part++) {
            assertThat(part(part)).as("part %s", part).doesNotContainAnyElementsOf(AGENT_LINES);
        }
        assertThat(lines(BANNED))
                .as("every named agent line is a line of banned-words.txt (no stale name here)")
                .containsAll(AGENT_LINES);
    }

    @Test
    void aLineAddedToEitherTestListWithoutPartOneFails() {
        List<String> treatment = new ArrayList<>(lines(TREATMENT));
        treatment.add("\\bdose\\b");
        assertThat(part(1)).isNotEqualTo(expected(treatment, lines(BANNED)));

        List<String> banned = new ArrayList<>(lines(BANNED));
        banned.add("preferred");
        assertThat(part(1)).isNotEqualTo(expected(lines(TREATMENT), banned));

        // A new agent line is left out of part (i) only once it is named in AGENT_LINES.
        List<String> withAgent = new ArrayList<>(lines(BANNED));
        withAgent.add("cefoperazone");
        assertThat(part(1)).isNotEqualTo(expected(lines(TREATMENT), withAgent));
    }

    @Test
    void aLineAddedToAReferenceOnlyPartWithoutItsNameHereFails() {
        List<String> everyKind = new ArrayList<>(part(2));
        everyKind.add("\\btest-only word\\b");
        assertThat(everyKind).isNotEqualTo(EVERY_KIND_LINES);

        List<String> expertVocabulary = new ArrayList<>(part(3));
        expertVocabulary.add("\\btest-only word\\b");
        assertThat(expertVocabulary).isNotEqualTo(EXPERT_VOCABULARY_LINES);
    }

    /** The main copy's part (i) the two test lists ask for. */
    private static List<String> expected(List<String> treatment, List<String> banned) {
        List<String> expected = new ArrayList<>(treatment);
        banned.stream().filter(line -> !AGENT_LINES.contains(line)).forEach(expected::add);
        return expected;
    }

    /**
     * Part {@code number} (1, 2 or 3) of the main copy, read by this test's own reader: the alternatives before the
     * first marker line, between the two, and after the second.
     */
    private static List<String> part(int number) {
        List<String> raw = rawLines(MAIN);
        int everyKind = raw.indexOf(ReferenceTextScan.EVERY_KIND_MARKER);
        int expertVocabulary = raw.indexOf(ReferenceTextScan.EXPERT_VOCABULARY_MARKER);
        assertThat(everyKind).as("part (ii)'s marker line").isNotNegative();
        assertThat(expertVocabulary).as("part (iii)'s marker line").isGreaterThan(everyKind);
        List<String> slice = switch (number) {
            case 1 -> raw.subList(0, everyKind);
            case 2 -> raw.subList(everyKind + 1, expertVocabulary);
            case 3 -> raw.subList(expertVocabulary + 1, raw.size());
            default -> throw new IllegalArgumentException("A part is 1, 2 or 3.");
        };
        return alternatives(slice);
    }

    /** A test list's alternatives, read as {@code D51Lists} and the scan read them. */
    private static List<String> lines(Path file) {
        return alternatives(rawLines(file));
    }

    private static List<String> alternatives(List<String> raw) {
        return raw.stream()
                .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                .toList();
    }

    /** Every line of {@code file}, stripped, blank and comment lines included. */
    private static List<String> rawLines(Path file) {
        try {
            return Files.readAllLines(file, StandardCharsets.UTF_8).stream()
                    .map(String::strip)
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
