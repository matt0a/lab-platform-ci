package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison;
import gy.gov.moh.nphrl.labplatform.analytics.WilsonInterval;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * One metric over one period, as {@code GET /api/v1/metrics/{metric}} and the dashboard return it (plan S2.5): the
 * value over the whole period, optionally the previous period and the change, and optionally a series. Aggregates only:
 * no patient code, accession number, result id or sample id ever appears here. Full precision; the frontend rounds.
 *
 * @param metric the metric name, e.g. {@code results.volume}
 * @param department department code
 * @param test test code, or null for every test of the department
 * @param range the period
 * @param previousRange the previous period of the same length, when compared
 * @param dataFrom {@code results.*} only (plan S2.16): the first Guyana day of receipt with a stored result of the
 *     selected tests (every test, retired included, when none is selected), from the rollups; null when there is none,
 *     and always null for {@code qc.*}
 * @param groupBy the grouping of {@code series}, or null
 * @param value the value over the whole period
 * @param previous the value over the previous period, when compared
 * @param change the change from the previous period, when compared
 * @param series one point per day, week, region or test, in order, every one present (zero or suppressed when there is
 *     no data); empty without {@code groupBy}
 */
@Schema(
        name = "MetricResult",
        description = "One named metric over one period: the value, optionally the previous period and the change, and"
                + " optionally a series. Aggregates only, never patient identifiers.",
        requiredProperties = {
            "metric",
            "department",
            "test",
            "range",
            "previousRange",
            "dataFrom",
            "groupBy",
            "value",
            "previous",
            "change",
            "series"
        })
record MetricResponse(
        @Schema(
                allowableValues = {
                    "results.volume",
                    "results.positivity_rate",
                    "results.abnormal_rate",
                    "results.tat_median",
                    "results.tat_p90",
                    "qc.status",
                    "qc.violations",
                    "qc.precision"
                })
        String metric,

        @Schema(description = "Department code") String department,

        @Schema(
                types = {"string", "null"},
                description = "Test code, or null for every test of the department")
        String test,

        Range range,

        @Schema(
                types = {"object", "null"},
                description = "The previous period of the same length, when compare=previous")
        Range previousRange,

        @Schema(
                types = {"string", "null"},
                format = "date",
                description = "results.* metrics: the first day (Guyana calendar day the sample was received, the"
                        + " bucket of the volume series) with a stored result of the selected test, or of any test of"
                        + " the department, retired ones included, when no test is selected; null when there is no"
                        + " stored result. Always null for qc.* metrics")
        LocalDate dataFrom,

        @Schema(
                types = {"string", "null"},
                description = "Grouping of series: day, week, region or test; null for a single value")
        String groupBy,

        @Schema(description = "The value over the whole period")
        Value value,

        @Schema(
                types = {"object", "null"},
                description = "The value over the previous period, when compare=previous")
        Value previous,

        @Schema(
                types = {"object", "null"},
                description = "Change from the previous period, when compare=previous: counts and minutes as absolute"
                        + " and percent change (null when the previous value is 0 or missing), rates in percentage"
                        + " points")
        Change change,

        @Schema(description = "One point per day, week, region or test; empty without groupBy")
        List<Point> series) {

    MetricResponse {
        series = List.copyOf(series);
    }

    /**
     * The change from the previous period ({@code lab-qc-statistics}: "Period comparison"): for counts and minutes the
     * absolute and the percent change (null when the previous value is 0, shown as "n/a, no data in previous period");
     * for rates the change in percentage points (never a percent of a percent). Every change is null when either side
     * is missing (for example a suppressed rate).
     *
     * @param kind {@code VALUE} (counts, minutes) or {@code RATE} (fractions)
     */
    @Schema(
            name = "MetricChange",
            description = "The change from the previous period: absolute and percent change for counts and minutes,"
                    + " percentage points for rates. Null members are undefined (a missing side, or a previous value"
                    + " of 0 for the percent change).",
            requiredProperties = {
                "kind",
                "current",
                "previous",
                "absoluteChange",
                "percentChange",
                "percentagePointChange"
            })
    record Change(
            @Schema(allowableValues = {"VALUE", "RATE"}) String kind,
            @Schema(types = {"number", "null"}) Double current,
            @Schema(types = {"number", "null"}) Double previous,

            @Schema(
                    types = {"number", "null"},
                    description = "current - previous (a fraction for rates)")
            Double absoluteChange,

            @Schema(
                    types = {"number", "null"},
                    description = "Percent change; values only")
            Double percentChange,

            @Schema(
                    types = {"number", "null"},
                    description = "Change in percentage points; rates only")
            Double percentagePointChange) {

        static Change of(PeriodComparison comparison) {
            return new Change(
                    comparison.kind().name(),
                    comparison.current(),
                    comparison.previous(),
                    comparison.absoluteChange(),
                    comparison.percentChange(),
                    comparison.percentagePointChange());
        }
    }

    /**
     * A period of whole America/Guyana calendar days.
     *
     * @param firstDay first day, inclusive
     * @param lastDay last day, inclusive
     * @param days number of days
     * @param from start of the first day, as an instant
     * @param to start of the day after the last day, as an instant (exclusive)
     * @param preset {@code 7d}, {@code 30d}, {@code 60d}, {@code 90d}, {@code quarter} or {@code year}, or null for a
     *     custom range
     */
    @Schema(
            name = "MetricRange",
            description = "A period of whole Guyana calendar days",
            requiredProperties = {"firstDay", "lastDay", "days", "from", "to", "preset"})
    record Range(
            @Schema(description = "First Guyana calendar day, inclusive")
            LocalDate firstDay,

            @Schema(description = "Last Guyana calendar day, inclusive")
            LocalDate lastDay,

            @Schema(minimum = "1") long days,

            @Schema(description = "Start of the first day (UTC instant)")
            Instant from,

            @Schema(description = "Start of the day after the last day (UTC instant, exclusive)")
            Instant to,

            @Schema(
                    types = {"string", "null"},
                    description = "The preset (7d, 30d, 60d, 90d, quarter or year), or null for a custom range")
            String preset) {}

    /**
     * The value of a metric; exactly one member is set, the one of the metric's kind.
     *
     * @param count {@code results.volume}
     * @param rate {@code results.positivity_rate}, {@code results.abnormal_rate}
     * @param duration {@code results.tat_median}, {@code results.tat_p90}
     * @param qcStatus {@code qc.status}
     * @param qcViolations {@code qc.violations}
     * @param qcPrecision {@code qc.precision}: one series per QC lot (one level), never pooled
     */
    @Schema(
            name = "MetricValue",
            description = "The value of a metric. Exactly one member is not null: the one of the metric's kind.",
            requiredProperties = {"count", "rate", "duration", "qcStatus", "qcViolations", "qcPrecision"})
    record Value(
            @Schema(
                    types = {"integer", "null"},
                    format = "int64",
                    description = "results.volume: number of results received")
            Long count,

            @Schema(
                    types = {"object", "null"},
                    description = "results.positivity_rate and results.abnormal_rate")
            Rate rate,

            @Schema(
                    types = {"object", "null"},
                    description = "results.tat_median and results.tat_p90")
            Duration duration,

            @Schema(
                    types = {"object", "null"},
                    description = "qc.status")
            QcStatus qcStatus,

            @Schema(
                    types = {"object", "null"},
                    description = "qc.violations")
            QcViolations qcViolations,

            @Schema(
                    types = {"array", "null"},
                    description = "qc.precision: one series per QC lot (one level), never pooled")
            List<QcPrecision> qcPrecision) {

        static Value ofCount(long count) {
            return new Value(count, null, null, null, null, null);
        }

        static Value ofRate(Rate rate) {
            return new Value(null, rate, null, null, null, null);
        }

        static Value ofDuration(Duration duration) {
            return new Value(null, null, duration, null, null, null);
        }

        static Value ofQcStatus(QcStatus status) {
            return new Value(null, null, null, status, null, null);
        }

        static Value ofQcViolations(QcViolations violations) {
            return new Value(null, null, null, null, violations, null);
        }

        static Value ofQcPrecision(List<QcPrecision> precision) {
            return new Value(null, null, null, null, null, List.copyOf(precision));
        }
    }

    /**
     * A rate with its Wilson score 95% interval ({@code lab-qc-statistics}); suppressed (rate and bounds null, shown
     * as "No tests") when the denominator is 0, marked low confidence below 30.
     *
     * @param numerator positives (positivity) or flagged results (abnormal)
     * @param denominator results whose interpretation counts (positivity) or all results (abnormal)
     */
    @Schema(
            name = "MetricRate",
            description = "A rate (fraction in [0, 1]) with its Wilson score 95% interval. Null rate and bounds mean"
                    + " no tests (suppressed); lowConfidence is true below 30 tests.",
            requiredProperties = {"numerator", "denominator", "rate", "lower", "upper", "lowConfidence"})
    record Rate(
            @Schema(minimum = "0") long numerator,
            @Schema(minimum = "0") long denominator,
            @Schema(types = {"number", "null"}) Double rate,
            @Schema(types = {"number", "null"}) Double lower,
            @Schema(types = {"number", "null"}) Double upper,
            boolean lowConfidence) {

        static Rate of(long numerator, long denominator) {
            WilsonInterval interval = WilsonInterval.of(numerator, denominator);
            return new Rate(
                    numerator,
                    denominator,
                    interval.rate(),
                    interval.lower(),
                    interval.upper(),
                    interval.lowConfidence());
        }
    }

    /**
     * A turnaround time percentile in minutes ({@code lab-qc-statistics}: PostgreSQL {@code percentile_cont}).
     *
     * @param n released results with a non-negative duration
     * @param minutes the percentile, or null when n = 0
     * @param unreleased results left out because they have no release time
     * @param negative results left out because they were released before they were received (data errors)
     */
    @Schema(
            name = "MetricDuration",
            description = "A turnaround time percentile (released minus received) in minutes. Unreleased results and"
                    + " negative durations are left out and counted.",
            requiredProperties = {"n", "minutes", "unreleased", "negative"})
    record Duration(
            @Schema(minimum = "0") long n,
            @Schema(types = {"number", "null"}) Double minutes,
            @Schema(minimum = "0") long unreleased,
            @Schema(minimum = "0") long negative) {}

    /**
     * QC runs with at least one evaluated reading, by derived status and by review state.
     *
     * @param runs every run
     * @param accepted runs with status ACCEPTED
     * @param warning runs with status WARNING (1-2s only)
     * @param rejected runs with status REJECTED
     * @param reviewOpen runs waiting for a corrective action
     * @param reviewClosed runs closed by a corrective action
     */
    @Schema(
            name = "MetricQcStatus",
            description = "QC runs by derived status and by review state",
            requiredProperties = {"runs", "accepted", "warning", "rejected", "reviewOpen", "reviewClosed"})
    record QcStatus(
            @Schema(minimum = "0") long runs,
            @Schema(minimum = "0") long accepted,
            @Schema(minimum = "0") long warning,
            @Schema(minimum = "0") long rejected,
            @Schema(minimum = "0") long reviewOpen,
            @Schema(minimum = "0") long reviewClosed) {

        static final QcStatus NONE = new QcStatus(0, 0, 0, 0, 0, 0);

        QcStatus plus(QcStatus other) {
            return new QcStatus(
                    runs + other.runs,
                    accepted + other.accepted,
                    warning + other.warning,
                    rejected + other.rejected,
                    reviewOpen + other.reviewOpen,
                    reviewClosed + other.reviewClosed);
        }
    }

    /**
     * QC readings and the rule violations found on them.
     *
     * @param readings every reading
     * @param flagged readings with at least one violation
     * @param warnings 1-2s violations
     * @param rejections reject-rule violations (1-3s, 2-2s, R-4s, 4-1s, 10x, KIT_CONTROL_MISMATCH, KIT_LIMIT)
     * @param byRule one count per rule code, in a fixed order, zeros included
     */
    @Schema(
            name = "MetricQcViolations",
            description = "QC readings and the rule violations found on them, per rule",
            requiredProperties = {"readings", "flagged", "warnings", "rejections", "byRule"})
    record QcViolations(
            @Schema(minimum = "0") long readings,
            @Schema(minimum = "0") long flagged,
            @Schema(minimum = "0") long warnings,
            @Schema(minimum = "0") long rejections,
            List<RuleCount> byRule) {

        QcViolations {
            byRule = List.copyOf(byRule);
        }
    }

    /** How often one rule was violated. */
    @Schema(
            name = "MetricRuleCount",
            description = "How often one QC rule was violated",
            requiredProperties = {"rule", "count"})
    record RuleCount(
            @Schema(
                    allowableValues = {
                        "1-2s",
                        "1-3s",
                        "2-2s",
                        "R-4s",
                        "4-1s",
                        "10x",
                        "KIT_CONTROL_MISMATCH",
                        "KIT_LIMIT"
                    })
            String rule,

            @Schema(minimum = "0") long count) {}

    /**
     * The precision of one QC lot (one control level) over the period: never pooled across lots or levels. Readings of
     * rejected runs are left out, the whole run (D47, plan S2.5b), and counted in {@code excludedRejected}, so
     * {@code n + excludedRejected} is every reading of the lot in the period (all of which the Levey-Jennings chart
     * shows). n = 0 gives nulls; n = 1 gives the mean only; identical values give SD 0 and CV 0; a mean of 0 gives a
     * null CV.
     *
     * @param lotId the lot
     * @param lotNo the manufacturer's lot number
     * @param test test code
     * @param level control level
     * @param targetMean the lot's target mean
     * @param targetSd the lot's target SD
     * @param validFrom when the lot came into use
     * @param validTo when it went out of use, or null
     * @param n readings of the lot in the period whose run is not rejected
     * @param excludedRejected readings of the lot in the period left out because their run is rejected
     * @param mean observed mean, or null
     * @param sd observed sample SD, or null below 2 readings
     * @param cvPercent observed CV%, or null
     */
    @Schema(
            name = "MetricQcPrecision",
            description = "n, observed mean, sample SD and CV% of one QC lot (one level) over the period, with the"
                    + " lot's targets. Never pooled across lots or levels. Readings of rejected runs are left out"
                    + " (every reading of a run whose status is REJECTED, whatever its review state, including"
                    + " readings that broke no rule themselves) and counted in excludedRejected, so n +"
                    + " excludedRejected is every reading of the lot in the period. The run status is read with the"
                    + " statistics; while any reading of the test is still being evaluated the metric answers 503.",
            requiredProperties = {
                "lotId",
                "lotNo",
                "test",
                "level",
                "targetMean",
                "targetSd",
                "validFrom",
                "validTo",
                "n",
                "excludedRejected",
                "mean",
                "sd",
                "cvPercent"
            })
    record QcPrecision(
            @Schema(format = "uuid") UUID lotId,
            String lotNo,
            @Schema(description = "Test code") String test,
            @Schema(minimum = "1") int level,
            double targetMean,
            double targetSd,
            Instant validFrom,

            @Schema(
                    types = {"string", "null"},
                    format = "date-time")
            Instant validTo,

            @Schema(
                    minimum = "0",
                    description = "Readings of the lot in the period whose run is not rejected: the statistics' n")
            long n,

            @Schema(
                    minimum = "0",
                    description = "Readings of the lot in the period left out because their run is rejected (D47)")
            long excludedRejected,

            @Schema(types = {"number", "null"}) Double mean,
            @Schema(types = {"number", "null"}) Double sd,
            @Schema(types = {"number", "null"}) Double cvPercent) {}

    /**
     * One point of a series.
     *
     * @param key ISO date of the day, ISO date of the week's Monday, region number or test code
     * @param label test name, or {@code Region N}; null for days and weeks
     * @param firstDay first day the point covers (days and weeks, clipped to the period), or null
     * @param lastDay last day the point covers (days and weeks, clipped to the period), or null
     * @param value the value of the point
     */
    @Schema(
            name = "MetricPoint",
            description = "One point of a series: a day, a week (from its Monday, clipped to the period), a region or"
                    + " a test",
            requiredProperties = {"key", "label", "firstDay", "lastDay", "value"})
    record Point(
            String key,
            @Schema(types = {"string", "null"}) String label,

            @Schema(
                    types = {"string", "null"},
                    format = "date")
            LocalDate firstDay,

            @Schema(
                    types = {"string", "null"},
                    format = "date")
            LocalDate lastDay,

            Value value) {}
}
