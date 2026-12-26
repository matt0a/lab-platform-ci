package gy.gov.moh.nphrl.labplatform.qc.internal.evaluation;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.qc.internal.QcViolation;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * "Beyond k SD" is strict and exact (D11, Codex review of S2.6a round 1): a limit crossing is decided from the exact
 * difference {@code value - mean} against the exact multiple {@code k x SD}, never from the z-score rounded to 34
 * digits. With mean 100 and SD 1, a value 10^-35 above 103 rounds to z = 3 but is beyond 3 SD.
 */
class QcEvaluatorExactThresholdTest {

    private static final Instant T = Instant.parse("2026-10-01T12:00:00Z");
    private static final String TINY = "0.00000000000000000000000000000000001"; // 10^-35

    @ParameterizedTest(name = "{0}")
    @CsvSource({
        // value above or below the mean by k SD plus or minus 10^-35, and the rules it must (not) break
        "103.00000000000000000000000000000000001, '1-2s,1-3s'",
        "96.99999999999999999999999999999999999, '1-2s,1-3s'",
        "102.99999999999999999999999999999999999, '1-2s'",
        "102.00000000000000000000000000000000001, '1-2s'",
        "97.99999999999999999999999999999999999, '1-2s'",
        "101.99999999999999999999999999999999999, ''",
        "103, '1-2s'",
        "102, ''"
    })
    void aSingleReadingIsJudgedOnItsExactDistanceFromTheMean(String value, String expected) {
        QcLotTargets lot = QcLotTargets.numeric(UUID.randomUUID(), 1, new BigDecimal("100"), BigDecimal.ONE);
        QcReading reading = QcReading.numeric(UUID.randomUUID(), UUID.randomUUID(), lot, T, new BigDecimal(value));

        QcStreamEvaluation evaluation = QcEvaluator.evaluateStream(List.of(reading));

        assertThat(codes(evaluation.readings().getFirst().violations()))
                .containsExactlyInAnyOrderElementsOf(expected.isEmpty() ? List.of() : List.of(expected.split(",")));
    }

    /** The same with an SD that has no exact binary or 34-digit quotient (SD 0.15, mean 5.0). */
    @Test
    void aNonTerminatingQuotientIsStillJudgedExactly() {
        QcLotTargets lot = QcLotTargets.numeric(UUID.randomUUID(), 1, new BigDecimal("5.0"), new BigDecimal("0.15"));
        BigDecimal justAbove = new BigDecimal("5.45").add(new BigDecimal(TINY)); // 3 SD = 0.45
        BigDecimal exactly = new BigDecimal("5.45");

        QcStreamEvaluation above = QcEvaluator.evaluateStream(
                List.of(QcReading.numeric(UUID.randomUUID(), UUID.randomUUID(), lot, T, justAbove)));
        QcStreamEvaluation onLimit = QcEvaluator.evaluateStream(
                List.of(QcReading.numeric(UUID.randomUUID(), UUID.randomUUID(), lot, T, exactly)));

        assertThat(codes(above.readings().getFirst().violations())).containsExactlyInAnyOrder("1-2s", "1-3s");
        assertThat(codes(onLimit.readings().getFirst().violations())).containsExactly("1-2s");
    }

    /** Sequence and within-run rules use the same exact comparison: 2-2s, 4-1s, 10x and R-4s at the boundary. */
    @Test
    void sequenceAndWithinRunRulesAreExactToo() {
        UUID lotId = UUID.randomUUID();
        QcLotTargets level1 = QcLotTargets.numeric(lotId, 1, new BigDecimal("100"), BigDecimal.ONE);
        QcLotTargets level2 = QcLotTargets.numeric(UUID.randomUUID(), 2, new BigDecimal("200"), BigDecimal.ONE);
        BigDecimal tiny = new BigDecimal(TINY);

        // 2-2s across runs: two readings 10^-35 beyond +2 SD.
        List<QcReading> twoTwo = List.of(
                QcReading.numeric(UUID.randomUUID(), UUID.randomUUID(), level1, T, new BigDecimal("102").add(tiny)),
                QcReading.numeric(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        level1,
                        T.plusSeconds(60),
                        new BigDecimal("102").add(tiny)));
        assertThat(codes(QcEvaluator.evaluateStream(twoTwo).readings().get(1).violations()))
                .contains("2-2s");

        // 4-1s: four readings 10^-35 beyond +1 SD.
        List<QcReading> fourOne = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            fourOne.add(QcReading.numeric(
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    level1,
                    T.plusSeconds(60L * i),
                    new BigDecimal("101").add(tiny)));
        }
        assertThat(codes(QcEvaluator.evaluateStream(fourOne).readings().get(3).violations()))
                .containsExactly("4-1s");

        // 10x: ten readings 10^-35 above the mean.
        List<QcReading> tenX = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            tenX.add(QcReading.numeric(
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    level1,
                    T.plusSeconds(60L * i),
                    new BigDecimal("100").add(tiny)));
        }
        assertThat(codes(QcEvaluator.evaluateStream(tenX).readings().get(9).violations()))
                .containsExactly("10x");

        // R-4s within one run: one level 10^-35 above +2 SD, the other 10^-35 below -2 SD.
        UUID run = UUID.randomUUID();
        List<QcReading> range = List.of(
                QcReading.numeric(UUID.randomUUID(), run, level1, T, new BigDecimal("102").add(tiny)),
                QcReading.numeric(
                        UUID.randomUUID(), run, level2, T.plusSeconds(60), new BigDecimal("198").subtract(tiny)));
        assertThat(codes(QcEvaluator.evaluateStream(range).readings().get(1).violations()))
                .contains("R-4s");
    }

    private static List<String> codes(Set<QcViolation> violations) {
        return violations.stream().map(QcViolation::code).toList();
    }
}
