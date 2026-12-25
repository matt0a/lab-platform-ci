package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.analytics.internal.MetricResponse.QcStatus;
import gy.gov.moh.nphrl.labplatform.analytics.internal.MetricResponse.Range;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

/**
 * The Director hub (plan S2.10a): every department the caller may see, side by side, for one period. Each figure is the
 * one the department's dashboard shows for the same period: a results panel's from {@link MetricsService}, the
 * Microbiology panel's (S3b.10) the AMR KPI row of its dashboard, nationally, from {@link AmrMetricsService} through
 * {@link AmrDashboardService#kpiRow}. Aggregates only: no patient code, accession number, result, sample, QC run or
 * reading id.
 *
 * @param range the period
 * @param previousRange the previous period of the same length (the base of every change)
 * @param departments one panel per department, ordered by department code
 */
@Schema(
        name = "Hub",
        description = "The Director hub: every department side by side for one period. A results panel (kind RESULTS)"
                + " holds volume, positivity where configured and median turnaround time (each with the change from"
                + " the previous period) and the QC status; the Microbiology panel (kind AMR) holds the AMR KPI row of"
                + " its dashboard for every facility and no QC. Aggregates only, never patient identifiers.",
        requiredProperties = {"range", "previousRange", "departments"})
record HubResponse(
        Range range,

        @Schema(description = "The previous period of the same length")
        Range previousRange,

        @Schema(description = "One panel per department, ordered by department code")
        List<Department> departments) {

    HubResponse {
        departments = List.copyOf(departments);
    }

    /** A panel built from results metrics (every department without an AMR dashboard). */
    static final String KIND_RESULTS = "RESULTS";

    /** A panel built from the AMR KPI row of the department's dashboard (Microbiology, S3b.10). */
    static final String KIND_AMR = "AMR";

    /**
     * One department's panel: a results panel ({@code kind} RESULTS: volume, configured positivity, turnaround and QC)
     * or an AMR panel ({@code kind} AMR, S3b.10: the dashboard's AMR KPI row for every facility, and a QC section
     * {@code NOT_CONFIGURED}).
     *
     * @param department department code (the drill-in goes to its dashboard)
     * @param departmentName display name
     * @param kind {@code RESULTS} or {@code AMR}
     * @param volume {@code results.volume} over every test, compared with the previous period; null for AMR
     * @param positivity the department's configured positivity KPI; null where none is configured, and for AMR
     * @param turnaroundMedian {@code results.tat_median} over every test, compared with the previous period; null for
     *     AMR
     * @param qc the QC status, or only the state (while QC results are being prepared, without {@code QC_READ}, or
     *     {@code NOT_CONFIGURED} for a department that configures no QC)
     * @param amrKpis AMR: the KPIs of {@code GET /api/v1/departments/{code}/dashboard} without a facility, for the same
     *     period; null for RESULTS
     */
    @Schema(
            name = "HubDepartment",
            description = "One department's panel in the Director hub: a results panel (kind RESULTS) or the"
                    + " Microbiology panel (kind AMR)",
            requiredProperties = {
                "department",
                "departmentName",
                "kind",
                "volume",
                "positivity",
                "turnaroundMedian",
                "qc",
                "amrKpis"
            })
    record Department(
            @Schema(description = "Department code, e.g. serology")
            String department,

            @Schema(description = "Department display name") String departmentName,

            @Schema(
                    allowableValues = {KIND_RESULTS, KIND_AMR},
                    description = "RESULTS: volume, positivity, turnaround and QC; AMR: the AMR KPI row (amrKpis)"
                            + " and no QC")
            String kind,

            @Schema(
                    types = {"object", "null"},
                    description = "results.volume over every test, with the change from the previous period; null for"
                            + " an AMR panel")
            MetricResponse volume,

            @Schema(
                    types = {"object", "null"},
                    description = "The department's configured positivity, or null where none is configured and for an"
                            + " AMR panel")
            Positivity positivity,

            @Schema(
                    types = {"object", "null"},
                    description = "results.tat_median over every test, with the change from the previous period; null"
                            + " for an AMR panel")
            MetricResponse turnaroundMedian,

            QcSection qc,

            @Schema(
                    types = {"array", "null"},
                    description = "AMR panel: the department dashboard's AMR KPI row for every facility (equal to the"
                            + " kpis of its dashboard for the same period, without a facility); null for a results"
                            + " panel")
            List<DashboardResponse.Kpi> amrKpis) {

        Department {
            amrKpis = amrKpis == null ? null : List.copyOf(amrKpis);
        }

        /** A results panel. */
        static Department results(
                String department,
                String departmentName,
                MetricResponse volume,
                Positivity positivity,
                MetricResponse turnaroundMedian,
                QcSection qc) {
            return new Department(
                    department, departmentName, KIND_RESULTS, volume, positivity, turnaroundMedian, qc, null);
        }

        /** An AMR panel: no results figures and no QC ({@code NOT_CONFIGURED}). */
        static Department amr(String department, String departmentName, List<DashboardResponse.Kpi> amrKpis) {
            return new Department(
                    department,
                    departmentName,
                    KIND_AMR,
                    null,
                    null,
                    null,
                    QcSection.unavailable(QcSection.NOT_CONFIGURED),
                    amrKpis);
        }
    }

    /**
     * The positivity a department's dashboard configures (its first {@code results.positivity_rate} KPI).
     *
     * @param label the KPI's display label, e.g. "Dengue IgM positivity"
     * @param result the figures, with the Wilson 95% interval and the change in percentage points
     */
    @Schema(
            name = "HubPositivity",
            description = "The department's configured positivity, with its label",
            requiredProperties = {"label", "result"})
    record Positivity(@Schema(description = "Display label") String label, MetricResponse result) {}

    /**
     * The QC part of a panel (the QC readiness contract, plan S2.5). Unavailable while stored QC readings are being
     * evaluated: then it holds the state only, never counts, statuses or rules, so an unevaluated run is never shown as
     * passing. The frontend shows "Quality-control results are being prepared". Also unavailable, with state
     * {@code NOT_PERMITTED}, when the caller lacks {@code QC_READ} in the department (S2.10a review), and with state
     * {@code NOT_CONFIGURED} when the department's file configures no QC (S3b.10). That state is decided first, before
     * the permission and the QC readiness: it is a fact of configuration, so the screen shows no QC tile and never
     * waits for one.
     *
     * @param available true when the other members hold the evaluated figures
     * @param state {@code READY} when available, otherwise {@code NOT_CONFIGURED}, {@code PREPARING}, {@code FAILED},
     *     {@code DISABLED} or {@code NOT_PERMITTED}
     * @param openRejectedRuns rejected runs of the period still waiting for a corrective action; null when unavailable
     * @param runs the runs of the period by derived status and review state ({@code qc.status}); null when unavailable
     * @param lastViolation the latest reading of the period with a rule violation, or null (none, or unavailable)
     */
    @Schema(
            name = "HubQcSection",
            description = "The QC status of a department for the period; or only the state (no counts, statuses or"
                    + " rules) while QC results are being prepared (PREPARING, FAILED, DISABLED), when the caller may"
                    + " not read QC results in the department (NOT_PERMITTED), or when the department configures no QC"
                    + " (NOT_CONFIGURED: the hub shows no QC tile)",
            requiredProperties = {"available", "state", "openRejectedRuns", "runs", "lastViolation"})
    record QcSection(
            boolean available,

            @Schema(
                    allowableValues = {
                        "READY",
                        "PREPARING",
                        "FAILED",
                        "DISABLED",
                        MetricsService.QC_NOT_PERMITTED,
                        QcSection.NOT_CONFIGURED
                    })
            String state,

            @Schema(
                    types = {"integer", "null"},
                    format = "int64",
                    minimum = "0",
                    description = "Rejected runs of the period still waiting for a corrective action")
            Long openRejectedRuns,

            @Schema(
                    types = {"object", "null"},
                    description = "The runs of the period by derived status and review state (qc.status)")
            QcStatus runs,

            @Schema(
                    types = {"object", "null"},
                    description = "The latest reading of the period with a rule violation, or null")
            LastViolation lastViolation) {

        /** The state of a department whose file configures no QC (S3b.10). */
        static final String NOT_CONFIGURED = "NOT_CONFIGURED";

        static QcSection unavailable(String state) {
            return new QcSection(false, state, null, null, null);
        }

        static QcSection of(QcStatus runs, LastViolation lastViolation) {
            return new QcSection(true, "READY", runs.reviewOpen(), runs, lastViolation);
        }
    }

    /**
     * The latest flagged QC reading of the period: which test and control, which rules, and when. QC material only.
     *
     * @param test test code
     * @param testName test display name
     * @param level control level of a numeric control, or null for a kit control
     * @param control name of a kit control (e.g. "Positive control"), or null for a numeric control
     * @param rules every rule the reading violates, in the fixed rule order
     * @param reject true if any of them rejects the run (anything but 1-2s)
     * @param measuredAt when the reading was measured (UTC instant)
     */
    @Schema(
            name = "HubQcViolation",
            description = "The latest QC reading of the period with a rule violation",
            requiredProperties = {"test", "testName", "level", "control", "rules", "reject", "measuredAt"})
    record LastViolation(
            @Schema(description = "Test code") String test,
            @Schema(description = "Test display name") String testName,

            @Schema(
                    types = {"integer", "null"},
                    minimum = "1",
                    description = "Control level of a numeric or limit control; null for a kit control")
            Integer level,

            @Schema(
                    types = {"string", "null"},
                    description = "Name of a kit or limit control (a limit control has both a level and a name, e.g."
                            + " Antigen positive control); null for a numeric control")
            String control,

            @ArraySchema(
                    arraySchema =
                            @Schema(
                                    description = "Every rule the reading violates, in the fixed rule order: 1-2s"
                                            + " (warning), 1-3s, 2-2s, R-4s, 4-1s, 10x, KIT_CONTROL_MISMATCH,"
                                            + " KIT_LIMIT"),
                    schema =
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
                                    }),
                    minItems = 1)
            List<String> rules,

            @Schema(description = "True if any of the rules rejects the run (anything but 1-2s)")
            boolean reject,

            @Schema(description = "When the reading was measured (UTC instant)")
            Instant measuredAt) {

        LastViolation {
            rules = List.copyOf(rules);
        }
    }
}
