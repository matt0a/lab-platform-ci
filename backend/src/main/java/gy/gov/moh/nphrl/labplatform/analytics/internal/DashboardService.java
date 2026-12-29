package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.analytics.RollupReadiness;
import gy.gov.moh.nphrl.labplatform.analytics.internal.DashboardResponse.QcSection;
import gy.gov.moh.nphrl.labplatform.analytics.internal.MetricsService.Target;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards.Dashboard;
import gy.gov.moh.nphrl.labplatform.qc.QcPreparationState;
import gy.gov.moh.nphrl.labplatform.qc.QcPreparingException;
import gy.gov.moh.nphrl.labplatform.qc.QcReadiness;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@code GET /api/v1/departments/{code}/dashboard} (plan S2.5): the department's configured KPIs and charts with their
 * figures, computed by {@link MetricsService} exactly as {@code GET /api/v1/metrics/{metric}} would.
 *
 * <p><b>QC readiness contract.</b> An aggregate response: while QC results are being prepared (state PREPARING, FAILED
 * or DISABLED, or covered readings without an evaluation) it still answers 200, and each {@code qc.*} entry is a typed
 * unavailable section with the state only. A caller without {@code QC_READ} in the department gets the same typed
 * unavailable sections, with state {@code NOT_PERMITTED} (S2.10a review). The {@code results.*} entries are
 * unaffected. They need the rollups: while
 * those are being built the whole dashboard answers 503 "Statistics are being prepared" (S2.4a).
 *
 * <p>Only the {@code results.*} entries are cached (through the metric cache); {@code qc.*} are read every time (D29).
 */
@Service
class DashboardService {

    private final MetricsService metrics;
    private final DepartmentDashboards dashboards;
    private final RollupReadiness rollupReadiness;
    private final QcReadiness qcReadiness;

    DashboardService(
            MetricsService metrics,
            DepartmentDashboards dashboards,
            RollupReadiness rollupReadiness,
            QcReadiness qcReadiness) {
        this.metrics = metrics;
        this.dashboards = dashboards;
        this.rollupReadiness = rollupReadiness;
        this.qcReadiness = qcReadiness;
    }

    /**
     * The dashboard of department {@code code} for the period. An AMR dashboard (Microbiology) is
     * {@link AmrDashboardService}'s; the facility filter belongs to it, so here a facility is a 400, after the access
     * checks.
     *
     * @throws org.springframework.web.ErrorResponseException 400 (period field errors, or a facility), 404 (department
     *     not found or not yours), 503 (statistics being prepared)
     * @throws org.springframework.security.access.AccessDeniedException (403) without {@code DASHBOARD_READ} there
     */
    @Transactional(readOnly = true)
    public DashboardResponse dashboard(String code, String range, String from, String to, String facility) {
        List<FieldError> errors = new ArrayList<>();
        ReportingPeriod period = ReportingPeriod.parse(range, from, to, metrics.today(), errors);
        if (!errors.isEmpty()) {
            throw Problems.invalid(errors);
        }
        if (code == null || code.length() > MetricQuery.MAX_CODE_LENGTH) {
            throw Problems.notFound(MetricsService.DEPARTMENT_NOT_FOUND);
        }
        Target department = metrics.resolve(code);
        if (facility != null && !facility.isBlank()) {
            throw Problems.invalid(List.of(new FieldError("facility", AmrDashboardService.FACILITY_NOT_AVAILABLE)));
        }
        Dashboard dashboard =
                dashboards.forDepartment(department.department().id()).orElse(Dashboard.EMPTY);
        if (dashboard.amr()) {
            throw new IllegalStateException("An AMR dashboard is served by the AMR dashboard service.");
        }
        boolean hasResults = dashboard.kpis().stream().anyMatch(kpi -> isResults(kpi.metric()))
                || dashboard.charts().stream().anyMatch(chart -> isResults(chart.metric()));
        if (hasResults) {
            rollupReadiness.requireReady();
        }

        List<DashboardResponse.Kpi> kpis = kpiRow(department, dashboard, period, true);
        List<DashboardResponse.Chart> charts = new ArrayList<>();
        for (DepartmentDashboards.Chart chart : dashboard.charts()) {
            Metric metric = metric(chart.metric());
            Grouping grouping = chart.groupBy() == null
                    ? null
                    : Grouping.fromCode(chart.groupBy()).orElseThrow();
            MetricQuery query = MetricQuery.forDashboard(metric, code, chart.test(), period, grouping, false);
            Target target = department.withTest(chart.test());
            Supplier<MetricResponse> figures = () -> metrics.compute(target, query);
            charts.add(new DashboardResponse.Chart(
                    chart.type(),
                    chart.metric(),
                    chart.title(),
                    chart.test(),
                    chart.groupBy(),
                    chart.ci(),
                    metric.isResults() ? figures.get() : null,
                    metric.isQc() ? qcSection(department, figures) : null));
        }
        return new DashboardResponse(
                department.department().code(),
                department.department().name(),
                MetricsService.range(period.windows().current(), period.preset()),
                MetricsService.range(period.windows().previous(), null),
                kpis,
                charts);
    }

    /**
     * The department's results KPI row for the period: every KPI of its dashboard file, in file order, each computed by
     * {@link MetricsService} with the file's own metric, test and comparison ({@code department.withTest}), {@code qc.*}
     * KPIs as typed QC sections. The single KPI loop behind {@link #dashboard} ({@code cached} true: through the metric
     * cache, as before S3.10) and {@code DashboardSummariesAdapter} ({@code cached} false: every figure read with
     * {@link MetricsService#computeUncached} in the caller's snapshot, plan S3.10). Opens no transaction; the caller has
     * resolved the department ({@link MetricsService#resolve}, {@code DASHBOARD_READ}) and checked the rollups.
     */
    List<DashboardResponse.Kpi> kpiRow(Target department, Dashboard dashboard, ReportingPeriod period, boolean cached) {
        String code = department.department().code();
        List<DashboardResponse.Kpi> kpis = new ArrayList<>();
        for (DepartmentDashboards.Kpi kpi : dashboard.kpis()) {
            Metric metric = metric(kpi.metric());
            MetricQuery query = MetricQuery.forDashboard(metric, code, kpi.test(), period, null, kpi.comparePrevious());
            Target target = department.withTest(kpi.test());
            Supplier<MetricResponse> figures =
                    cached ? () -> metrics.compute(target, query) : () -> metrics.computeUncached(target, query);
            kpis.add(new DashboardResponse.Kpi(
                    kpi.metric(),
                    kpi.label(),
                    kpi.test(),
                    kpi.comparePrevious(),
                    kpi.ci(),
                    null,
                    metric.isResults() ? figures.get() : null,
                    metric.isQc() ? qcSection(department, figures) : null,
                    null));
        }
        return List.copyOf(kpis);
    }

    /**
     * The QC figures; an unavailable section without {@code QC_READ} in the department (S2.10a review), or with the
     * state only while QC results are being prepared.
     */
    private QcSection qcSection(Target department, Supplier<MetricResponse> figures) {
        if (!MetricsService.canReadQc(department)) {
            return QcSection.unavailable(MetricsService.QC_NOT_PERMITTED);
        }
        QcPreparationState state = qcReadiness.state();
        if (state != QcPreparationState.READY) {
            return QcSection.unavailable(state.name());
        }
        try {
            return QcSection.of(figures.get());
        } catch (QcPreparingException preparing) {
            QcPreparationState now = qcReadiness.state();
            return QcSection.unavailable(
                    now == QcPreparationState.READY ? QcPreparationState.PREPARING.name() : now.name());
        }
    }

    private static boolean isResults(String metric) {
        return metric(metric).isResults();
    }

    private static Metric metric(String name) {
        return Metric.fromName(name)
                .orElseThrow(() -> new IllegalStateException("A dashboard names a metric the catalogue lacks."));
    }
}
