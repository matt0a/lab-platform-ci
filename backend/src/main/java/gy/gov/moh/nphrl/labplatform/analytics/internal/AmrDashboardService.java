package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrMetricsService.AmrQuery;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards.Dashboard;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory.Department;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The Microbiology dashboard (plan S3b.9a): {@code GET /api/v1/departments/micro/dashboard?facility=} answers the
 * department file's AMR KPI row (cultures, blood-culture positivity, contamination, the ESBL, CRE and MRSA shares with
 * their "not screened" counts), each computed by {@link AmrMetricsService} exactly as {@code GET /api/v1/metrics/amr.*}
 * would. The charts read the metric endpoints directly, so the answer has no charts.
 *
 * <ul>
 *   <li><b>Access first.</b> The department is resolved among those the caller knows (404 otherwise, the same answer
 *       whether or not it exists) and needs {@code DASHBOARD_READ} there (403: the Admin, whose all-departments grant
 *       does not cover the restricted Microbiology department). Only then is the facility looked up (404 for an
 *       unknown or inactive one), so a caller without access cannot probe facility codes.
 *   <li><b>One snapshot, uncached.</b> Every KPI is read from the raw rows in one REPEATABLE READ transaction (D29, as
 *       the AMR metrics), so the KPIs agree with each other and show a culture on the next request after its save.
 *   <li><b>Figures only (D51)</b>: no antibiotic is named, ranked or recommended. No identifier is returned or logged.
 * </ul>
 */
@Service
class AmrDashboardService {

    /** The field error of a facility on a dashboard that has no AMR figures. */
    static final String FACILITY_NOT_AVAILABLE = "is only available on the Microbiology dashboard";

    private final AmrMetricsService amr;
    private final DepartmentDirectory directory;
    private final DepartmentDashboards dashboards;

    AmrDashboardService(AmrMetricsService amr, DepartmentDirectory directory, DepartmentDashboards dashboards) {
        this.amr = amr;
        this.directory = directory;
        this.dashboards = dashboards;
    }

    /**
     * Whether {@code code} names a department the caller can see whose dashboard holds AMR KPIs: then this service
     * answers its dashboard, otherwise {@link DashboardService}. Reads configuration only, and never answers anything
     * itself: a caller who cannot see the department goes to {@link DashboardService}, whose access checks give the same
     * 404 or 403 as this service's.
     */
    boolean serves(String code) {
        if (code == null || code.length() > MetricQuery.MAX_CODE_LENGTH) {
            return false;
        }
        AccessContext access = AccessContextHolder.require();
        return directory.findAll().stream()
                .filter(department -> department.code().equals(code))
                .filter(department -> access.canSeeDepartment(department.id()))
                .findFirst()
                .flatMap(department -> dashboards.forDepartment(department.id()))
                .map(Dashboard::amr)
                .orElse(false);
    }

    /**
     * The AMR dashboard of department {@code code} for the period, nationally or for one facility.
     *
     * @throws org.springframework.web.ErrorResponseException 400 (period or facility field errors), 404 (department not
     *     found or not yours; unknown or inactive facility, checked after access)
     * @throws org.springframework.security.access.AccessDeniedException (403) without {@code DASHBOARD_READ} there
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public DashboardResponse dashboard(String code, String range, String from, String to, String facility) {
        List<FieldError> errors = new ArrayList<>();
        ReportingPeriod period = ReportingPeriod.parse(range, from, to, amr.today(), errors);
        String facilityCode = facility == null || facility.isBlank() ? null : facility;
        if (facilityCode != null && facilityCode.length() > MetricQuery.MAX_CODE_LENGTH) {
            errors.add(new FieldError("facility", "is too long"));
        }
        if (!errors.isEmpty()) {
            throw Problems.invalid(errors);
        }
        if (code == null || code.length() > MetricQuery.MAX_CODE_LENGTH) {
            throw Problems.notFound(MetricsService.DEPARTMENT_NOT_FOUND);
        }
        Department department = amr.authorised(code);
        if (facilityCode != null) {
            amr.activeFacility(facilityCode);
        }
        return new DashboardResponse(
                department.code(),
                department.name(),
                MetricsService.range(period.windows().current(), period.preset()),
                MetricsService.range(period.windows().previous(), null),
                kpiRow(department, period, facilityCode),
                List.of());
    }

    /**
     * The department's AMR KPI row for the period, nationally ({@code facilityCode} null) or for one active facility:
     * every KPI of its dashboard file, in file order, each computed by {@link AmrMetricsService#compute} (which runs
     * {@link AmrMetricsService#authorised} again before any AMR SQL). The single helper behind the Microbiology dashboard
     * and the Director hub's Microbiology panel (S3b.10), so their figures are equal by construction.
     *
     * <p>The caller has run {@code amr.authorised(code)} (and {@code amr.activeFacility} for a facility) and holds the
     * REPEATABLE READ transaction; this method opens none.
     *
     * @throws IllegalStateException when the department's dashboard is not an AMR dashboard
     */
    List<DashboardResponse.Kpi> kpiRow(Department department, ReportingPeriod period, String facilityCode) {
        Dashboard dashboard = dashboards.forDepartment(department.id()).orElse(Dashboard.EMPTY);
        if (!dashboard.amr() || !dashboard.charts().isEmpty()) {
            throw new IllegalStateException("Not an AMR dashboard.");
        }
        List<DashboardResponse.Kpi> kpis = new ArrayList<>();
        for (DepartmentDashboards.Kpi kpi : dashboard.kpis()) {
            AmrMetric metric = AmrMetric.fromName(kpi.metric())
                    .orElseThrow(
                            () -> new IllegalStateException("A dashboard names an AMR metric the catalogue lacks."));
            AmrMetricResponse figures =
                    amr.compute(new AmrQuery(metric, department.code(), period, null, facilityCode, kpi.specimen()));
            kpis.add(new DashboardResponse.Kpi(
                    kpi.metric(), kpi.label(), null, false, kpi.ci(), kpi.specimen(), null, null, figures));
        }
        return List.copyOf(kpis);
    }
}
