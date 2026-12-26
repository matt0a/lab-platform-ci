package gy.gov.moh.nphrl.labplatform.analytics;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * A results department's dashboard figures as plain records (plan S3.10), for other modules that must state exactly the
 * dashboard's numbers: the PDF summary. Computed by the dashboard's own code ({@code internal}: the dashboard's KPI loop
 * and the metric layer), so no results formula exists outside the analytics module; the records below are copies of the
 * internal answers, field by field, and no internal type crosses the module boundary.
 *
 * <p>The caller chooses no metric, test or grouping: everything comes from the department's dashboard file. Aggregates
 * only: no patient code, accession number, patient key, result id or sample id.
 */
public interface DashboardSummaries {

    /**
     * The department's figures for its PDF summary: the dashboard's KPI row, the daily {@code results.volume} over every
     * test (with {@code dataFrom}) and the file's weekly trend chart (decision 3 of plan S3.10). Every figure is computed
     * uncached ({@code MetricsService.computeUncached}) in the caller's REPEATABLE READ transaction, so the figures and
     * anything else the caller reads come from one snapshot; opens no transaction of its own.
     *
     * @param departmentId a results department (its dashboard is not an AMR dashboard)
     * @param period the period (already parsed; never parsed again); the previous period is the same number of days just
     *     before it, as on the dashboard
     * @throws org.springframework.web.ErrorResponseException 404 for an unknown department or one the caller cannot see
     * @throws org.springframework.security.access.AccessDeniedException (403) without {@code DASHBOARD_READ} there (the
     *     dashboard's own check)
     * @throws StatisticsPreparingException (503) while the rollups are being built
     * @throws IllegalStateException outside a REPEATABLE READ transaction, when the department's dashboard is an AMR
     *     dashboard, or when a ready {@code qc.*} KPI of the file is not {@code qc.status}
     */
    Summary summarise(UUID departmentId, ReportingPeriods.Period period);

    /**
     * The summary.
     *
     * @param range the period
     * @param previousRange the previous period of the same length (the one the comparing KPIs compare with)
     * @param kpis the KPI row, in file order
     * @param volume the daily volume over every test
     * @param trend the file's weekly trend chart, or null when the file has none
     */
    record Summary(Range range, Range previousRange, List<Kpi> kpis, Volume volume, Trend trend) {

        public Summary {
            Objects.requireNonNull(range, "range");
            Objects.requireNonNull(previousRange, "previousRange");
            Objects.requireNonNull(volume, "volume");
            kpis = List.copyOf(kpis);
        }
    }

    /** A period of whole Guyana calendar days, inclusive. */
    record Range(LocalDate firstDay, LocalDate lastDay, long days) {}

    /**
     * One KPI of the file, in file order, as {@code GET /departments/{code}/dashboard} computes it.
     *
     * @param metric the metric name, e.g. {@code results.volume}
     * @param label the KPI's label in the dashboard file
     * @param test the KPI's test code, or null for every test
     * @param compare true when the KPI compares with the previous period
     * @param ci true when the KPI shows the 95% interval of a rate
     * @param dataFrom {@code results.*}: the first day with a stored result of the KPI's tests, or null when there is
     *     none; always null for {@code qc.*}
     * @param value the figure over the period; for {@code qc.*} set only when {@code qcState} is {@code READY}
     * @param previous the figure over the previous period when {@code compare}, otherwise null
     * @param qcState {@code qc.*} only: {@code READY}, {@code PREPARING}, {@code FAILED}, {@code DISABLED} or
     *     {@code NOT_PERMITTED}; null for {@code results.*}
     */
    record Kpi(
            String metric,
            String label,
            String test,
            boolean compare,
            boolean ci,
            LocalDate dataFrom,
            Value value,
            Value previous,
            String qcState) {

        public Kpi {
            Objects.requireNonNull(metric, "metric");
            Objects.requireNonNull(label, "label");
        }
    }

    /**
     * A figure; the member of the metric's kind is set, the others null. Of the {@code qc.*} metrics only
     * {@code qc.status} is summarised: a dashboard whose ready QC KPI names another is refused
     * ({@code IllegalStateException}).
     *
     * @param count {@code results.volume}
     * @param rate {@code results.positivity_rate} and {@code results.abnormal_rate}
     * @param duration {@code results.tat_median} and {@code results.tat_p90}
     * @param qcStatus {@code qc.status}
     */
    record Value(Long count, Rate rate, Duration duration, QcStatus qcStatus) {}

    /**
     * A rate with its Wilson score 95% interval; rate and bounds null when the denominator is 0.
     *
     * @param numerator positives (positivity) or flagged results (abnormal)
     * @param denominator eligible results (positivity) or all results (abnormal)
     */
    record Rate(long numerator, long denominator, Double rate, Double lower, Double upper) {}

    /**
     * A turnaround percentile.
     *
     * @param n released results with a non-negative duration
     * @param minutes the percentile in minutes, or null when n = 0
     */
    record Duration(long n, Double minutes) {}

    /** QC runs by derived status, and the runs waiting for a corrective action. */
    record QcStatus(long runs, long accepted, long warning, long rejected, long reviewOpen) {}

    /**
     * The daily {@code results.volume} over every test (the "Tests completed" KPI's population), as the API's day-grouped
     * series gives it: one day per day of the period, a count of 0 on a day without a stored result, including every day
     * before {@code dataFrom}. Carried as it is; the caller applies the dashboard's construction.
     *
     * @param chartTitle the title of the file's day-grouped {@code results.volume} chart without a test, or null
     * @param dataFrom the first day with a stored result of any test of the department, or null when there is none
     * @param days one per day of the period, in order
     */
    record Volume(String chartTitle, LocalDate dataFrom, List<Day> days) {

        public Volume {
            days = List.copyOf(days);
        }
    }

    /** One day of the volume series. */
    record Day(LocalDate day, long count) {}

    /** The kind of the trend chart. */
    enum TrendKind {
        /** The file's first {@code results.positivity_rate} chart grouped by week. */
        POSITIVITY,
        /** Otherwise the file's first {@code results.tat_median} chart grouped by week, with the P90 beside it. */
        TURNAROUND
    }

    /**
     * The file's weekly trend chart (plan S3.10, decision 3), with the figures the dashboard draws it from.
     *
     * @param kind positivity or turnaround
     * @param title the chart's own title in the file
     * @param seriesName the dashboard's name of the line: for positivity the label of the KPI with the same metric and
     *     test, else "&lt;test name&gt; positivity" ("Positivity" without a test); for turnaround the median's legend
     *     name, "Median" ({@code MEDIAN_NAME}, turnaroundChart.ts)
     * @param p90SeriesName {@code TURNAROUND} only: the dashboard's legend name of the 90th percentile line,
     *     "90th percentile (P90)" ({@code P90_NAME}, turnaroundChart.ts); null for positivity
     * @param ci the chart's own {@code ci}
     * @param total the period's own figure (the rate, or the median)
     * @param p90Total {@code TURNAROUND} only: the period's 90th percentile; null for positivity
     * @param weeks one per Monday week touching the period, in order
     */
    record Trend(
            TrendKind kind,
            String title,
            String seriesName,
            String p90SeriesName,
            boolean ci,
            Value total,
            Value p90Total,
            List<Week> weeks) {

        public Trend {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(title, "title");
            Objects.requireNonNull(total, "total");
            if ((kind == TrendKind.TURNAROUND) != (p90SeriesName != null)) {
                throw new IllegalArgumentException("a P90 series name exactly for a turnaround trend");
            }
            weeks = List.copyOf(weeks);
        }
    }

    /**
     * One Monday week of the trend.
     *
     * @param monday the week's Monday (may be before the period)
     * @param firstDay the first day of the week inside the period
     * @param lastDay the last day of the week inside the period
     * @param value the week's figure (the rate, or the median)
     * @param p90 {@code TURNAROUND} only: the week's 90th percentile; null for positivity
     * @throws NullPointerException when {@code monday}, {@code firstDay} or {@code lastDay} is null (a week always has
     *     its days, so a reader never has to guess them)
     */
    record Week(LocalDate monday, LocalDate firstDay, LocalDate lastDay, Value value, Value p90) {

        public Week {
            Objects.requireNonNull(monday, "monday");
            Objects.requireNonNull(firstDay, "firstDay");
            Objects.requireNonNull(lastDay, "lastDay");
        }
    }
}
