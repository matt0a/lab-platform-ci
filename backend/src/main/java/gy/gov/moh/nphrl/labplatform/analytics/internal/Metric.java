package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards;
import java.util.Arrays;
import java.util.Optional;

/**
 * The metric catalogue: every named results and QC metric of the analytics semantic layer (plan §2.8, step S2.5).
 * Department files may name exactly these and the AMR metrics of {@link AmrMetric} (S3b.9a); together they are
 * {@code DepartmentDashboards.METRICS} (tested to be equal).
 *
 * <ul>
 *   <li>{@code results.*} come from the daily rollups ({@code daily_result_stats}), except the turnaround times, which
 *       are {@code percentile_cont} over the raw results. They need the rollups to be complete
 *       ({@code RollupReadiness}), are cached ({@code MetricCache}, D29) and can be compared with the previous period.
 *   <li>{@code qc.*} read the stored QC evaluations. They need every stored reading to be evaluated
 *       ({@code QcReadiness}), are never cached (D29) and have no comparison.
 * </ul>
 */
enum Metric {

    /** Number of results (tests) received in the period, released or not. */
    VOLUME("results.volume", Kind.COUNT),

    /**
     * Positive results out of the results with an interpretation that counts (EQV and the like are left out), with the
     * Wilson 95% interval; suppressed when there are none.
     */
    POSITIVITY_RATE("results.positivity_rate", Kind.RATE),

    /** Results with at least one flag (LOW, HIGH, CRITICAL_LOW, CRITICAL_HIGH) out of all results, Wilson interval. */
    ABNORMAL_RATE("results.abnormal_rate", Kind.RATE),

    /** Median of released minus received, in minutes; unreleased results and negative durations are excluded. */
    TAT_MEDIAN("results.tat_median", Kind.DURATION),

    /** 90th percentile of released minus received, in minutes, as {@link #TAT_MEDIAN}. */
    TAT_P90("results.tat_p90", Kind.DURATION),

    /** QC runs with at least one reading, by derived status and by review state. */
    QC_STATUS("qc.status", Kind.QC_STATUS),

    /** QC readings and the rule violations found on them, per rule. */
    QC_VIOLATIONS("qc.violations", Kind.QC_VIOLATIONS),

    /**
     * n, observed mean, sample SD and CV% of one homogeneous series, one QC lot (one level) at a time, with the lot's
     * target mean and SD. Never pooled across lots or levels.
     */
    QC_PRECISION("qc.precision", Kind.QC_PRECISION);

    /** What a metric's value is. */
    enum Kind {
        COUNT,
        RATE,
        DURATION,
        QC_STATUS,
        QC_VIOLATIONS,
        QC_PRECISION
    }

    private final String metricName;
    private final Kind kind;

    Metric(String metricName, Kind kind) {
        this.metricName = metricName;
        this.kind = kind;
    }

    /** The public name, e.g. {@code results.volume}. */
    String metricName() {
        return metricName;
    }

    Kind kind() {
        return kind;
    }

    /** True for a {@code results.*} metric: rollup readiness, cached, comparable with the previous period. */
    boolean isResults() {
        return metricName.startsWith(MetricCache.CACHED_PREFIX);
    }

    /** True for a {@code qc.*} metric: QC readiness, never cached. */
    boolean isQc() {
        return metricName.startsWith("qc.");
    }

    /**
     * Whether the metric can be grouped this way: the config module's single definition
     * ({@link DepartmentDashboards#GROUPINGS}), which the startup reader checks dashboard files against too.
     */
    boolean supports(Grouping grouping) {
        return DepartmentDashboards.supportsGrouping(metricName, grouping.code());
    }

    /**
     * Whether {@code compare=previous} is available ({@code results.*} only): the config module's single definition
     * ({@link DepartmentDashboards#COMPARABLE}).
     */
    boolean comparable() {
        return DepartmentDashboards.supportsComparison(metricName);
    }

    /** The percentile of a turnaround time metric (0.5 or 0.9). */
    double fraction() {
        return switch (this) {
            case TAT_MEDIAN -> 0.5;
            case TAT_P90 -> 0.9;
            default -> throw new IllegalStateException("not a turnaround time metric");
        };
    }

    static Optional<Metric> fromName(String name) {
        return Arrays.stream(values())
                .filter(metric -> metric.metricName.equals(name))
                .findFirst();
    }
}
