package gy.gov.moh.nphrl.labplatform.qc.internal.evaluation;

import static gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcStreamFixture.at;
import static gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcStreamFixture.codes;
import static gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcStreamFixture.day;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.qc.internal.ControlType;
import gy.gov.moh.nphrl.labplatform.qc.internal.LimitSide;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcRunStatus;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcViolation;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The kit-limit vectors K1-K18 of {@code lab-qc-statistics/test-vectors.md} ("Kit limit (ELISA controls)", plan S3.13
 * U4a, D107), exactly. The four HIV Ag/Ab ELISA controls: level 1 negative control mean below 0.150, level 2 highest
 * negative control below 0.170, level 3 antibody positive control above 0.900, level 4 antigen positive control above
 * 0.900. A reading on its limit is outside it; values are compared exactly as BigDecimal (scale ignored); a reading
 * outside its limit gets {@code KIT_LIMIT} and never a z-score; any {@code KIT_LIMIT} rejects the run.
 */
class QcEvaluatorKitLimitVectorsTest {

    private final QcStreamFixture f = new QcStreamFixture();
    private final QcLotTargets ncMean = f.limitLot(1, LimitSide.BELOW, "0.150");
    private final QcLotTargets highestNc = f.limitLot(2, LimitSide.BELOW, "0.170");
    private final QcLotTargets abPc = f.limitLot(3, LimitSide.ABOVE, "0.900");
    private final QcLotTargets agPc = f.limitLot(4, LimitSide.ABOVE, "0.900");

    private QcLotTargets lot(int level) {
        return switch (level) {
            case 1 -> ncMean;
            case 2 -> highestNc;
            case 3 -> abPc;
            case 4 -> agPc;
            default -> throw new IllegalArgumentException("no ELISA control at level " + level);
        };
    }

    // ---- K1-K12: one reading, judged on its own value ----

    @ParameterizedTest(name = "{0}: level {1} reads {2}, outside its limit: {3}")
    @CsvSource({
        "K1,  1, 0.149,  false",
        "K2,  1, 0.150,  true",
        "K3,  1, 0.1500, true",
        "K4,  1, 0.1499, false",
        "K5,  2, 0.169,  false",
        "K6,  2, 0.170,  true",
        "K7,  2, 0.171,  true",
        "K8,  3, 0.901,  false",
        "K9,  3, 0.900,  true",
        "K10, 3, 0.9,    true",
        "K11, 4, 0.899,  true",
        "K12, 1, 0.000,  false"
    })
    void k1ToK12_aReadingIsOutsideItsLimitOnlyWhenNotStrictlyOnItsSide(
            String vector, int level, String value, boolean outside) {
        QcReading reading = f.limit(f.id(), lot(level), day(0), value);

        QcStreamEvaluation result = QcEvaluator.evaluateStream(List.of(reading));

        assertThat(result.reading(reading.id()).zScore()).as(vector).isNull();
        if (outside) {
            assertThat(codes(result, reading)).as(vector).containsExactly("KIT_LIMIT");
            assertThat(result.run(reading.runId()).status()).as(vector).isEqualTo(QcRunStatus.REJECTED);
            assertThat(result.run(reading.runId()).violations()).as(vector).containsExactly(QcViolation.KIT_LIMIT);
        } else {
            assertThat(codes(result, reading)).as(vector).isEmpty();
            assertThat(result.run(reading.runId()).status()).as(vector).isEqualTo(QcRunStatus.ACCEPTED);
        }
    }

    // ---- K13-K15: one run of the four controls ----

    @Test
    void k13_allFourWithinTheirLimitsAcceptTheRun() {
        UUID run = f.id();
        List<QcReading> readings = List.of(
                f.limit(run, ncMean, day(0), "0.149"),
                f.limit(run, highestNc, day(0), "0.169"),
                f.limit(run, abPc, day(0), "0.901"),
                f.limit(run, agPc, day(0), "0.901"));

        QcStreamEvaluation result = QcEvaluator.evaluateStream(readings);

        assertThat(result.run(run).status()).isEqualTo(QcRunStatus.ACCEPTED);
        assertThat(result.run(run).violations()).isEmpty();
        assertThat(readings).allSatisfy(reading -> {
            assertThat(codes(result, reading)).isEmpty();
            assertThat(result.reading(reading.id()).zScore()).isNull();
        });
    }

    @Test
    void k14_anAntigenPositiveControlBelowItsLimitRejectsTheRunOnLevel4Only() {
        UUID run = f.id();
        QcReading l1 = f.limit(run, ncMean, day(0), "0.149");
        QcReading l2 = f.limit(run, highestNc, day(0), "0.169");
        QcReading l3 = f.limit(run, abPc, day(0), "0.901");
        QcReading l4 = f.limit(run, agPc, day(0), "0.899");

        QcStreamEvaluation result = QcEvaluator.evaluateStream(List.of(l1, l2, l3, l4));

        assertThat(result.run(run).status()).isEqualTo(QcRunStatus.REJECTED);
        assertThat(codes(result, l1)).isEmpty();
        assertThat(codes(result, l2)).isEmpty();
        assertThat(codes(result, l3)).isEmpty();
        assertThat(codes(result, l4)).containsExactly("KIT_LIMIT");
    }

    @Test
    void k15_bothNegativeControlsOnTheirLimitsGiveOneRuleForTheRun() {
        UUID run = f.id();
        QcReading l1 = f.limit(run, ncMean, day(0), "0.150");
        QcReading l2 = f.limit(run, highestNc, day(0), "0.170");
        QcReading l3 = f.limit(run, abPc, day(0), "0.901");
        QcReading l4 = f.limit(run, agPc, day(0), "0.901");

        QcStreamEvaluation result = QcEvaluator.evaluateStream(List.of(l1, l2, l3, l4));

        assertThat(result.run(run).status()).isEqualTo(QcRunStatus.REJECTED);
        assertThat(codes(result, l1)).containsExactly("KIT_LIMIT");
        assertThat(codes(result, l2)).containsExactly("KIT_LIMIT");
        assertThat(codes(result, l3)).isEmpty();
        assertThat(codes(result, l4)).isEmpty();
        // The run's rule set is {KIT_LIMIT}: one rule, so one alert for the run.
        assertThat(result.run(run).violations()).containsExactly(QcViolation.KIT_LIMIT);
    }

    // ---- K16: no Westgard rules on limit controls ----

    @Test
    void k16_tenRunsWithTheAntigenPositiveControlAt2000BreakNoRule() {
        List<QcReading> readings = new ArrayList<>();
        for (int run = 0; run < 10; run++) {
            readings.add(f.limit(f.id(), agPc, day(run), "2.000"));
        }

        QcStreamEvaluation result = QcEvaluator.evaluateStream(readings);

        assertThat(readings).allSatisfy(reading -> {
            assertThat(codes(result, reading)).isEmpty();
            assertThat(result.reading(reading.id()).zScore()).isNull();
            assertThat(result.run(reading.runId()).status()).isEqualTo(QcRunStatus.ACCEPTED);
        });
    }

    // ---- K17-K18: a misconfigured limit lot ----

    @Test
    void k17_aLimitLotWithNoSideIsRefusedAndNothingIsEvaluated() {
        QcLotTargets noSide =
                new QcLotTargets(f.id(), ControlType.LIMIT, 4, null, null, null, null, new BigDecimal("0.900"));
        List<QcReading> readings =
                List.of(f.limit(f.id(), ncMean, day(0), "0.149"), f.limit(f.id(), noSide, day(0), "0.950"));

        assertThatThrownBy(() -> QcEvaluator.evaluateStream(readings))
                .isInstanceOf(InvalidQcStreamException.class)
                .hasMessageContaining(noSide.lotId().toString())
                .hasMessageContaining("kit limit side");
    }

    @Test
    void k18_aLimitLotWithNoLimitValueIsRefusedAndNothingIsEvaluated() {
        QcLotTargets noValue = new QcLotTargets(f.id(), ControlType.LIMIT, 4, null, null, null, LimitSide.ABOVE, null);
        List<QcReading> readings =
                List.of(f.limit(f.id(), ncMean, day(0), "0.149"), f.limit(f.id(), noValue, day(0), "0.950"));

        assertThatThrownBy(() -> QcEvaluator.evaluateStream(readings))
                .isInstanceOf(InvalidQcStreamException.class)
                .hasMessageContaining(noValue.lotId().toString())
                .hasMessageContaining("kit limit value");
    }

    // ---- the evaluation does not depend on arrival order ----

    @Test
    void k14AndK15InAnyArrivalOrderGiveTheSameResult() {
        UUID k14 = f.id();
        UUID k15 = f.id();
        List<QcReading> readings = new ArrayList<>(List.of(
                f.limit(k14, ncMean, at(0, 0), "0.149"),
                f.limit(k14, highestNc, at(0, 0), "0.169"),
                f.limit(k14, abPc, at(0, 0), "0.901"),
                f.limit(k14, agPc, at(0, 0), "0.899"),
                f.limit(k15, ncMean, at(1, 0), "0.150"),
                f.limit(k15, highestNc, at(1, 0), "0.170"),
                f.limit(k15, abPc, at(1, 0), "0.901"),
                f.limit(k15, agPc, at(1, 0), "0.901")));
        QcStreamEvaluation inOrder = QcEvaluator.evaluateStream(readings);

        List<QcReading> shuffled = new ArrayList<>(readings);
        Collections.shuffle(shuffled, new Random(20261116L));
        Collections.reverse(readings);

        assertThat(QcEvaluator.evaluateStream(shuffled)).isEqualTo(inOrder);
        assertThat(QcEvaluator.evaluateStream(readings)).isEqualTo(inOrder);
    }
}
