package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.shared.ApiDocs;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The named metrics and the department dashboard (plan S2.5). {@code @PreAuthorize} is only a coarse gate (the
 * permission in at least one department); {@link MetricsService} checks {@code DASHBOARD_READ} in the requested
 * department.
 */
@RestController
@Tag(name = "metrics", description = "Named metrics and department dashboards (aggregates only)")
class MetricsController {

    static final String RANGE_DESCRIPTION = "Preset period ending today in Guyana: 7d, 30d, 60d or 90d (the last 7,"
            + " 30, 60 or 90 days), quarter (from the first day of the current calendar quarter) or year (from 1"
            + " January). Default 30d. Not together with from and to.";
    static final String FROM_DESCRIPTION = "First Guyana calendar day of a custom period (inclusive), e.g."
            + " 2026-11-01, from 2000-01-01 to 2099-12-31; needs to. A custom period is at most 366 days, counting"
            + " both from and to.";
    static final String TO_DESCRIPTION = "Last Guyana calendar day of a custom period (inclusive), from"
            + " 2000-01-01 to 2099-12-31 and not before from; needs from. A custom period is at most 366 days,"
            + " counting both from and to.";

    private final MetricsService metrics;
    private final DashboardService dashboards;
    private final AmrDashboardService amrDashboards;

    MetricsController(MetricsService metrics, DashboardService dashboards, AmrDashboardService amrDashboards) {
        this.metrics = metrics;
        this.dashboards = dashboards;
        this.amrDashboards = amrDashboards;
    }

    @GetMapping("/api/v1/metrics/{metric}")
    @PreAuthorize("hasAuthority('DASHBOARD_READ')")
    @Operation(
            operationId = "getMetric",
            summary = "One named metric",
            description = "One metric of a department over a period of Guyana calendar days: results.volume,"
                    + " results.positivity_rate and results.abnormal_rate (with the Wilson 95% interval),"
                    + " results.tat_median and results.tat_p90 (minutes), qc.status, qc.violations and qc.precision"
                    + " (one QC lot and level at a time, never pooled). Grouping: results.* metrics by day, week,"
                    + " region or test; qc.status and qc.violations by day, week or test (not region); qc.precision"
                    + " not at all. Comparison with the previous period of the same length: results.* metrics only."
                    + " Periods are whole Guyana calendar days: a preset, or a custom period of at most 366 days"
                    + " between 2000-01-01 and 2099-12-31. Aggregates only. Needs DASHBOARD_READ in the department,"
                    + " and QC_READ there for qc.* metrics.")
    @ApiResponse(responseCode = "200", description = "The metric")
    @ApiResponse(
            responseCode = "400",
            description = "An invalid parameter (field errors)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.VALIDATION_PROBLEM)))
    @ApiResponse(
            responseCode = "403",
            description = "No permission to read dashboards in the department, or (qc.* metrics) QC results",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "No such metric; the department does not exist or is not one of yours (the same answer in"
                    + " both cases); the test is not one of the department's; or no such QC lot",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "503",
            description = "Statistics are being prepared (results.* metrics, while the daily rollups are built) or QC"
                    + " results are being prepared (qc.* metrics, while stored QC readings are evaluated). Try again"
                    + " after Retry-After seconds.",
            headers =
                    @Header(name = "Retry-After", description = "Seconds to wait", schema = @Schema(type = "integer")),
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    MetricResponse getMetric(
            @Parameter(
                            description = "Metric name",
                            schema =
                                    @Schema(
                                            type = "string",
                                            allowableValues = {
                                                "results.volume",
                                                "results.positivity_rate",
                                                "results.abnormal_rate",
                                                "results.tat_median",
                                                "results.tat_p90",
                                                "qc.status",
                                                "qc.violations",
                                                "qc.precision"
                                            }))
                    @PathVariable
                    String metric,
            @Parameter(description = "Department code, e.g. serology", required = true)
                    @RequestParam(name = "department", required = false)
                    String department,
            @Parameter(description = "Test code, e.g. dengue_igm; every test of the department when absent")
                    @RequestParam(name = "test", required = false)
                    String test,
            @Parameter(
                            description = RANGE_DESCRIPTION,
                            schema =
                                    @Schema(
                                            type = "string",
                                            allowableValues = {"7d", "30d", "60d", "90d", "quarter", "year"}))
                    @RequestParam(name = "range", required = false)
                    String range,
            @Parameter(description = FROM_DESCRIPTION, schema = @Schema(type = "string", format = "date"))
                    @RequestParam(name = "from", required = false)
                    String from,
            @Parameter(description = TO_DESCRIPTION, schema = @Schema(type = "string", format = "date"))
                    @RequestParam(name = "to", required = false)
                    String to,
            @Parameter(
                            description = "Group the values into a series. results.* metrics: day, week, region"
                                    + " or test; qc.status and qc.violations: day, week or test (not region);"
                                    + " qc.precision: no grouping (one series per QC lot). Anything else is a 400.",
                            schema =
                                    @Schema(
                                            type = "string",
                                            allowableValues = {"day", "week", "region", "test"}))
                    @RequestParam(name = "groupBy", required = false)
                    String groupBy,
            @Parameter(
                            description = "Compare with the previous period of the same length. results.* metrics"
                                    + " only; for qc.* metrics it is a 400.",
                            schema =
                                    @Schema(
                                            type = "string",
                                            allowableValues = {"previous"}))
                    @RequestParam(name = "compare", required = false)
                    String compare,
            @Parameter(
                            description = "qc.precision only: one QC lot; every numeric lot in use when absent",
                            schema = @Schema(type = "string", format = "uuid"))
                    @RequestParam(name = "lot", required = false)
                    String lot) {
        return metrics.metric(metric, department, test, range, from, to, groupBy, compare, lot);
    }

    @GetMapping("/api/v1/departments/{code}/dashboard")
    @PreAuthorize("hasAuthority('DASHBOARD_READ')")
    @Operation(
            operationId = "getDepartmentDashboard",
            summary = "A department's dashboard",
            description = "The department's configured KPIs and charts with their figures for a period of Guyana"
                    + " calendar days (KPIs with the change from the previous period where configured). While QC"
                    + " results are being prepared, each qc.* entry is an unavailable QC section (state only, no"
                    + " values) and the rest of the dashboard is unaffected; the same without QC_READ in the department"
                    + " (state NOT_PERMITTED). Microbiology's dashboard (S3b.9a) is its AMR KPI row (each KPI's figures"
                    + " in amr, read in one snapshot, never cached; no charts: they read the amr.* metric endpoints),"
                    + " nationally or for one facility. Needs DASHBOARD_READ in the department.")
    @ApiResponse(responseCode = "200", description = "The dashboard")
    @ApiResponse(
            responseCode = "400",
            description = "An invalid period or facility (field errors); a facility on a dashboard without AMR figures",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.VALIDATION_PROBLEM)))
    @ApiResponse(
            responseCode = "403",
            description = "No permission to read dashboards in the department",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "The department does not exist or is not one of yours (the same answer in both cases); or"
                    + " (Microbiology) no such active facility, checked only after access",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "503",
            description = "Statistics are being prepared (while the daily rollups are built). Try again after"
                    + " Retry-After seconds.",
            headers =
                    @Header(name = "Retry-After", description = "Seconds to wait", schema = @Schema(type = "integer")),
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    DashboardResponse getDepartmentDashboard(
            @Parameter(description = "Department code, e.g. serology") @PathVariable String code,
            @Parameter(
                            description = RANGE_DESCRIPTION,
                            schema =
                                    @Schema(
                                            type = "string",
                                            allowableValues = {"7d", "30d", "60d", "90d", "quarter", "year"}))
                    @RequestParam(name = "range", required = false)
                    String range,
            @Parameter(description = FROM_DESCRIPTION, schema = @Schema(type = "string", format = "date"))
                    @RequestParam(name = "from", required = false)
                    String from,
            @Parameter(description = TO_DESCRIPTION, schema = @Schema(type = "string", format = "date"))
                    @RequestParam(name = "to", required = false)
                    String to,
            @Parameter(description = AmrMetricsController.FACILITY_DESCRIPTION)
                    @RequestParam(name = "facility", required = false)
                    String facility) {
        return amrDashboards.serves(code)
                ? amrDashboards.dashboard(code, range, from, to, facility)
                : dashboards.dashboard(code, range, from, to, facility);
    }
}
