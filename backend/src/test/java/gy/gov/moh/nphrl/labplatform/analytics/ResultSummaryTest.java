package gy.gov.moh.nphrl.labplatform.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import gy.gov.moh.nphrl.labplatform.config.PositivityRules.PositivityRule;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The period figures of a set of raw results (plan S3.1: the export summary), with the definitions of the
 * {@code results.*} metrics and the vectors of {@code lab-qc-statistics/test-vectors.md}.
 */
class ResultSummaryTest {

    private static final UUID DENGUE = UUID.fromString("00000000-0000-7000-8000-000000000001");
    private static final UUID HIV = UUID.fromString("00000000-0000-7000-8000-000000000002");
    private static final UUID GLUCOSE = UUID.fromString("00000000-0000-7000-8000-000000000003");

    private static final PositivityRule DENGUE_RULE = new PositivityRule(List.of("POS"), List.of("EQV"));
    private static final PositivityRule HIV_RULE = new PositivityRule(List.of("REACTIVE"), List.of("INDETERMINATE"));

    private static Map<UUID, PositivityRule> rules() {
        Map<UUID, PositivityRule> rules = new LinkedHashMap<>();
        rules.put(DENGUE, DENGUE_RULE);
        rules.put(HIV, HIV_RULE);
        rules.put(GLUCOSE, PositivityRule.NONE);
        return rules;
    }

    @Test
    void noResultsGiveZeroVolumeAndUndefinedFigures() {
        ResultSummary summary = ResultSummary.accumulator(rules()).summary();

        assertThat(summary.volume()).isZero();
        assertThat(summary.abnormal().suppressed()).isTrue();
        assertThat(summary.abnormal().rate()).isNull();
        assertThat(summary.positivity()).containsOnlyKeys(DENGUE, HIV);
        assertThat(summary.positivity().values()).allSatisfy(rate -> {
            assertThat(rate.suppressed()).isTrue();
            assertThat(rate.rate()).isNull();
            assertThat(rate.lower()).isNull();
            assertThat(rate.upper()).isNull();
        });
        assertThat(summary.turnaround().n()).isZero();
        assertThat(summary.turnaround().medianMinutes()).isNull();
        assertThat(summary.turnaround().p90Minutes()).isNull();
    }

    @Test
    void positivityLeavesExcludedInterpretationsOutOfTheDenominator() {
        ResultSummary.Accumulator accumulator = ResultSummary.accumulator(rules());
        for (int i = 0; i < 3; i++) {
            accumulator.add(DENGUE, "POS", false, 60.0);
        }
        for (int i = 0; i < 6; i++) {
            accumulator.add(DENGUE, "NEG", false, 60.0);
        }
        accumulator.add(DENGUE, "EQV", false, 60.0);

        ResultSummary summary = accumulator.summary();

        // The S2.4a vector: 3 POS / 6 NEG / 1 EQV gives volume 10 and positivity 3/9.
        assertThat(summary.volume()).isEqualTo(10);
        assertThat(summary.positivity().get(DENGUE)).isEqualTo(WilsonInterval.of(3, 9));
        assertThat(summary.positivity().get(HIV).suppressed()).isTrue();
    }

    @Test
    void positivityMatchesWilsonVectorP7() {
        ResultSummary.Accumulator accumulator = ResultSummary.accumulator(rules());
        for (int i = 0; i < 263; i++) {
            accumulator.add(HIV, i < 81 ? "REACTIVE" : "NON_REACTIVE", false, 30.0);
        }

        WilsonInterval hiv = accumulator.summary().positivity().get(HIV);

        assertThat(hiv.positives()).isEqualTo(81);
        assertThat(hiv.n()).isEqualTo(263);
        assertThat(hiv.lower()).isCloseTo(0.255288, within(1e-6));
        assertThat(hiv.upper()).isCloseTo(0.366211, within(1e-6));
        assertThat(hiv.lowConfidence()).isFalse();
    }

    @Test
    void aResultWithoutInterpretationIsNotEligibleAndOtherTestsDoNotCount() {
        ResultSummary.Accumulator accumulator = ResultSummary.accumulator(rules());
        accumulator.add(DENGUE, null, false, 10.0);
        accumulator.add(DENGUE, "POS", false, 10.0);
        accumulator.add(GLUCOSE, null, true, 10.0);
        // A test the rules do not name counts for volume only.
        accumulator.add(UUID.randomUUID(), "POS", false, 10.0);

        ResultSummary summary = accumulator.summary();

        assertThat(summary.volume()).isEqualTo(4);
        assertThat(summary.positivity().get(DENGUE)).isEqualTo(WilsonInterval.of(1, 1));
        assertThat(summary.positivity()).doesNotContainKey(GLUCOSE);
    }

    @Test
    void abnormalRateIsFlaggedResultsOverEveryResult() {
        ResultSummary.Accumulator accumulator = ResultSummary.accumulator(rules());
        accumulator.add(GLUCOSE, null, true, 10.0);
        accumulator.add(GLUCOSE, null, false, 10.0);
        accumulator.add(GLUCOSE, null, false, 10.0);
        accumulator.add(DENGUE, "POS", false, 10.0);

        assertThat(accumulator.summary().abnormal()).isEqualTo(WilsonInterval.of(1, 4));
    }

    @Test
    void turnaroundMatchesVectorT1InAnyOrder() {
        ResultSummary.Accumulator accumulator = ResultSummary.accumulator(rules());
        for (double minutes : new double[] {600, 30, 240, 45, 180, 60, 150, 75, 120, 90}) {
            accumulator.add(GLUCOSE, null, false, minutes);
        }

        ResultSummary.Turnaround turnaround = accumulator.summary().turnaround();

        assertThat(turnaround.n()).isEqualTo(10);
        assertThat(turnaround.medianMinutes()).isCloseTo(105.0, within(1e-9));
        assertThat(turnaround.p90Minutes()).isCloseTo(276.0, within(1e-9));
        assertThat(turnaround.unreleased()).isZero();
        assertThat(turnaround.negative()).isZero();
    }

    @Test
    void turnaroundLeavesOutAndCountsUnreleasedResultsAndNegativeDurations() {
        ResultSummary.Accumulator accumulator = ResultSummary.accumulator(rules());
        accumulator.add(GLUCOSE, null, false, 42.0);
        accumulator.add(GLUCOSE, null, false, null);
        accumulator.add(GLUCOSE, null, false, -5.0);

        ResultSummary summary = accumulator.summary();

        // T2: n = 1 gives the single value for both percentiles; the others still count for volume.
        assertThat(summary.volume()).isEqualTo(3);
        assertThat(summary.turnaround().n()).isEqualTo(1);
        assertThat(summary.turnaround().medianMinutes()).isEqualTo(42.0);
        assertThat(summary.turnaround().p90Minutes()).isEqualTo(42.0);
        assertThat(summary.turnaround().unreleased()).isEqualTo(1);
        assertThat(summary.turnaround().negative()).isEqualTo(1);
    }

    @Test
    void refusesANonFiniteDurationAndAMissingTest() {
        ResultSummary.Accumulator accumulator = ResultSummary.accumulator(rules());

        assertThatThrownBy(() -> accumulator.add(GLUCOSE, null, false, Double.NaN))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> accumulator.add(null, null, false, 1.0)).isInstanceOf(NullPointerException.class);
        assertThat(accumulator.summary().volume()).isZero();
    }
}
