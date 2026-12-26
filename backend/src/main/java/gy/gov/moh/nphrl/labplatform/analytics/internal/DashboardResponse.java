package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.analytics.internal.MetricResponse.Range;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * A department's dashboard (plan S2.5): its configuration (KPIs and charts, from the department file) with each
 * entry's figures for the period. {@code results.*} entries carry {@code result}; {@code qc.*} entries carry a typed
 * {@code qc} section instead, which is unavailable (no counts, statuses or values) while QC results are being prepared.
 * Microbiology's dashboard (S3b.9a) has {@code amr.*} KPIs only, each carrying {@code amr}, and no charts.
 *
 * @param department department code
 * @param departmentName display name
 * @param range the period
 * @param previousRange the previous period of the same length (used by the KPIs that compare)
 * @param kpis the KPI row, in file order
 * @param charts the charts, in file order
 */
@Schema(
        name = "DepartmentDashboard",
        description = "A department's dashboard: its configured KPIs and charts with their figures for the period",
        requiredProperties = {"department", "departmentName", "range", "previousRange", "kpis", "charts"})
record DashboardResponse(
        @Schema(description = "Department code") String department,
        @Schema(description = "Department display name") String departmentName,
        Range range,

        @Schema(description = "The previous period of the same length")
        Range previousRange,

        List<Kpi> kpis,
        List<Chart> charts) {

    DashboardResponse {
        kpis = List.copyOf(kpis);
        charts = List.copyOf(charts);
    }

    /**
     * One KPI.
     *
     * @param specimen an {@code amr.*} KPI's specimen group (S3b.9a), or null
     * @param result the figures of a {@code results.*} KPI; null otherwise
     * @param qc the figures of a {@code qc.*} KPI; null otherwise
     * @param amr the figures of an {@code amr.*} KPI (Microbiology, S3b.9a); null otherwise
     */
    @Schema(
            name = "DashboardKpi",
            description = "One KPI: results.* KPIs have result, qc.* KPIs have a qc section, amr.* KPIs have amr",
            requiredProperties = {"metric", "label", "test", "compare", "ci", "specimen", "result", "qc", "amr"})
    record Kpi(
            @Schema(description = "Metric name, e.g. results.volume or amr.positivity")
            String metric,

            @Schema(description = "Display label") String label,

            @Schema(
                    types = {"string", "null"},
                    description = "Test code, or null for every test")
            String test,

            @Schema(description = "True to show the change against the previous period")
            boolean compare,

            @Schema(description = "True to show the 95% interval of a rate")
            boolean ci,

            @Schema(
                    types = {"string", "null"},
                    description = "amr.cultures and amr.positivity KPIs: the specimen group the figures are limited to"
                            + " (BLOOD, URINE or OTHER); null for every specimen")
            String specimen,

            @Schema(
                    types = {"object", "null"},
                    description = "Figures of a results.* KPI")
            MetricResponse result,

            @Schema(
                    types = {"object", "null"},
                    description = "Figures of a qc.* KPI")
            QcSection qc,

            @Schema(
                    types = {"object", "null"},
                    description = "Figures of an amr.* KPI (Microbiology), for the facility filter if one is given")
            AmrMetricResponse amr) {}

    /**
     * One chart.
     *
     * @param result the figures of a {@code results.*} chart; null for {@code qc.*}
     * @param qc the figures of a {@code qc.*} chart; null for {@code results.*}
     */
    @Schema(
            name = "DashboardChart",
            description = "One chart: results.* charts have result, qc.* charts have a qc section",
            requiredProperties = {"type", "metric", "title", "test", "groupBy", "ci", "result", "qc"})
    record Chart(
            @Schema(allowableValues = {"line", "bar"}) String type,

            @Schema(description = "Metric name, e.g. results.positivity_rate")
            String metric,

            @Schema(description = "Display title") String title,

            @Schema(
                    types = {"string", "null"},
                    description = "Test code, or null for every test")
            String test,

            @Schema(
                    types = {"string", "null"},
                    description = "Grouping of the series: day, week, region or test; null for a single value")
            String groupBy,

            @Schema(description = "True to show the 95% interval of a rate")
            boolean ci,

            @Schema(
                    types = {"object", "null"},
                    description = "Figures of a results.* chart")
            MetricResponse result,

            @Schema(
                    types = {"object", "null"},
                    description = "Figures of a qc.* chart")
            QcSection qc) {}

    /**
     * The QC part of a dashboard entry (the QC readiness contract, plan S2.5). Unavailable while stored QC readings are
     * being evaluated: then it holds the state only, never counts, statuses or values, so an unevaluated run is never
     * shown as passing. The frontend shows "Quality-control results are being prepared". Also unavailable, with state
     * {@code NOT_PERMITTED}, when the caller lacks {@code QC_READ} in the department (S2.10a review).
     *
     * @param available true when {@code result} holds the evaluated figures
     * @param state {@code READY} when available, otherwise {@code PREPARING}, {@code FAILED}, {@code DISABLED} or
     *     {@code NOT_PERMITTED}
     * @param result the figures when available, otherwise null
     */
    @Schema(
            name = "DashboardQcSection",
            description = "The QC figures of a dashboard entry; or only the state (no counts, statuses or values) while"
                    + " QC results are being prepared (PREPARING, FAILED, DISABLED) or when the caller may not read QC"
                    + " results in the department (NOT_PERMITTED)",
            requiredProperties = {"available", "state", "result"})
    record QcSection(
            boolean available,

            @Schema(allowableValues = {"READY", "PREPARING", "FAILED", "DISABLED", MetricsService.QC_NOT_PERMITTED})
            String state,

            @Schema(
                    types = {"object", "null"},
                    description = "The figures when available")
            MetricResponse result) {

        static QcSection unavailable(String state) {
            return new QcSection(false, state, null);
        }

        static QcSection of(MetricResponse result) {
            return new QcSection(true, "READY", result);
        }
    }
}
