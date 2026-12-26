package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.shared.ApiDocs;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Per-save confirmation (plan S2.4b). {@code @PreAuthorize} is only a coarse gate; {@link ProjectionStatusService}
 * checks the event's department.
 */
@RestController
@RequestMapping("/api/v1/projections")
@Tag(name = "projections", description = "Whether a saved result has reached the figures")
class ProjectionController {

    private final ProjectionStatusService service;

    ProjectionController(ProjectionStatusService service) {
        this.service = service;
    }

    @GetMapping("/{eventId}")
    @PreAuthorize("hasAuthority('RESULT_READ')")
    @Operation(
            operationId = "getProjectionStatus",
            summary = "Whether a saved result has reached the figures",
            description = "PENDING until the department's figures include the saved result, then DONE. Send the"
                    + " eventId returned when the result was saved. Needs RESULT_READ in the result's department.")
    @ApiResponse(responseCode = "200", description = "The status of the save")
    @ApiResponse(
            responseCode = "403",
            description = "No permission to read results in any department",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "No such save in your departments (the same answer whether or not it exists elsewhere)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    ProjectionStatusResponse getProjectionStatus(
            @Parameter(description = "The eventId of the save", schema = @Schema(type = "string", format = "uuid"))
                    @PathVariable
                    String eventId) {
        return service.status(eventId);
    }
}
