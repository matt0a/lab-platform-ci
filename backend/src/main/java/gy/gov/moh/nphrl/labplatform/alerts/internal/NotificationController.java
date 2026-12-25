package gy.gov.moh.nphrl.labplatform.alerts.internal;

import gy.gov.moh.nphrl.labplatform.shared.ApiDocs;
import gy.gov.moh.nphrl.labplatform.shared.KeysetCursor;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The caller's in-app notifications (plan S3.3). {@code ALERT_READ} (Admin, Director, Lab head; Data entry 403) is the
 * coarse gate; {@link NotificationService} limits everything to the caller's own notifications in the departments in
 * which they hold it.
 */
@RestController
@RequestMapping("/api/v1/notifications")
@Tag(name = "notifications", description = "Your alerts: rejected QC runs in your departments")
class NotificationController {

    private final NotificationService service;

    NotificationController(NotificationService service) {
        this.service = service;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('ALERT_READ')")
    @Operation(
            operationId = "listNotifications",
            summary = "Your notifications",
            description = "One page of your own notifications in the departments where you hold ALERT_READ, newest"
                    + " first, " + NotificationService.PAGE_SIZE + " per page. Each carries a typed subject (QC_RUN:"
                    + " the run, the control lot to chart, the test and the run time). Page through the list with"
                    + " nextCursor and previousCursor (keyset paging, the same cost at any depth); there are no page"
                    + " numbers. A cursor is only a position: on every page the list holds only your own"
                    + " notifications, in the chosen state, in your alert departments.")
    @ApiResponse(responseCode = "200", description = "One page of notifications")
    @ApiResponse(
            responseCode = "400",
            description = "An invalid query parameter: a state other than open or all, a cursor that is malformed or"
                    + " out of date (start again from the first page), or the removed page number (page through the"
                    + " list with cursor)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.VALIDATION_PROBLEM)))
    @ApiResponse(
            responseCode = "403",
            description = "No permission to read alerts",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    NotificationPageResponse listNotifications(
            @Parameter(
                            description = "open (not yet acknowledged) or all",
                            schema =
                                    @Schema(
                                            type = "string",
                                            allowableValues = {"open", "all"},
                                            defaultValue = "open"))
                    @RequestParam(name = "state", required = false)
                    String state,
            // Removed (M1.19): received only to be refused, and left out of the API description.
            @Parameter(hidden = true) @RequestParam(name = KeysetCursor.OFFSET_PAGE, required = false) String page,
            @Parameter(
                            description = "A position from nextCursor or previousCursor of an earlier page, sent with"
                                    + " the same state. Omit for the first page")
                    @RequestParam(name = "cursor", required = false)
                    String cursor) {
        return service.list(state, page, cursor);
    }

    @GetMapping("/summary")
    @PreAuthorize("hasAuthority('ALERT_READ')")
    @Operation(
            operationId = "getNotificationSummary",
            summary = "How many of your notifications are open",
            description = "The open count for the header, over the same notifications as the list.")
    @ApiResponse(responseCode = "200", description = "The open count")
    @ApiResponse(
            responseCode = "403",
            description = "No permission to read alerts",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    NotificationSummaryResponse getNotificationSummary() {
        return service.summary();
    }

    @PostMapping("/{id}/acknowledge")
    @PreAuthorize("hasAuthority('ALERT_READ')")
    @Operation(
            operationId = "acknowledgeNotification",
            summary = "Acknowledge one of your notifications",
            description = "Marks it acknowledged. Acknowledging it again changes nothing and answers the same."
                    + " Only its recipient can acknowledge it.")
    @ApiResponse(responseCode = "200", description = "The acknowledged notification")
    @ApiResponse(
            responseCode = "403",
            description = "No permission to read alerts",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "Not one of your notifications (the same answer whether or not it exists); nothing changed",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    NotificationResponse acknowledgeNotification(
            @Parameter(description = "The notification", schema = @Schema(type = "string", format = "uuid"))
                    @PathVariable
                    String id) {
        return service.acknowledge(id);
    }
}
