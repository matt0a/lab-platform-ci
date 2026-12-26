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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The Director hub (plan S2.10a). {@code @PreAuthorize} refuses callers without {@code HUB_READ} (department users);
 * {@link HubService} checks it again and shows only the departments the caller may read.
 */
@RestController
@Tag(name = "hub", description = "The Director hub: every department side by side (aggregates only)")
class HubController {

    private final HubService hub;

    HubController(HubService hub) {
        this.hub = hub;
    }

    @GetMapping("/api/v1/hub")
    @PreAuthorize("hasAuthority('HUB_READ')")
    @Operation(
            operationId = "getHub",
            summary = "The Director hub",
            description = "Every department side by side for a period of Guyana calendar days. A results panel"
                    + " (kind RESULTS) holds results.volume, the department's configured positivity (where it has"
                    + " one) and results.tat_median, each with the change from the previous period of the same"
                    + " length, and the QC status (open rejected runs and the latest reading with a rule violation)."
                    + " The Microbiology panel (kind AMR) holds the AMR KPI row of its dashboard for every facility"
                    + " (amrKpis: cultures, blood-culture positivity, contamination, priority resistance), computed"
                    + " only by the AMR metrics, with no comparison, no facility filter and QC NOT_CONFIGURED. The"
                    + " figures are those of the department dashboards for the same period, all read at one moment"
                    + " (never from a cache). A department that configures no QC has the QC state NOT_CONFIGURED."
                    + " While QC results are being prepared, each other QC section is unavailable (state only, no"
                    + " values) and the rest is unaffected; the same for a department where the caller lacks QC_READ"
                    + " (state NOT_PERMITTED). A panel per department where the caller holds HUB_READ and"
                    + " DASHBOARD_READ (the restricted Microbiology department: the Director, not the Admin)."
                    + " Aggregates only. Needs HUB_READ (Director, Admin).")
    @ApiResponse(responseCode = "200", description = "The hub")
    @ApiResponse(
            responseCode = "400",
            description = "An invalid period (field errors)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.VALIDATION_PROBLEM)))
    @ApiResponse(
            responseCode = "403",
            description = "No permission to read the hub (department users)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "503",
            description = "Statistics are being prepared (while the daily rollups are built). Try again after"
                    + " Retry-After seconds.",
            headers =
                    @Header(name = "Retry-After", description = "Seconds to wait", schema = @Schema(type = "integer")),
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    HubResponse getHub(
            @Parameter(
                            description = MetricsController.RANGE_DESCRIPTION,
                            schema =
                                    @Schema(
                                            type = "string",
                                            allowableValues = {"7d", "30d", "60d", "90d", "quarter", "year"}))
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
                    String to) {
        return hub.hub(range, from, to);
    }
}
