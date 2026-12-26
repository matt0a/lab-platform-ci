package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries;
import gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison;
import gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison.Window;
import gy.gov.moh.nphrl.labplatform.analytics.ReportingPeriods;
import gy.gov.moh.nphrl.labplatform.analytics.RollupReadiness;
import gy.gov.moh.nphrl.labplatform.analytics.internal.DashboardResponse.QcSection;
import gy.gov.moh.nphrl.labplatform.analytics.internal.MetricResponse.Point;
import gy.gov.moh.nphrl.labplatform.analytics.internal.MetricsService.Target;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards.Chart;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards.Dashboard;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.TestLabel;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory.Department;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * {@link DashboardSummaries} through the dashboard's own code (plan S3.10): the KPI row from
 * {@link DashboardService#kpiRow}, the single KPI loop behind {@code GET /api/v1/departments/{code}/dashboard}, and the
 * series from {@link MetricsService} with {@link MetricQuery#forDashboard}, so the figures are equal by construction.
 * Authorisation is the dashboard's ({@link MetricsService#resolve}: 404 for a department the caller cannot see, 403
 * without {@code DASHBOARD_READ}), then the AMR check, then the rollups (503 while they are built).
 *
 * <p>Not {@code @Transactional}: it runs in the caller's REPEATABLE READ transaction and refuses anything weaker, like
 * {@code AmrMetricsJdbc}. Every figure is read through {@link MetricsService#computeUncached}, so the metric cache is
 * neither read nor written and every figure comes from the caller's snapshot. The internal answers are copied field by
 * field into the public records; no internal type leaves the module.
 *
 * <p>Every test queried is a KPI's or a chart's test from the department's own file (or every test), resolved with
 * {@link Target#withTest}, as the dashboard resolves it.
 */
@Component
class DashboardSummariesAdapter implements DashboardSummaries {

    /** The dashboard's legend name of the turnaround median ({@code MEDIAN_NAME}, turnaroundChart.ts). */
    static final String MEDIAN_NAME = "Median";

    /** The dashboard's legend name of the turnaround 90th percentile ({@code P90_NAME}, turnaroundChart.ts). */
    static final String P90_NAME = "90th percentile (P90)";

    static final String QC_KPI_NOT_SUMMARISED = "A dashboard QC KPI other than qc.status cannot be summarised.";

    static final String NO_TRANSACTION = "Dashboard summaries run only inside the caller's transaction.";

    static final String NOT_REPEATABLE_READ = "Dashboard summaries are read in one REPEATABLE READ snapshot.";

    private final DashboardService dashboard;
    private final MetricsService metrics;
    private final DepartmentDirectory directory;
    private final DepartmentDashboards dashboards;
    private final RollupReadiness rollupReadiness;

    DashboardSummariesAdapter(
            DashboardService dashboard,
            MetricsService metrics,
            DepartmentDirectory directory,
            DepartmentDashboards dashboards,
            RollupReadiness rollupReadiness) {
        this.dashboard = dashboard;
        this.metrics = metrics;
        this.directory = directory;
        this.dashboards = dashboards;
        this.rollupReadiness = rollupReadiness;
    }

    @Override
    public Summary summarise(UUID departmentId, ReportingPeriods.Period period) {
        Objects.requireNonNull(departmentId, "departmentId");
        Objects.requireNonNull(period, "period");
        requireRepeatableRead();
        String code = directory.findAll().stream()
                .filter(candidate -> candidate.id().equals(departmentId))
                .map(Department::code)
                .findFirst()
                .orElseThrow(() -> Problems.notFound(MetricsService.DEPARTMENT_NOT_FOUND));
        Target department = metrics.resolve(code);
        Dashboard file = dashboards.forDepartment(departmentId).orElse(Dashboard.EMPTY);
        if (file.amr()) {
            throw new IllegalStateException("An AMR dashboard is summarised by AmrSummaries.");
        }
        // The volume is always read (results.*), so the rollups must be complete, as on the dashboard.
        rollupReadiness.requireReady();

        Window window = period.window();
        ReportingPeriod reporting =
                new ReportingPeriod(period.preset(), PeriodComparison.between(window.firstDay(), window.lastDay()));
        List<Kpi> kpis = dashboard.kpiRow(department, file, reporting, false).stream()
                .map(DashboardSummariesAdapter::kpi)
                .toList();
        Volume volume = volume(department, file, reporting);
        Trend trend = trend(department, file, reporting);
        PeriodComparison.Windows windows = reporting.windows();
        return new Summary(range(windows.current()), range(windows.previous()), kpis, volume, trend);
    }

    /**
     * The trend chart of decision 3 (plan S3.10): the file's first {@code results.positivity_rate} chart grouped by
     * week, else its first {@code results.tat_median} chart grouped by week, else none (null).
     */
    static Chart trendChart(Dashboard file) {
        Objects.requireNonNull(file, "file");
        return firstWeekly(file, Metric.POSITIVITY_RATE)
                .orElseGet(() -> firstWeekly(file, Metric.TAT_MEDIAN).orElse(null));
    }

    private static java.util.Optional<Chart> firstWeekly(Dashboard file, Metric metric) {
        return file.charts().stream()
                .filter(chart -> chart.metric().equals(metric.metricName()))
                .filter(chart -> Grouping.WEEK.code().equals(chart.groupBy()))
                .findFirst();
    }

    private Volume volume(Target department, Dashboard file, ReportingPeriod period) {
        MetricResponse answer = metrics.computeUncached(
                department.withTest(null),
                MetricQuery.forDashboard(
                        Metric.VOLUME, department.department().code(), null, period, Grouping.DAY, false));
        String title = file.charts().stream()
                .filter(chart -> chart.metric().equals(Metric.VOLUME.metricName()))
                .filter(chart -> Grouping.DAY.code().equals(chart.groupBy()))
                .filter(chart -> chart.test() == null)
                .map(Chart::title)
                .findFirst()
                .orElse(null);
        List<Day> days = answer.series().stream()
                .map(point -> {
                    Long count = point.value().count();
                    if (count == null || point.firstDay() == null) {
                        throw new IllegalStateException("A volume day without a count.");
                    }
                    return new Day(point.firstDay(), count);
                })
                .toList();
        return new Volume(title, answer.dataFrom(), days);
    }

    private Trend trend(Target department, Dashboard file, ReportingPeriod period) {
        Chart chart = trendChart(file);
        if (chart == null) {
            return null;
        }
        Metric metric = Metric.fromName(chart.metric()).orElseThrow();
        String code = department.department().code();
        Target target = department.withTest(chart.test());
        MetricResponse answer = metrics.computeUncached(
                target, MetricQuery.forDashboard(metric, code, chart.test(), period, Grouping.WEEK, false));
        if (metric == Metric.POSITIVITY_RATE) {
            List<Week> weeks =
                    answer.series().stream().map(point -> week(point, null)).toList();
            return new Trend(
                    TrendKind.POSITIVITY,
                    chart.title(),
                    positivitySeriesName(file, chart, department),
                    null,
                    chart.ci(),
                    value(answer.value()),
                    null,
                    weeks);
        }
        // Turnaround: the P90 by week for the same test, as the dashboard's separate request reads it.
        MetricResponse p90 = metrics.computeUncached(
                target, MetricQuery.forDashboard(Metric.TAT_P90, code, chart.test(), period, Grouping.WEEK, false));
        return new Trend(
                TrendKind.TURNAROUND,
                chart.title(),
                MEDIAN_NAME,
                P90_NAME,
                chart.ci(),
                value(answer.value()),
                value(p90.value()),
                turnaroundWeeks(answer.series(), p90.series()));
    }

    /**
     * The median weeks with the P90 week of the same Monday beside each. Fails closed in both directions: the two series
     * must have the same weeks (same size, every P90 key among the median's, every median key among the P90's).
     */
    static List<Week> turnaroundWeeks(List<Point> median, List<Point> p90) {
        Map<String, Point> p90ByWeek = new HashMap<>();
        p90.forEach(point -> p90ByWeek.put(point.key(), point));
        Set<String> medianKeys = new HashSet<>();
        median.forEach(point -> medianKeys.add(point.key()));
        if (median.size() != p90.size()
                || p90ByWeek.size() != p90.size()
                || medianKeys.size() != median.size()
                || !medianKeys.containsAll(p90ByWeek.keySet())) {
            throw new IllegalStateException("The 90th percentile weeks do not match the median weeks.");
        }
        return median.stream()
                .map(point -> {
                    Point other = p90ByWeek.get(point.key());
                    if (other == null) {
                        throw new IllegalStateException("A turnaround week without its 90th percentile.");
                    }
                    return week(point, other);
                })
                .toList();
    }

    /**
     * The dashboard's name of a positivity line ({@code positivitySeriesName}, dashboardView.ts): the label of the KPI
     * with the same metric and test, else "&lt;test name&gt; positivity", or "Positivity" for every test.
     */
    private static String positivitySeriesName(Dashboard file, Chart chart, Target department) {
        return file.kpis().stream()
                .filter(kpi -> kpi.metric().equals(chart.metric()) && Objects.equals(kpi.test(), chart.test()))
                .map(DepartmentDashboards.Kpi::label)
                .findFirst()
                .orElseGet(() -> {
                    if (chart.test() == null) {
                        return "Positivity";
                    }
                    String name = department.tests().values().stream()
                            .filter(label -> label.code().equals(chart.test()))
                            .map(TestLabel::name)
                            .findFirst()
                            .orElse(chart.test());
                    return name + " positivity";
                });
    }

    private static Week week(Point point, Point p90) {
        if (point.firstDay() == null || point.lastDay() == null) {
            throw new IllegalStateException("A week without its days.");
        }
        return new Week(
                LocalDate.parse(point.key()),
                point.firstDay(),
                point.lastDay(),
                value(point.value()),
                p90 == null ? null : value(p90.value()));
    }

    /**
     * A dashboard KPI copied field by field. A ready {@code qc.*} KPI other than {@code qc.status} is refused: the public
     * {@link Value} has no member for it, and an empty figure must never pass for one.
     */
    static Kpi kpi(DashboardResponse.Kpi kpi) {
        MetricResponse result = kpi.result();
        QcSection qc = kpi.qc();
        if (result != null) {
            return new Kpi(
                    kpi.metric(),
                    kpi.label(),
                    kpi.test(),
                    kpi.compare(),
                    kpi.ci(),
                    result.dataFrom(),
                    value(result.value()),
                    result.previous() == null ? null : value(result.previous()),
                    null);
        }
        if (qc == null) {
            throw new IllegalStateException("A results dashboard KPI without figures.");
        }
        if (qc.available() && !Metric.QC_STATUS.metricName().equals(kpi.metric())) {
            throw new IllegalStateException(QC_KPI_NOT_SUMMARISED);
        }
        return new Kpi(
                kpi.metric(),
                kpi.label(),
                kpi.test(),
                kpi.compare(),
                kpi.ci(),
                null,
                qc.available() ? value(qc.result().value()) : null,
                null,
                qc.state());
    }

    private static Value value(MetricResponse.Value value) {
        MetricResponse.Rate rate = value.rate();
        MetricResponse.Duration duration = value.duration();
        MetricResponse.QcStatus status = value.qcStatus();
        return new Value(
                value.count(),
                rate == null
                        ? null
                        : new Rate(rate.numerator(), rate.denominator(), rate.rate(), rate.lower(), rate.upper()),
                duration == null ? null : new Duration(duration.n(), duration.minutes()),
                status == null
                        ? null
                        : new QcStatus(
                                status.runs(),
                                status.accepted(),
                                status.warning(),
                                status.rejected(),
                                status.reviewOpen()));
    }

    private static Range range(Window window) {
        return new Range(window.firstDay(), window.lastDay(), window.days());
    }

    /** One snapshot for the caller's reads and these figures: a REPEATABLE READ (or stricter) transaction. */
    private static void requireRepeatableRead() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(NO_TRANSACTION);
        }
        Integer isolation = TransactionSynchronizationManager.getCurrentTransactionIsolationLevel();
        if (isolation == null || isolation < TransactionDefinition.ISOLATION_REPEATABLE_READ) {
            throw new IllegalStateException(NOT_REPEATABLE_READ);
        }
    }
}
