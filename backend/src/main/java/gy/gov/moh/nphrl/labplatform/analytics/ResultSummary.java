package gy.gov.moh.nphrl.labplatform.analytics;

import gy.gov.moh.nphrl.labplatform.config.PositivityRules.PositivityRule;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * The period figures of a set of raw results, computed in Java from the rows themselves (plan S3.1: the export
 * summary, which must agree with the exported rows even while a rollup update is pending). The definitions are those of
 * the {@code results.*} metrics, which compute the same figures from the daily rollups and the raw durations
 * ({@code internal.RollupJdbc}, {@code internal.ResultMetricsJdbc}); a test proves both give the same numbers once the
 * rollups have caught up.
 *
 * <ul>
 *   <li>{@code volume}: every result added ({@code results.volume}).
 *   <li>{@code abnormal}: results with at least one flag, out of every result, with its Wilson interval
 *       ({@code results.abnormal_rate}); suppressed ("No tests") with no results.
 *   <li>{@code positivity}: per test that has a positivity rule ({@link PositivityRule#hasPositivity()}), in the order
 *       of the rules given: positive interpretations out of the eligible ones (an interpretation that is present and
 *       not excluded from the denominator, e.g. not {@code EQV}), with its Wilson interval
 *       ({@code results.positivity_rate}); suppressed when no result was eligible.
 *   <li>{@code turnaround}: median and 90th percentile in minutes ({@code results.tat_median},
 *       {@code results.tat_p90}, {@link Percentiles#cont}); unreleased results (no duration) and negative durations
 *       are left out and counted; null when none is left.
 * </ul>
 *
 * <p>Full precision, never NaN or Infinity (the statistics records enforce it). Numbers only: no identifier is ever
 * passed in or kept.
 *
 * @param volume number of results
 * @param abnormal flagged results out of every result
 * @param positivity per test with a positivity rule, in the order of the rules given
 * @param turnaround turnaround time percentiles
 */
public record ResultSummary(
        long volume, WilsonInterval abnormal, Map<UUID, WilsonInterval> positivity, Turnaround turnaround) {

    public ResultSummary {
        Objects.requireNonNull(abnormal, "abnormal");
        Objects.requireNonNull(turnaround, "turnaround");
        positivity = Collections.unmodifiableMap(new LinkedHashMap<>(positivity));
    }

    /**
     * Collects results one by one (for a streamed export) for the given positivity rules.
     *
     * @param rules positivity rule per test id; tests without a rule, or with {@link PositivityRule#NONE}, have no
     *     positivity
     */
    public static Accumulator accumulator(Map<UUID, PositivityRule> rules) {
        return new Accumulator(rules);
    }

    /**
     * Turnaround time percentiles in minutes (PostgreSQL {@code percentile_cont}).
     *
     * @param n results with a non-negative duration
     * @param medianMinutes the median, or null when n = 0
     * @param p90Minutes the 90th percentile, or null when n = 0
     * @param unreleased results left out because they have no release time
     * @param negative results left out because they were released before they were received (data errors)
     */
    public record Turnaround(long n, Double medianMinutes, Double p90Minutes, long unreleased, long negative) {

        public Turnaround {
            Finite.requireFiniteOrNull(medianMinutes, "medianMinutes");
            Finite.requireFiniteOrNull(p90Minutes, "p90Minutes");
            if ((n == 0) != (medianMinutes == null) || (n == 0) != (p90Minutes == null)) {
                throw new IllegalArgumentException("percentiles are null exactly when n = 0");
            }
        }
    }

    /** Collects results; not thread-safe (one per export). */
    public static final class Accumulator {

        private final Map<UUID, PositivityRule> rules = new LinkedHashMap<>();
        private final Map<UUID, long[]> positivity = new LinkedHashMap<>();
        private long volume;
        private long abnormal;
        private long unreleased;
        private long negative;
        private double[] minutes = new double[1024];
        private int durations;

        private Accumulator(Map<UUID, PositivityRule> rules) {
            Objects.requireNonNull(rules, "rules");
            rules.forEach((test, rule) -> {
                if (rule != null && rule.hasPositivity()) {
                    this.rules.put(test, rule);
                    positivity.put(test, new long[2]);
                }
            });
        }

        /**
         * Adds one result.
         *
         * @param testDefinitionId the result's test
         * @param interpretation its coded interpretation, or null
         * @param flagged true when it has at least one abnormal flag
         * @param turnaroundMinutes {@code released_at − received_at} in minutes, or null when unreleased
         * @throws IllegalArgumentException if the duration is not a finite number
         */
        public void add(UUID testDefinitionId, String interpretation, boolean flagged, Double turnaroundMinutes) {
            Objects.requireNonNull(testDefinitionId, "testDefinitionId");
            if (turnaroundMinutes != null) {
                Finite.require(turnaroundMinutes, "turnaroundMinutes");
            }
            volume++;
            if (flagged) {
                abnormal++;
            }
            PositivityRule rule = rules.get(testDefinitionId);
            if (rule != null
                    && interpretation != null
                    && !rule.excludedFromDenominator().contains(interpretation)) {
                long[] counts = positivity.get(testDefinitionId);
                counts[1]++;
                if (rule.positiveValues().contains(interpretation)) {
                    counts[0]++;
                }
            }
            if (turnaroundMinutes == null) {
                unreleased++;
            } else if (turnaroundMinutes < 0) {
                negative++;
            } else {
                if (durations == minutes.length) {
                    minutes = Arrays.copyOf(minutes, durations * 2);
                }
                minutes[durations++] = turnaroundMinutes;
            }
        }

        /** The figures of every result added so far. */
        public ResultSummary summary() {
            Map<UUID, WilsonInterval> rates = new LinkedHashMap<>();
            positivity.forEach((test, counts) -> rates.put(test, WilsonInterval.of(counts[0], counts[1])));
            double[] values = Arrays.copyOf(minutes, durations);
            Turnaround turnaround = new Turnaround(
                    durations, Percentiles.cont(values, 0.5), Percentiles.cont(values, 0.9), unreleased, negative);
            return new ResultSummary(volume, WilsonInterval.of(abnormal, volume), rates, turnaround);
        }
    }
}
