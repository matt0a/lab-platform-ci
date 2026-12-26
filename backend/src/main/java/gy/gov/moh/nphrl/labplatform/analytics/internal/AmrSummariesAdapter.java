package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries;
import gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison;
import gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison.Window;
import gy.gov.moh.nphrl.labplatform.analytics.ReportingPeriods;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrAntibiogramResponse.AmrAntibiogramPanel;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrMetricResponse.AmrPoint;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrMetricResponse.AmrValue;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrMetricsService.AmrQuery;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards.Dashboard;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory.Department;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * {@link AmrSummaries} through the dashboard's own KPI loop, {@link AmrDashboardService#kpiRow} (S3b.10): the same
 * computation as {@code GET /api/v1/departments/micro/dashboard} and the Director hub's Microbiology panel, so the
 * figures are equal by construction (plan S3b.12). Authorisation runs first ({@link AmrMetricsService#authorised},
 * {@code DASHBOARD_READ}), then the facility lookup (404 for an unknown or inactive one).
 *
 * <p>Not {@code @Transactional}: it runs in the caller's REPEATABLE READ transaction, which {@code AmrMetricsJdbc}
 * requires (it refuses anything weaker), so the caller's rows and these figures come from one snapshot. The internal
 * {@link AmrMetricResponse} is copied field by field into the public records; no internal type leaves the module.
 *
 * <p>{@link #culturesByMonth} (plan S3.10) is {@code amr.cultures} grouped by month through
 * {@link AmrMetricsService#compute}, the method behind {@code GET /api/v1/metrics/amr.cultures?groupBy=month}, after
 * the same checks as {@link #summarise}, in the same order.
 *
 * <p>{@link #antibiogram} (plan S3b.13, D101) is {@code amr.antibiogram} through
 * {@link AmrMetricsService#computeAntibiogram}, the method behind {@code GET /api/v1/metrics/amr.antibiogram}, after the
 * same checks, copied field by field (the fewer-than-30 rule already applied: no share below the minimum).
 */
@Component
class AmrSummariesAdapter implements AmrSummaries {

    private final AmrDashboardService dashboard;
    private final AmrMetricsService amr;
    private final DepartmentDirectory directory;
    private final DepartmentDashboards dashboards;

    AmrSummariesAdapter(
            AmrDashboardService dashboard,
            AmrMetricsService amr,
            DepartmentDirectory directory,
            DepartmentDashboards dashboards) {
        this.dashboard = dashboard;
        this.amr = amr;
        this.directory = directory;
        this.dashboards = dashboards;
    }

    @Override
    public Summary summarise(UUID departmentId, ReportingPeriods.Period period, String facilityCode) {
        Department department = authorised(departmentId, period, facilityCode);
        List<Kpi> kpis = dashboard.kpiRow(department, reporting(period), facilityCode).stream()
                .map(AmrSummariesAdapter::kpi)
                .toList();
        return new Summary(kpis);
    }

    @Override
    public List<Month> culturesByMonth(UUID departmentId, ReportingPeriods.Period period, String facilityCode) {
        Department department = authorised(departmentId, period, facilityCode);
        requireAmrDashboard(department);
        AmrMetricResponse cultures = amr.compute(new AmrQuery(
                AmrMetric.CULTURES, department.code(), reporting(period), AmrGrouping.MONTH, facilityCode, null));
        return cultures.series().stream().map(AmrSummariesAdapter::month).toList();
    }

    @Override
    public Antibiogram antibiogram(UUID departmentId, ReportingPeriods.Period period, String facilityCode) {
        Department department = authorised(departmentId, period, facilityCode);
        requireAmrDashboard(department);
        AmrAntibiogramResponse answer = amr.computeAntibiogram(department.code(), reporting(period), facilityCode);
        return new Antibiogram(
                answer.minimumTested(),
                answer.breakpoints(),
                answer.awareEdition(),
                answer.illustrativePanel(),
                answer.unpanelledFirstIsolates(),
                answer.excludedNonUrine(),
                answer.panels().stream().map(AmrSummariesAdapter::panel).toList());
    }

    /** Not an AMR dashboard: refused as summarise refuses it (AmrDashboardService.kpiRow), before any AMR query. */
    private void requireAmrDashboard(Department department) {
        boolean amrDashboard =
                dashboards.forDepartment(department.id()).map(Dashboard::amr).orElse(false);
        if (!amrDashboard) {
            throw new IllegalStateException("Not an AMR dashboard.");
        }
    }

    private static AntibiogramPanel panel(AmrAntibiogramPanel panel) {
        return new AntibiogramPanel(
                panel.group(),
                panel.label(),
                panel.labelParts().stream()
                        .map(part -> new AntibiogramLabelPart(part.text(), part.italic()))
                        .toList(),
                panel.antibiotics().stream()
                        .map(antibiotic -> new AntibiogramAntibiotic(
                                antibiotic.code(), antibiotic.name(), antibiotic.awareGroup(), antibiotic.urineOnly()))
                        .toList(),
                panel.organisms().stream()
                        .map(row -> new AntibiogramRow(
                                row.code(),
                                row.name(),
                                row.firstIsolates(),
                                row.cells().stream()
                                        .map(cell -> new AntibiogramCell(
                                                cell.antibiotic(),
                                                cell.state(),
                                                cell.tested(),
                                                cell.susceptible(),
                                                cell.intermediate(),
                                                cell.resistant(),
                                                cell.susceptibleShare()))
                                        .toList()))
                        .toList());
    }

    /**
     * The department by id if the caller knows it (404) and holds {@code DASHBOARD_READ} there (403), then the facility
     * if one is given (404 for an unknown or inactive one): authorisation first, so a refused caller cannot probe
     * facility codes.
     */
    private Department authorised(UUID departmentId, ReportingPeriods.Period period, String facilityCode) {
        Objects.requireNonNull(departmentId, "departmentId");
        Objects.requireNonNull(period, "period");
        String code = directory.findAll().stream()
                .filter(candidate -> candidate.id().equals(departmentId))
                .map(Department::code)
                .findFirst()
                .orElseThrow(() -> Problems.notFound(AmrMetricsService.DEPARTMENT_NOT_FOUND));
        Department department = amr.authorised(code);
        if (facilityCode != null) {
            amr.activeFacility(facilityCode);
        }
        return department;
    }

    /** The AMR figures read the current window only; the previous one exists because the type requires it. */
    private static ReportingPeriod reporting(ReportingPeriods.Period period) {
        Window window = period.window();
        return new ReportingPeriod(period.preset(), PeriodComparison.between(window.firstDay(), window.lastDay()));
    }

    private static Month month(AmrPoint point) {
        Long count = point.value().count();
        if (count == null) {
            throw new IllegalStateException("A cultures month without a count.");
        }
        return new Month(point.key(), point.firstDay(), point.lastDay(), count);
    }

    private static Kpi kpi(DashboardResponse.Kpi kpi) {
        AmrMetricResponse figures = kpi.amr();
        if (figures == null) {
            throw new IllegalStateException("An AMR KPI without AMR figures.");
        }
        AmrValue value = figures.value();
        Count count = value.categories() == null
                ? null
                : new Count(
                        value.count(),
                        value.categories().stream()
                                .map(entry -> new Category(entry.category(), entry.count()))
                                .toList());
        Rate rate = value.rate() == null
                ? null
                : new Rate(
                        value.rate().numerator(),
                        value.rate().denominator(),
                        value.rate().rate(),
                        value.rate().lower(),
                        value.rate().upper(),
                        value.rate().lowConfidence());
        List<Phenotype> phenotypes = value.phenotypes() == null
                ? null
                : value.phenotypes().stream()
                        .map(share -> new Phenotype(
                                share.phenotype(),
                                share.resistant(),
                                share.screened(),
                                share.notScreened(),
                                share.share(),
                                share.lower(),
                                share.upper(),
                                share.tooFewIsolates()))
                        .toList();
        return new Kpi(kpi.metric(), kpi.label(), kpi.specimen(), count, rate, phenotypes);
    }
}
