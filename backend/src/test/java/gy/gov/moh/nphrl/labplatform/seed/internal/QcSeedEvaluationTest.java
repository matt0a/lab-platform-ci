package gy.gov.moh.nphrl.labplatform.seed.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.qc.internal.LimitSide;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcRunStatus;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcViolation;
import gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcEvaluator;
import gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcLotTargets;
import gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcReading;
import gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcStreamEvaluation;
import gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.ReadingEvaluation;
import gy.gov.moh.nphrl.labplatform.seed.internal.QcSeedData.Lot;
import gy.gov.moh.nphrl.labplatform.seed.internal.QcSeedData.Measurement;
import gy.gov.moh.nphrl.labplatform.seed.internal.QcSeedData.Run;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * The S1.10 seed's planted QC problems, generated in memory with the pinned anchor 2026-11-16 and evaluated by the
 * S2.2 engine, one test's complete stream at a time (plan S2.2; the reviewed golden file of every finding is S2.3b).
 * The engine must find exactly the planted reject rules, and its 1-2s warnings and z-scores must agree with the
 * seed's independent reference evaluation ({@link ReferenceRejectRules}).
 */
class QcSeedEvaluationTest {

    private static final LocalDate ANCHOR = LocalDate.parse("2026-11-16");
    private static final QcSeedData DATA = new QcSeedGenerator().generate(RealQcConfig.load(), SeedContext.of(ANCHOR));
    private static final Map<UUID, Lot> LOTS =
            DATA.lots().stream().collect(Collectors.toMap(Lot::id, Function.identity()));
    private static final Map<UUID, Run> RUNS =
            DATA.runs().stream().collect(Collectors.toMap(Run::id, Function.identity()));

    /** Test definition → the engine's evaluation of that test's complete stream. */
    private static final Map<UUID, QcStreamEvaluation> EVALUATIONS = evaluateEveryTest();

    private static Map<UUID, QcStreamEvaluation> evaluateEveryTest() {
        Map<UUID, List<QcReading>> byTest = new LinkedHashMap<>();
        for (Measurement m : DATA.measurements()) {
            byTest.computeIfAbsent(m.testDefinitionId(), test -> new ArrayList<>())
                    .add(reading(m));
        }
        Map<UUID, QcStreamEvaluation> evaluations = new LinkedHashMap<>();
        byTest.forEach((test, readings) -> evaluations.put(test, QcEvaluator.evaluateStream(readings)));
        return evaluations;
    }

    /** One branch per control type (S3.13 U4a4b); any other type throws. */
    private static QcReading reading(Measurement m) {
        Lot lot = LOTS.get(m.lotId());
        return switch (lot.controlType()) {
            case QcSeedData.NUMERIC -> {
                QcLotTargets targets = QcLotTargets.numeric(lot.id(), lot.level(), lot.targetMean(), lot.targetSd());
                yield QcReading.numeric(m.id(), m.runId(), targets, m.measuredAt(), m.valueNumeric());
            }
            case QcSeedData.CATEGORICAL -> {
                QcLotTargets targets = QcLotTargets.categorical(lot.id(), lot.expectedValue());
                yield QcReading.categorical(m.id(), m.runId(), targets, m.measuredAt(), m.valueText());
            }
            case QcSeedData.LIMIT -> {
                QcLotTargets targets =
                        QcLotTargets.limit(lot.id(), lot.level(), LimitSide.valueOf(lot.limitSide()), lot.limitValue());
                yield QcReading.limit(m.id(), m.runId(), targets, m.measuredAt(), m.valueNumeric());
            }
            default -> throw new IllegalArgumentException("unknown control type " + lot.controlType());
        };
    }

    private static ReadingEvaluation evaluation(Measurement m) {
        return EVALUATIONS.get(m.testDefinitionId()).reading(m.id());
    }

    private static String where(Measurement m) {
        Lot lot = LOTS.get(m.lotId());
        String control = lot.level() != null ? "L" + lot.level() : lot.controlName();
        return lot.testCode() + " " + control + " day " + m.day() + " ";
    }

    /** Every finding of the engine except 1-2s warnings, e.g. {@code "glucose L2 day 153 4-1s"}. */
    private static TreeSet<String> rejectFindings() {
        TreeSet<String> findings = new TreeSet<>();
        for (Measurement m : DATA.measurements()) {
            for (QcViolation violation : evaluation(m).violations()) {
                if (violation != QcViolation.RULE_1_2S) {
                    findings.add(where(m) + violation.code());
                }
            }
        }
        return findings;
    }

    @Test
    void theEngineFindsExactlyThePlantedRejectRules() {
        List<String> expected = new ArrayList<>();
        expected.add("creatinine L1 day 120 1-3s");
        expected.add("haemoglobin L1 day 61 2-2s");
        expected.addAll(ReferenceRejectRules.range("glucose L2", 153, 165, "4-1s"));
        expected.addAll(ReferenceRejectRules.range("glucose L2", 159, 165, "10x"));
        expected.add("dengue_igm Positive control day 140 KIT_CONTROL_MISMATCH");
        // S3.13 U4a4b: the HIV ELISA's antigen positive control on day 103, its negative controls on day 137.
        expected.add("hiv_elisa L4 day 103 KIT_LIMIT");
        expected.add("hiv_elisa L1 day 137 KIT_LIMIT");
        expected.add("hiv_elisa L2 day 137 KIT_LIMIT");

        assertThat(rejectFindings()).containsExactlyInAnyOrderElementsOf(expected);
    }

    @Test
    void theOutliersCarryTheirWarningsAndTheShiftHasNone() {
        Map<String, Set<String>> codesByPlace = new HashMap<>();
        for (Measurement m : DATA.measurements()) {
            codesByPlace.put(
                    where(m).strip(),
                    evaluation(m).violations().stream().map(QcViolation::code).collect(Collectors.toSet()));
        }

        assertThat(codesByPlace.get("creatinine L1 day 120")).containsExactlyInAnyOrder("1-2s", "1-3s");
        assertThat(codesByPlace.get("haemoglobin L1 day 60")).containsExactly("1-2s");
        assertThat(codesByPlace.get("haemoglobin L1 day 61")).containsExactlyInAnyOrder("1-2s", "2-2s");
        assertThat(codesByPlace.get("glucose L2 day 159")).containsExactlyInAnyOrder("4-1s", "10x");
        for (int day = 150; day <= 165; day++) {
            assertThat(codesByPlace.get("glucose L2 day " + day)).doesNotContain("1-2s");
        }
    }

    @Test
    void warningsAndZScoresAgreeWithTheReferenceEvaluation() {
        TreeSet<String> warnings = new TreeSet<>();
        for (Measurement m : DATA.measurements()) {
            ReadingEvaluation evaluation = evaluation(m);
            switch (m.controlType()) {
                case QcSeedData.NUMERIC ->
                    assertThat(evaluation.zScore())
                            .isEqualByComparingTo(ReferenceRejectRules.z(m, LOTS.get(m.lotId())));
                case QcSeedData.CATEGORICAL ->
                    assertThat(evaluation.zScore()).as("a kit control has no z").isNull();
                case QcSeedData.LIMIT ->
                    assertThat(evaluation.zScore())
                            .as("a limit control has no z")
                            .isNull();
                default -> throw new AssertionError("unknown control type " + m.controlType());
            }
            if (evaluation.violations().contains(QcViolation.RULE_1_2S)) {
                warnings.add(where(m) + "1-2s");
            }
        }

        assertThat(warnings).isEqualTo(ReferenceRejectRules.warnings(DATA));
    }

    @Test
    void onlyThePlantedRunsAreRejected() {
        TreeSet<String> rejectedRuns = new TreeSet<>();
        int evaluatedRuns = 0;
        for (QcStreamEvaluation evaluation : EVALUATIONS.values()) {
            for (var run : evaluation.runs()) {
                evaluatedRuns++;
                assertThat(run.status()).isIn(QcRunStatus.ACCEPTED, QcRunStatus.WARNING, QcRunStatus.REJECTED);
                if (run.status() == QcRunStatus.REJECTED) {
                    Run seeded = RUNS.get(run.runId());
                    String test = DATA.lots().stream()
                            .filter(lot -> lot.testDefinitionId().equals(seeded.testDefinitionId()))
                            .findFirst()
                            .orElseThrow()
                            .testCode();
                    rejectedRuns.add(test + " day " + seeded.day());
                }
            }
        }

        List<String> expected = new ArrayList<>(List.of(
                "creatinine day 120",
                "haemoglobin day 61",
                "dengue_igm day 140",
                "hiv_elisa day 103",
                "hiv_elisa day 137"));
        for (int day = 153; day <= 165; day++) {
            expected.add("glucose day " + day);
        }
        assertThat(rejectedRuns).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(evaluatedRuns).isEqualTo(DATA.runs().size());
    }
}
