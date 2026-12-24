package gy.gov.moh.nphrl.labplatform.seed.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.seed.internal.SeedEvaluationGolden.Evaluation;
import gy.gov.moh.nphrl.labplatform.seed.internal.SeedEvaluationGolden.Finding;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * The seed's complete evaluation against the reviewed golden file (plan S2.3b), on the pure engine:
 * {@code QcSeedBackfillIT} makes the same comparison on what the backfill stored in PostgreSQL. The rule vectors stay
 * separate (S2.2). See {@link SeedEvaluationGolden} for how to regenerate the file.
 */
class QcSeedGoldenFileTest {

    private static final Evaluation EVALUATION = SeedEvaluationGolden.ofGeneratedSeed();

    @Test
    void theEvaluationEqualsTheReviewedFileExactly() {
        String rendered = SeedEvaluationGolden.render(EVALUATION);
        if (Boolean.getBoolean(SeedEvaluationGolden.UPDATE_PROPERTY)) {
            SeedEvaluationGolden.writeFile(rendered);
        }

        assertThat(rendered).isEqualTo(SeedEvaluationGolden.readFile());
    }

    @Test
    void thePlantedNarrativeIsThere() {
        assertPlantedNarrative(EVALUATION.findings());
    }

    @Test
    void everyFindingOutsideThePlantedProblemsIsOnlyAWarning() {
        Set<String> rejectPlaces = EVALUATION.findings().stream()
                .filter(Finding::rejects)
                .map(QcSeedGoldenFileTest::place)
                .collect(Collectors.toCollection(TreeSet::new));

        assertThat(rejectPlaces).isEqualTo(plantedRejectPlaces());
    }

    @Test
    void everyTestHasAThirtyDayWindowWithoutARejectRule() {
        assertThirtyCleanDays(EVALUATION);
    }

    /** The planted problems, stated independently of the file (plan S2.3b, synthetic-data skill). */
    static void assertPlantedNarrative(List<Finding> findings) {
        Map<String, List<String>> rules =
                findings.stream().collect(Collectors.toMap(QcSeedGoldenFileTest::place, Finding::rules));

        for (int day = 150; day <= 152; day++) {
            assertThat(rules).as("glucose L2 day %s", day).doesNotContainKey("glucose L2 day " + day);
        }
        for (int day = 153; day <= 158; day++) {
            assertThat(rules.get("glucose L2 day " + day)).as("day %s", day).containsExactly("4-1s");
        }
        for (int day = 159; day <= 165; day++) {
            assertThat(rules.get("glucose L2 day " + day)).as("day %s", day).containsExactly("4-1s", "10x");
        }
        assertThat(rules.get("creatinine L1 day 120")).containsExactly("1-2s", "1-3s");
        assertThat(rules.get("haemoglobin L1 day 60")).containsExactly("1-2s");
        assertThat(rules.get("haemoglobin L1 day 61")).containsExactly("1-2s", "2-2s");
        assertThat(rules.get("dengue_igm Positive control day 140")).containsExactly("KIT_CONTROL_MISMATCH");
        // S3.13 U4a4b: the HIV ELISA's antigen positive control on day 103, its two negative controls on day 137.
        assertThat(rules.get("hiv_elisa L4 day 103")).containsExactly("KIT_LIMIT");
        assertThat(rules.get("hiv_elisa L1 day 137")).containsExactly("KIT_LIMIT");
        assertThat(rules.get("hiv_elisa L2 day 137")).containsExactly("KIT_LIMIT");
        assertThat(findings)
                .filteredOn(finding -> finding.test().equals("hiv_elisa"))
                .extracting(Finding::control)
                .containsExactlyInAnyOrder(
                        "Antigen positive control", "Negative control mean", "Highest negative control");
    }

    static void assertThirtyCleanDays(Evaluation evaluation) {
        Map<String, Set<Integer>> rejectDays = new TreeMap<>();
        evaluation.runs().keySet().forEach(test -> rejectDays.put(test, new TreeSet<>()));
        evaluation.findings().stream()
                .filter(Finding::rejects)
                .forEach(finding -> rejectDays.get(finding.test()).add(finding.day()));

        // Seven tests, and the HIV ELISA from S3.13 U4a4b.
        assertThat(rejectDays).hasSize(8);
        rejectDays.forEach((test, days) -> {
            int longest = 0;
            int current = 0;
            for (int day = 0; day < SeedContext.DAYS; day++) {
                current = days.contains(day) ? 0 : current + 1;
                longest = Math.max(longest, current);
            }
            assertThat(longest)
                    .as("longest stretch without a reject rule for %s", test)
                    .isGreaterThanOrEqualTo(30);
        });
    }

    private static Set<String> plantedRejectPlaces() {
        List<String> places = new ArrayList<>(List.of(
                "creatinine L1 day 120",
                "haemoglobin L1 day 61",
                "dengue_igm Positive control day 140",
                "hiv_elisa L4 day 103",
                "hiv_elisa L1 day 137",
                "hiv_elisa L2 day 137"));
        for (int day = 153; day <= 165; day++) {
            places.add("glucose L2 day " + day);
        }
        return new TreeSet<>(places);
    }

    private static String place(Finding finding) {
        String control = finding.level() != null ? "L" + finding.level() : finding.control();
        return finding.test() + " " + control + " day " + finding.day();
    }
}
