package gy.gov.moh.nphrl.labplatform.qc.internal.evaluation;

import static gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcStreamFixture.at;
import static gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcStreamFixture.codes;
import static gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcStreamFixture.day;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.qc.internal.QcRunStatus;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The Westgard vectors W1-W16 of {@code lab-qc-statistics/test-vectors.md}, exactly: target mean 100.0, target SD
 * 2.0 for every lot (level 2 uses the same targets). "Prev" readings are earlier readings of the same level in
 * earlier runs, one run per day.
 */
class QcEvaluatorWestgardVectorsTest {

    private final QcStreamFixture f = new QcStreamFixture();
    private final QcLotTargets level1 = f.numericLot(1, "100.0", "2.0");
    private final QcLotTargets level2 = f.numericLot(2, "100.0", "2.0");

    /** One reading per run per day on level 1, oldest first. */
    private List<QcReading> series(QcLotTargets lot, String... values) {
        List<QcReading> readings = new ArrayList<>();
        for (int i = 0; i < values.length; i++) {
            readings.add(f.numeric(f.id(), lot, day(i), values[i]));
        }
        return readings;
    }

    private static QcReading last(List<QcReading> readings) {
        return readings.getLast();
    }

    private static QcRunStatus statusOf(QcStreamEvaluation evaluation, QcReading reading) {
        return evaluation.run(reading.runId()).status();
    }

    @Test
    void w1_beyond2SdIsAWarning() {
        List<QcReading> readings = series(level1, "104.5");

        QcStreamEvaluation result = QcEvaluator.evaluateStream(readings);

        assertThat(result.reading(last(readings).id()).zScore()).isEqualByComparingTo("2.25");
        assertThat(codes(result, last(readings))).containsExactly("1-2s");
        assertThat(statusOf(result, last(readings))).isEqualTo(QcRunStatus.WARNING);
    }

    @Test
    void w2_beyond3SdIsAWarningAndAReject() {
        List<QcReading> readings = series(level1, "106.2");

        QcStreamEvaluation result = QcEvaluator.evaluateStream(readings);

        assertThat(result.reading(last(readings).id()).zScore()).isEqualByComparingTo("3.1");
        assertThat(codes(result, last(readings))).containsExactly("1-2s", "1-3s");
        assertThat(statusOf(result, last(readings))).isEqualTo(QcRunStatus.REJECTED);
    }

    @Test
    void w3_exactly2SdIsNotBeyond() {
        List<QcReading> readings = series(level1, "104.0");

        QcStreamEvaluation result = QcEvaluator.evaluateStream(readings);

        assertThat(result.reading(last(readings).id()).zScore()).isEqualByComparingTo("2");
        assertThat(codes(result, last(readings))).isEmpty();
        assertThat(statusOf(result, last(readings))).isEqualTo(QcRunStatus.ACCEPTED);
    }

    @Test
    void w4_exactly3SdIsOnly1_2s() {
        List<QcReading> readings = series(level1, "106.0");

        QcStreamEvaluation result = QcEvaluator.evaluateStream(readings);

        assertThat(codes(result, last(readings))).containsExactly("1-2s");
        assertThat(statusOf(result, last(readings))).isEqualTo(QcRunStatus.WARNING);
    }

    @Test
    void w5_2_2sAcrossRuns() {
        List<QcReading> readings = series(level1, "104.4", "104.6");

        QcStreamEvaluation result = QcEvaluator.evaluateStream(readings);

        assertThat(codes(result, readings.getFirst())).containsExactly("1-2s");
        assertThat(codes(result, last(readings))).containsExactly("1-2s", "2-2s");
        assertThat(statusOf(result, last(readings))).isEqualTo(QcRunStatus.REJECTED);
        assertThat(statusOf(result, readings.getFirst())).isEqualTo(QcRunStatus.WARNING);
    }

    @Test
    void w6_oppositeLimitsAcrossRunsAreNot2_2s() {
        List<QcReading> readings = series(level1, "104.4", "95.5");

        QcStreamEvaluation result = QcEvaluator.evaluateStream(readings);

        assertThat(result.reading(last(readings).id()).zScore()).isEqualByComparingTo("-2.25");
        assertThat(codes(result, last(readings))).containsExactly("1-2s");
        assertThat(statusOf(result, last(readings))).isEqualTo(QcRunStatus.WARNING);
    }

    @Test
    void w7_2_2sWithinARun() {
        UUID run = f.id();
        QcReading l1 = f.numeric(run, level1, at(0, 0), "104.6");
        QcReading l2 = f.numeric(run, level2, at(0, 5), "104.2");

        QcStreamEvaluation result = QcEvaluator.evaluateStream(List.of(l1, l2));

        assertThat(codes(result, l1)).containsExactly("1-2s");
        // Attached to the reading that completes the pattern: the later one in (measured_at, id) order.
        assertThat(codes(result, l2)).containsExactly("1-2s", "2-2s");
        assertThat(result.run(run).status()).isEqualTo(QcRunStatus.REJECTED);
        assertThat(result.run(run).violations()).extracting(v -> v.code()).containsExactlyInAnyOrder("1-2s", "2-2s");
    }

    @Test
    void w8_r4sWithinARun() {
        UUID run = f.id();
        QcReading l1 = f.numeric(run, level1, at(0, 0), "104.4");
        QcReading l2 = f.numeric(run, level2, at(0, 5), "95.8");

        QcStreamEvaluation result = QcEvaluator.evaluateStream(List.of(l1, l2));

        assertThat(codes(result, l1)).containsExactly("1-2s");
        assertThat(codes(result, l2)).containsExactly("1-2s", "R-4s");
        assertThat(result.run(run).status()).isEqualTo(QcRunStatus.REJECTED);
    }

    @Test
    void w9_oppositeLimitsAcrossRunsAreNotR4s() {
        List<QcReading> readings = series(level1, "104.4", "95.8");

        QcStreamEvaluation result = QcEvaluator.evaluateStream(readings);

        assertThat(codes(result, readings.getFirst())).containsExactly("1-2s");
        assertThat(codes(result, last(readings))).containsExactly("1-2s");
        assertThat(statusOf(result, last(readings))).isEqualTo(QcRunStatus.WARNING);
    }

    @Test
    void w10_4_1s() {
        List<QcReading> readings = series(level1, "102.4", "103.0", "102.2", "102.6");

        QcStreamEvaluation result = QcEvaluator.evaluateStream(readings);

        for (int i = 0; i < 3; i++) {
            assertThat(codes(result, readings.get(i))).isEmpty();
        }
        assertThat(codes(result, last(readings))).containsExactly("4-1s");
        assertThat(statusOf(result, last(readings))).isEqualTo(QcRunStatus.REJECTED);
    }

    @Test
    void w11_not4_1sWhenOneReadingIsWithin1Sd() {
        List<QcReading> readings = series(level1, "102.4", "103.0", "101.8", "102.6");

        QcStreamEvaluation result = QcEvaluator.evaluateStream(readings);

        assertThat(readings)
                .allSatisfy(reading -> assertThat(codes(result, reading)).isEmpty());
        assertThat(statusOf(result, last(readings))).isEqualTo(QcRunStatus.ACCEPTED);
    }

    private static final String[] W12 = {
        "100.6", "101.0", "100.4", "101.4", "100.2", "100.8", "101.2", "100.6", "100.4", "101.0"
    };

    @Test
    void w12_10x() {
        List<QcReading> readings = series(level1, W12);

        QcStreamEvaluation result = QcEvaluator.evaluateStream(readings);

        for (int i = 0; i < 9; i++) {
            assertThat(codes(result, readings.get(i))).isEmpty();
        }
        assertThat(codes(result, last(readings))).containsExactly("10x");
        assertThat(statusOf(result, last(readings))).isEqualTo(QcRunStatus.REJECTED);
    }

    @Test
    void w13_aZOfExactly0Breaks10x() {
        String[] values = W12.clone();
        values[4] = "100.0";
        List<QcReading> readings = series(level1, values);

        QcStreamEvaluation result = QcEvaluator.evaluateStream(readings);

        assertThat(result.reading(readings.get(4).id()).zScore()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(readings)
                .allSatisfy(reading -> assertThat(codes(result, reading)).isEmpty());
        assertThat(statusOf(result, last(readings))).isEqualTo(QcRunStatus.ACCEPTED);
    }

    @Test
    void w14_aLotChangeResetsTheSequence() {
        QcLotTargets otherLot = f.numericLot(1, "100.0", "2.0");
        QcReading previous = f.numeric(f.id(), otherLot, day(0), "104.4");
        QcReading now = f.numeric(f.id(), level1, day(1), "104.6");

        QcStreamEvaluation result = QcEvaluator.evaluateStream(List.of(previous, now));

        assertThat(codes(result, now)).containsExactly("1-2s");
        assertThat(result.run(now.runId()).status()).isEqualTo(QcRunStatus.WARNING);
    }

    @Test
    void w15_aTargetSdOf0IsAValidationErrorAndNothingIsEvaluated() {
        QcLotTargets misconfigured = f.numericLot(1, "100.0", "0");
        List<QcReading> readings =
                List.of(f.numeric(f.id(), level1, day(0), "104.5"), f.numeric(f.id(), misconfigured, day(1), "100.0"));

        assertThatThrownBy(() -> QcEvaluator.evaluateStream(readings))
                .isInstanceOf(InvalidQcStreamException.class)
                .hasMessageContaining("target SD");
    }

    @Test
    void w15_aNegativeTargetSdIsAValidationErrorToo() {
        QcLotTargets misconfigured = f.numericLot(1, "100.0", "-2.0");
        List<QcReading> readings = List.of(f.numeric(f.id(), misconfigured, day(0), "100.0"));

        assertThatThrownBy(() -> QcEvaluator.evaluateStream(readings))
                .isInstanceOf(InvalidQcStreamException.class)
                .hasMessageContaining("target SD");
    }

    @Test
    void w16_nineOnTheSameSideAreNot10x() {
        String[] nine = java.util.Arrays.copyOf(W12, 9);
        List<QcReading> readings = series(level1, nine);

        QcStreamEvaluation result = QcEvaluator.evaluateStream(readings);

        assertThat(readings)
                .allSatisfy(reading -> assertThat(codes(result, reading)).isEmpty());
        assertThat(statusOf(result, last(readings))).isEqualTo(QcRunStatus.ACCEPTED);
    }
}
