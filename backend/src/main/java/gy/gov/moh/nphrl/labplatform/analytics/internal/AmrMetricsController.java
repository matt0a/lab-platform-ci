package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.shared.ApiDocs;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The AMR metrics of Microbiology over HTTP (plan S3b.9a; figures of S3b.7): one operation per metric, each at its
 * literal path {@code /api/v1/metrics/amr.<name>} (more specific than {@code /api/v1/metrics/{metric}}, so
 * {@code getMetric} never sees them), with an explicit operationId and the groupings of the plan's metric matrix. The
 * Microbiology dashboard's charts read these.
 *
 * <p>{@code @PreAuthorize} is only a coarse gate (the permission in at least one department); {@link AmrMetricsService}
 * checks {@code DASHBOARD_READ} in the department before anything else, then the facility. Aggregates only, never a
 * patient identifier; figures only, no antibiotic is named or recommended (D51), except that the antibiogram names
 * antibiotics as reference data, in a fixed order that never depends on a figure.
 *
 * <p>The {@code range} parameter is documented by {@link MetricsController#RANGE_DESCRIPTION} without an enum, so the
 * preset list has one definition for these operations ({@link ReportingPeriod} decides what is accepted).
 */
@RestController
@Tag(name = "metrics", description = "Named metrics and department dashboards (aggregates only)")
class AmrMetricsController {

    static final String FACILITY_DESCRIPTION = "Microbiology only: a facility code (e.g. GPH) to filter the figures to"
            + " the samples it sent; every facility (national) when absent. An unknown or inactive facility is a 404,"
            + " checked only after access. First isolates are deduplicated nationally before the filter.";

    private static final String COMMON = " Over a period of Guyana calendar days (by the sample's received time):"
            + " a preset, or a custom period of at most 366 days between 2000-01-01 and 2099-12-31. Computed from the"
            + " raw rows on each request (never cached). Aggregates only; figures only, no antibiotic is named or"
            + " recommended. Needs DASHBOARD_READ in the department.";

    private final AmrMetricsService amr;

    AmrMetricsController(AmrMetricsService amr) {
        this.amr = amr;
    }

    /** The errors every AMR metric operation documents (Problem Details). */
    @Target(ElementType.METHOD)
    @Retention(RetentionPolicy.RUNTIME)
    @ApiResponse(responseCode = "200", description = "The metric")
    @ApiResponse(
            responseCode = "400",
            description = "An invalid parameter (field errors)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.VALIDATION_PROBLEM)))
    @ApiResponse(
            responseCode = "403",
            description = "No permission to read dashboards in the department",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "The department does not exist or is not one of yours (the same answer in both cases); the"
                    + " department has no culture results; or no such active facility (checked only after access)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @interface AmrMetricResponses {}

    @GetMapping("/api/v1/metrics/amr.cultures")
    @PreAuthorize("hasAuthority('DASHBOARD_READ')")
    @Operation(
            operationId = "getAmrCultures",
            summary = "AMR: cultures",
            description = "Microbiology cultures (one culture result per sample), every category including REJECTED,"
                    + " with the count per category. Grouping: month, facility or specimen." + COMMON)
    @AmrMetricResponses
    AmrMetricResponse getAmrCultures(
            @Parameter(description = "Department code: micro", required = true)
                    @RequestParam(name = "department", required = false)
                    String department,
            @Parameter(description = MetricsController.RANGE_DESCRIPTION)
                    @RequestParam(name = "range", required = false)
                    String range,
            @Parameter(
                            description = MetricsController.FROM_DESCRIPTION,
                            schema = @Schema(type = "string", format = "date"))
                    @RequestParam(name = "from", required = false)
                    String from,
            @Parameter(
                            description = MetricsController.TO_DESCRIPTION,
                            schema = @Schema(type = "string", format = "date"))
                    @RequestParam(name = "to", required = false)
                    String to,
            @Parameter(
                            description = "Group the values into a series; anything else is a 400",
                            schema =
                                    @Schema(
                                            type = "string",
                                            allowableValues = {"month", "facility", "specimen"}))
                    @RequestParam(name = "groupBy", required = false)
                    String groupBy,
            @Parameter(description = FACILITY_DESCRIPTION) @RequestParam(name = "facility", required = false)
                    String facility) {
        return amr.metric("amr.cultures", department, range, from, to, groupBy, facility);
    }

    @GetMapping("/api/v1/metrics/amr.positivity")
    @PreAuthorize("hasAuthority('DASHBOARD_READ')")
    @Operation(
            operationId = "getAmrPositivity",
            summary = "AMR: culture positivity",
            description = "Performed cultures (every category but REJECTED) with ORGANISM_ISOLATED, with the Wilson 95%"
                    + " interval; no rate when no culture was performed. Grouping: specimen, month or facility."
                    + COMMON)
    @AmrMetricResponses
    AmrMetricResponse getAmrPositivity(
            @Parameter(description = "Department code: micro", required = true)
                    @RequestParam(name = "department", required = false)
                    String department,
            @Parameter(description = MetricsController.RANGE_DESCRIPTION)
                    @RequestParam(name = "range", required = false)
                    String range,
            @Parameter(
                            description = MetricsController.FROM_DESCRIPTION,
                            schema = @Schema(type = "string", format = "date"))
                    @RequestParam(name = "from", required = false)
                    String from,
            @Parameter(
                            description = MetricsController.TO_DESCRIPTION,
                            schema = @Schema(type = "string", format = "date"))
                    @RequestParam(name = "to", required = false)
                    String to,
            @Parameter(
                            description = "Group the values into a series; anything else is a 400",
                            schema =
                                    @Schema(
                                            type = "string",
                                            allowableValues = {"specimen", "month", "facility"}))
                    @RequestParam(name = "groupBy", required = false)
                    String groupBy,
            @Parameter(description = FACILITY_DESCRIPTION) @RequestParam(name = "facility", required = false)
                    String facility) {
        return amr.metric("amr.positivity", department, range, from, to, groupBy, facility);
    }

    @GetMapping("/api/v1/metrics/amr.contamination")
    @PreAuthorize("hasAuthority('DASHBOARD_READ')")
    @Operation(
            operationId = "getAmrContamination",
            summary = "AMR: blood-culture contamination",
            description = "Performed blood cultures recorded CONTAMINATED (the recorded classification), with the"
                    + " Wilson 95% interval; no rate when no blood culture was performed. Grouping: month or facility."
                    + COMMON)
    @AmrMetricResponses
    AmrMetricResponse getAmrContamination(
            @Parameter(description = "Department code: micro", required = true)
                    @RequestParam(name = "department", required = false)
                    String department,
            @Parameter(description = MetricsController.RANGE_DESCRIPTION)
                    @RequestParam(name = "range", required = false)
                    String range,
            @Parameter(
                            description = MetricsController.FROM_DESCRIPTION,
                            schema = @Schema(type = "string", format = "date"))
                    @RequestParam(name = "from", required = false)
                    String from,
            @Parameter(
                            description = MetricsController.TO_DESCRIPTION,
                            schema = @Schema(type = "string", format = "date"))
                    @RequestParam(name = "to", required = false)
                    String to,
            @Parameter(
                            description = "Group the values into a series; anything else is a 400",
                            schema =
                                    @Schema(
                                            type = "string",
                                            allowableValues = {"month", "facility"}))
                    @RequestParam(name = "groupBy", required = false)
                    String groupBy,
            @Parameter(description = FACILITY_DESCRIPTION) @RequestParam(name = "facility", required = false)
                    String facility) {
        return amr.metric("amr.contamination", department, range, from, to, groupBy, facility);
    }

    @GetMapping("/api/v1/metrics/amr.priority_resistance")
    @PreAuthorize("hasAuthority('DASHBOARD_READ')")
    @Operation(
            operationId = "getAmrPriorityResistance",
            summary = "AMR: priority resistance (ESBL, CRE, MRSA)",
            description = "Per priority phenotype (ESBL, CRE, MRSA): the share of screened first isolates with it"
                    + " (first isolate per patient and organism over the period, deduplicated nationally), with the"
                    + " first isolates not screened counted apart; no share below 30 screened isolates (too few"
                    + " isolates). Grouping: month or facility." + COMMON)
    @AmrMetricResponses
    AmrMetricResponse getAmrPriorityResistance(
            @Parameter(description = "Department code: micro", required = true)
                    @RequestParam(name = "department", required = false)
                    String department,
            @Parameter(description = MetricsController.RANGE_DESCRIPTION)
                    @RequestParam(name = "range", required = false)
                    String range,
            @Parameter(
                            description = MetricsController.FROM_DESCRIPTION,
                            schema = @Schema(type = "string", format = "date"))
                    @RequestParam(name = "from", required = false)
                    String from,
            @Parameter(
                            description = MetricsController.TO_DESCRIPTION,
                            schema = @Schema(type = "string", format = "date"))
                    @RequestParam(name = "to", required = false)
                    String to,
            @Parameter(
                            description = "Group the values into a series; anything else is a 400",
                            schema =
                                    @Schema(
                                            type = "string",
                                            allowableValues = {"month", "facility"}))
                    @RequestParam(name = "groupBy", required = false)
                    String groupBy,
            @Parameter(description = FACILITY_DESCRIPTION) @RequestParam(name = "facility", required = false)
                    String facility) {
        return amr.metric("amr.priority_resistance", department, range, from, to, groupBy, facility);
    }

    @GetMapping("/api/v1/metrics/amr.top_organisms")
    @PreAuthorize("hasAuthority('DASHBOARD_READ')")
    @Operation(
            operationId = "getAmrTopOrganisms",
            summary = "AMR: organisms by first isolates",
            description = "The number of first isolates (first isolate per patient and organism over the period,"
                    + " deduplicated nationally); grouped by organism, most frequent first." + COMMON)
    @AmrMetricResponses
    AmrMetricResponse getAmrTopOrganisms(
            @Parameter(description = "Department code: micro", required = true)
                    @RequestParam(name = "department", required = false)
                    String department,
            @Parameter(description = MetricsController.RANGE_DESCRIPTION)
                    @RequestParam(name = "range", required = false)
                    String range,
            @Parameter(
                            description = MetricsController.FROM_DESCRIPTION,
                            schema = @Schema(type = "string", format = "date"))
                    @RequestParam(name = "from", required = false)
                    String from,
            @Parameter(
                            description = MetricsController.TO_DESCRIPTION,
                            schema = @Schema(type = "string", format = "date"))
                    @RequestParam(name = "to", required = false)
                    String to,
            @Parameter(
                            description = "Group the values into a series; anything else is a 400",
                            schema =
                                    @Schema(
                                            type = "string",
                                            allowableValues = {"organism"}))
                    @RequestParam(name = "groupBy", required = false)
                    String groupBy,
            @Parameter(description = FACILITY_DESCRIPTION) @RequestParam(name = "facility", required = false)
                    String facility) {
        return amr.metric("amr.top_organisms", department, range, from, to, groupBy, facility);
    }

    /**
     * Organisms by specimen group and by month (plan S3b.15): every specimen group and month in one answer, for the
     * top-organisms table and the organisms-over-time chart. Not one of the generic AMR metrics (no {@code groupBy}).
     */
    @GetMapping("/api/v1/metrics/amr.organisms")
    @PreAuthorize("hasAuthority('DASHBOARD_READ')")
    @Operation(
            operationId = "getAmrOrganisms",
            summary = "AMR: organisms by specimen and by month",
            description = "First isolates per organism, deduplicated nationally before the facility filter: over the"
                    + " period across specimens once per patient and organism (as amr.top_organisms), within blood,"
                    + " urine and other specimens once per patient, organism and specimen group, and per Guyana"
                    + " calendar month once per patient, organism (and specimen group) and month; every month the"
                    + " period touches, every organism with a non-zero count, and the top five organisms of each"
                    + " specimen view. Counts only; organisms are ranked, never antibiotics." + COMMON)
    @AmrMetricResponses
    AmrOrganismsResponse getAmrOrganisms(
            @Parameter(description = "Department code: micro", required = true)
                    @RequestParam(name = "department", required = false)
                    String department,
            @Parameter(description = MetricsController.RANGE_DESCRIPTION)
                    @RequestParam(name = "range", required = false)
                    String range,
            @Parameter(
                            description = MetricsController.FROM_DESCRIPTION,
                            schema = @Schema(type = "string", format = "date"))
                    @RequestParam(name = "from", required = false)
                    String from,
            @Parameter(
                            description = MetricsController.TO_DESCRIPTION,
                            schema = @Schema(type = "string", format = "date"))
                    @RequestParam(name = "to", required = false)
                    String to,
            @Parameter(description = FACILITY_DESCRIPTION) @RequestParam(name = "facility", required = false)
                    String facility) {
        return amr.organisms(department, range, from, to, facility);
    }

    /**
     * The cumulative antibiogram (plan S3b.13): percent susceptible per organism and antibiotic of the current culture
     * form's panels, in one answer. Not one of the generic AMR metrics (no {@code groupBy}, not in {@link AmrMetric}).
     */
    @GetMapping("/api/v1/metrics/amr.antibiogram")
    @PreAuthorize("hasAuthority('DASHBOARD_READ')")
    @Operation(
            operationId = "getAmrAntibiogram",
            summary = "AMR: antibiogram (percent susceptible)",
            description = "Cumulative antibiogram (CLSI M39): for each organism group with an antibiotic panel in the"
                    + " current culture form, each of its organisms with a first isolate and each antibiotic of the"
                    + " panel, the number of first isolates tested and the share recorded S (I and R are tested but"
                    + " not susceptible). First isolate per patient and organism over the period, across specimens,"
                    + " deduplicated nationally before the facility filter. No share below 30 tested first isolates."
                    + " Antibiotics recorded for urine isolates only count urine first isolates only. Panels,"
                    + " organisms and antibiotics keep the form's and the reference list's fixed order, which ranks"
                    + " nothing. Over a period of Guyana calendar days (by the sample's received time): a preset, or a"
                    + " custom period of at most 366 days between 2000-01-01 and 2099-12-31. Computed from the raw"
                    + " rows on each request (never cached). Aggregates only. Needs DASHBOARD_READ in the department.")
    @AmrMetricResponses
    AmrAntibiogramResponse getAmrAntibiogram(
            @Parameter(description = "Department code: micro", required = true)
                    @RequestParam(name = "department", required = false)
                    String department,
            @Parameter(description = MetricsController.RANGE_DESCRIPTION)
                    @RequestParam(name = "range", required = false)
                    String range,
            @Parameter(
                            description = MetricsController.FROM_DESCRIPTION,
                            schema = @Schema(type = "string", format = "date"))
                    @RequestParam(name = "from", required = false)
                    String from,
            @Parameter(
                            description = MetricsController.TO_DESCRIPTION,
                            schema = @Schema(type = "string", format = "date"))
                    @RequestParam(name = "to", required = false)
                    String to,
            @Parameter(description = FACILITY_DESCRIPTION) @RequestParam(name = "facility", required = false)
                    String facility) {
        return amr.antibiogram(department, range, from, to, facility);
    }
}
