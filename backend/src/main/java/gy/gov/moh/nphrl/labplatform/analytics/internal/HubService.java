package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison.Window;
import gy.gov.moh.nphrl.labplatform.analytics.RollupReadiness;
import gy.gov.moh.nphrl.labplatform.analytics.internal.HubResponse.LastViolation;
import gy.gov.moh.nphrl.labplatform.analytics.internal.HubResponse.Positivity;
import gy.gov.moh.nphrl.labplatform.analytics.internal.HubResponse.QcSection;
import gy.gov.moh.nphrl.labplatform.analytics.internal.MetricsService.Target;
import gy.gov.moh.nphrl.labplatform.analytics.internal.QcMetricsJdbc.FlaggedReading;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards.Dashboard;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.TestLabel;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory.Department;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.qc.QcPreparationState;
import gy.gov.moh.nphrl.labplatform.qc.QcPreparingException;
import gy.gov.moh.nphrl.labplatform.qc.QcReadiness;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@code GET /api/v1/hub} (plan S2.10a): the Director hub. For every department the caller may see with
 * {@code HUB_READ} (and {@code DASHBOARD_READ}), the figures its dashboard shows for the period, so the numbers are
 * equal:
 *
 * <ul>
 *   <li>a <b>results panel</b> ({@code RESULTS}), computed by {@link MetricsService} with the same queries as the
 *       dashboard's KPIs: {@code results.volume} and {@code results.tat_median} over every test and the department's
 *       configured positivity KPI, each compared with the previous period; and the QC status ({@code qc.status} with
 *       its open rejected runs, and the latest flagged reading);
 *   <li>an <b>AMR panel</b> ({@code AMR}, S3b.10) for a department whose dashboard is an AMR dashboard (Microbiology):
 *       the dashboard's AMR KPI row for every facility, from {@link AmrDashboardService#kpiRow} (the method behind
 *       {@code GET /api/v1/departments/{code}/dashboard}), and QC {@code NOT_CONFIGURED}. The hub takes no facility.
 * </ul>
 *
 * <ul>
 *   <li><b>Which departments.</b> Those whose config keeps them on the hub ({@code hubPanel}, S3b.2). Microbiology is on
 *       since S3b.10, with its AMR panel, never a generic panel built from results metrics. The Admin never gets it:
 *       the restricted department is outside the Admin's scope, so it is skipped before anything is read.
 *   <li><b>Access.</b> {@code HUB_READ} is required (403 otherwise, checked before the period and before readiness, so
 *       a department user never learns anything from the answer). Lab heads and data entry hold it nowhere. A
 *       department that configures no QC ({@link DepartmentDashboards#qcConfigured}) has the QC section
 *       {@code NOT_CONFIGURED}, decided before anything else about QC (S3b.10). Otherwise the QC section needs
 *       {@code QC_READ} there; without it the section is typed unavailable ({@code NOT_PERMITTED}, no values; S2.10a
 *       review).
 *   <li><b>Readiness.</b> The results figures need the rollups: while they are being built the whole hub answers 503
 *       "Statistics are being prepared" (S2.4a), as the dashboard does, the AMR panel included. QC follows the QC
 *       readiness contract for an aggregate response (S2.5): while QC results are being prepared (PREPARING, FAILED or
 *       DISABLED, or a covered reading without an evaluation) the hub still answers 200 and that department's QC
 *       section holds the state only.
 *   <li><b>One snapshot, no cache.</b> The whole hub is read in one repeatable-read, read-only transaction, and every
 *       figure is read through {@link MetricsService#computeUncached}: the metric cache is neither read nor written,
 *       because an entry stored by another request while the hub runs could hold a later state (S2.10a review). The
 *       AMR figures are never cached (S3b.7) and are read in the same transaction, so a culture shows on the next
 *       request too. So
 *       every panel, and a department's QC counts and its latest violation, describe the same moment, and QC entry,
 *       re-evaluation and corrective actions show on the next request. The hub is Director-only and low-traffic;
 *       S2.11 measures it.
 *   <li><b>Where the figures come from.</b> Every figure derived from patient results (volume, positivity, turnaround
 *       time) and the QC run counts come only from the metric layer ({@link MetricsService}), so the privacy threshold
 *       of open question 9, when it comes, applies to the hub where it applies to the metrics. The AMR figures come
 *       only from {@link AmrMetricsService} (which runs its authorisation again before any AMR SQL), so suppression
 *       designed there reaches the hub. The latest violation ({@link QcMetricsJdbc#lastViolation}) is outside that
 *       layer: it is QC-material metadata (test, control level or kit-control name, rule codes and a measurement time),
 *       with no patient data.
 * </ul>
 *
 * <p>Nothing here logs; the answer holds aggregates, test and control names, rule codes and a measurement time only,
 * never a patient code, accession number or row id.
 */
@Service
class HubService {

    private final MetricsService metrics;
    private final QcMetricsJdbc qc;
    private final DepartmentDirectory directory;
    private final DepartmentDashboards dashboards;
    private final RollupReadiness rollupReadiness;
    private final QcReadiness qcReadiness;
    private final AmrMetricsService amr;
    private final AmrDashboardService amrDashboard;

    HubService(
            MetricsService metrics,
            QcMetricsJdbc qc,
            DepartmentDirectory directory,
            DepartmentDashboards dashboards,
            RollupReadiness rollupReadiness,
            QcReadiness qcReadiness,
            AmrMetricsService amr,
            AmrDashboardService amrDashboard) {
        this.metrics = metrics;
        this.qc = qc;
        this.directory = directory;
        this.dashboards = dashboards;
        this.rollupReadiness = rollupReadiness;
        this.qcReadiness = qcReadiness;
        this.amr = amr;
        this.amrDashboard = amrDashboard;
    }

    /**
     * The hub for the period.
     *
     * @throws org.springframework.security.access.AccessDeniedException (403) without {@code HUB_READ}
     * @throws org.springframework.web.ErrorResponseException 400 (period field errors), 503 (statistics being prepared)
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public HubResponse hub(String range, String from, String to) {
        AccessContext access = AccessContextHolder.require();
        access.requirePermission(Permission.HUB_READ);
        List<FieldError> errors = new ArrayList<>();
        ReportingPeriod period = ReportingPeriod.parse(range, from, to, metrics.today(), errors);
        if (!errors.isEmpty()) {
            throw Problems.invalid(errors);
        }
        rollupReadiness.requireReady();

        List<HubResponse.Department> panels = new ArrayList<>();
        for (Department department : directory.findAll()) {
            if (access.canSeeDepartment(department.id())
                    && access.hasPermission(department.id(), Permission.HUB_READ)
                    && access.hasPermission(department.id(), Permission.DASHBOARD_READ)
                    && dashboards.hubPanel(department.id())) {
                boolean amrDashboard = dashboards
                        .forDepartment(department.id())
                        .map(Dashboard::amr)
                        .orElse(false);
                panels.add(
                        amrDashboard
                                ? amrPanel(department.code(), period)
                                : panel(metrics.resolve(department.code()), period));
            }
        }
        return new HubResponse(
                MetricsService.range(period.windows().current(), period.preset()),
                MetricsService.range(period.windows().previous(), null),
                panels);
    }

    private HubResponse.Department panel(Target department, ReportingPeriod period) {
        return HubResponse.Department.results(
                department.department().code(),
                department.department().name(),
                compared(department, Metric.VOLUME, period),
                positivity(department, period).orElse(null),
                compared(department, Metric.TAT_MEDIAN, period),
                qcSection(department, period));
    }

    /**
     * The AMR panel (S3b.10): the department dashboard's AMR KPI row for every facility, from the same method as
     * {@code GET /api/v1/departments/{code}/dashboard} without a facility, in this request's snapshot. QC is
     * {@code NOT_CONFIGURED} (an AMR department configures none; the startup loader guarantees it has a culture test).
     */
    private HubResponse.Department amrPanel(String code, ReportingPeriod period) {
        Department department = amr.authorised(code);
        return HubResponse.Department.amr(
                department.code(), department.name(), amrDashboard.kpiRow(department, period, null));
    }

    /** A results metric over every test of the department, compared with the previous period (as the KPI). */
    private MetricResponse compared(Target department, Metric metric, ReportingPeriod period) {
        String code = department.department().code();
        return metrics.computeUncached(department, MetricQuery.forDashboard(metric, code, null, period, null, true));
    }

    /** The department dashboard's first positivity KPI, compared with the previous period; empty where none. */
    private Optional<Positivity> positivity(Target department, ReportingPeriod period) {
        Dashboard dashboard =
                dashboards.forDepartment(department.department().id()).orElse(Dashboard.EMPTY);
        return dashboard.kpis().stream()
                .filter(kpi -> kpi.metric().equals(Metric.POSITIVITY_RATE.metricName()))
                .findFirst()
                .map(kpi -> new Positivity(
                        kpi.label(),
                        metrics.computeUncached(
                                department.withTest(kpi.test()),
                                MetricQuery.forDashboard(
                                        Metric.POSITIVITY_RATE,
                                        department.department().code(),
                                        kpi.test(),
                                        period,
                                        null,
                                        true))));
    }

    /**
     * The QC status; an unavailable section for a department that configures no QC ({@code NOT_CONFIGURED}, decided
     * first: a fact of configuration, not data, so it never reads "being prepared"), without {@code QC_READ} in the
     * department, or with the state only while QC results are being prepared.
     */
    private QcSection qcSection(Target department, ReportingPeriod period) {
        if (!dashboards.qcConfigured(department.department().id())) {
            return QcSection.unavailable(QcSection.NOT_CONFIGURED);
        }
        if (!MetricsService.canReadQc(department)) {
            return QcSection.unavailable(MetricsService.QC_NOT_PERMITTED);
        }
        QcPreparationState state = qcReadiness.state();
        if (state != QcPreparationState.READY) {
            return QcSection.unavailable(state.name());
        }
        try {
            MetricResponse status = metrics.computeUncached(
                    department,
                    MetricQuery.forDashboard(
                            Metric.QC_STATUS, department.department().code(), null, period, null, false));
            Window current = period.windows().current();
            Optional<FlaggedReading> last =
                    qc.lastViolation(department.department().id(), department.testIds(), current.from(), current.to());
            return QcSection.of(
                    status.value().qcStatus(),
                    last.map(reading -> violation(department, reading)).orElse(null));
        } catch (QcPreparingException preparing) {
            QcPreparationState now = qcReadiness.state();
            return QcSection.unavailable(
                    now == QcPreparationState.READY ? QcPreparationState.PREPARING.name() : now.name());
        }
    }

    private static LastViolation violation(Target department, FlaggedReading reading) {
        TestLabel test = department.tests().get(reading.testDefinitionId());
        return new LastViolation(
                test.code(),
                test.name(),
                reading.level(),
                reading.controlName(),
                reading.rules(),
                reading.rules().stream().anyMatch(rule -> !rule.equals(QcMetricsJdbc.WARNING_RULE)),
                reading.measuredAt());
    }
}
