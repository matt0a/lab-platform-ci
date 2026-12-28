package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The main-code D51 word list of reference data ({@code config/reference/d51-words.txt}, main-application plan, stage
 * 6, 5e (h); step M6.1a) cannot drift from the tests' shared D51 lists ({@code src/test/resources/d51/}): it equals
 * {@code treatment-words.txt} line for line, then {@code banned-words.txt} line for line with only the antibiotic agent
 * lines named below left out (the ranking and choice words stay). A line added to either test list without the main
 * copy, or to the main copy alone, fails this test. Lines are compared as the lists are read (stripped; blank and
 * {@code #} lines ignored), in order.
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

    @Test
    void theMainCopyIsTheTreatmentListThenTheBannedListLessItsNamedAgentLines() {
        assertThat(lines(MAIN)).containsExactlyElementsOf(expected(lines(TREATMENT), lines(BANNED)));
        assertThat(ReferenceTextScan.lines(
                        new org.springframework.core.io.DefaultResourceLoader()
                                .getResource(ReferenceTextScan.WORD_LIST_LOCATION),
                        ReferenceTextScan.WORD_LIST))
                .as("the scan reads the same lines from the classpath")
                .containsExactlyElementsOf(lines(MAIN));
    }

    @Test
    void theRankingAndChoiceLinesAreInTheMainCopyAndNoAgentLineIs() {
        assertThat(lines(MAIN))
                .contains("recommend", "first[- ]choice", "first[- ]line", "best (drug|antibiotic)")
                .doesNotContainAnyElementsOf(AGENT_LINES);
        assertThat(lines(BANNED))
                .as("every named agent line is a line of banned-words.txt (no stale name here)")
                .containsAll(AGENT_LINES);
    }

    @Test
    void aLineAddedToEitherTestListWithoutTheMainCopyFails() {
        List<String> treatment = new ArrayList<>(lines(TREATMENT));
        treatment.add("\\bdose\\b");
        assertThat(lines(MAIN)).isNotEqualTo(expected(treatment, lines(BANNED)));

        List<String> banned = new ArrayList<>(lines(BANNED));
        banned.add("preferred");
        assertThat(lines(MAIN)).isNotEqualTo(expected(lines(TREATMENT), banned));

        // A new agent line is left out of the main copy only once it is named in AGENT_LINES.
        List<String> withAgent = new ArrayList<>(lines(BANNED));
        withAgent.add("cefoperazone");
        assertThat(lines(MAIN)).isNotEqualTo(expected(lines(TREATMENT), withAgent));
    }

    /** The main copy the two test lists ask for. */
    private static List<String> expected(List<String> treatment, List<String> banned) {
        List<String> expected = new ArrayList<>(treatment);
        banned.stream().filter(line -> !AGENT_LINES.contains(line)).forEach(expected::add);
        return expected;
    }

    /** A list's alternatives, read as {@code D51Lists} and the scan read them. */
    private static List<String> lines(Path file) {
        try {
            return Files.readAllLines(file, StandardCharsets.UTF_8).stream()
                    .map(String::strip)
                    .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
