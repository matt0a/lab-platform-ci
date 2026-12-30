package gy.gov.moh.nphrl.labplatform.audit.internal;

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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The audit log page (plan S3.5, D55). {@code @PreAuthorize} is the coarse gate; {@link AuditEventService} requires
 * {@code AUDIT_READ} through an all-departments grant. Query parameters are read as text and validated by
 * {@link AuditEventQuery}, so no submitted value reaches a log or an exception.
 */
@RestController
@RequestMapping("/api/v1/audit-events")
@Tag(name = "audit", description = "The audit log: who did what, when and in which department (metadata only)")
class AuditEventController {

    private final AuditEventService service;

    AuditEventController(AuditEventService service) {
        this.service = service;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('AUDIT_READ')")
    @Operation(
            operationId = "listAuditEvents",
            summary = "The audit log",
            description = "One page of the audit log, newest first, " + AuditEventQuery.PAGE_SIZE + " per page:"
                    + " every department's rows (restricted departments included) and the rows that belong to no"
                    + " department, optionally filtered by department, action and Guyana calendar days. Each row is"
                    + " metadata only: time, the actor's role login, action, entity type and department; never the"
                    + " changed values. Needs AUDIT_READ through an all-departments grant (Admin, Director, Quality"
                    + " assurance). Page through the log with nextCursor and previousCursor (keyset paging, the same"
                    + " cost at any depth); there are no page numbers. A cursor is only a position: the filters and"
                    + " days apply on every page.")
    @ApiResponse(responseCode = "200", description = "One page of the audit log")
    @ApiResponse(
            responseCode = "400",
            description = "An invalid query parameter: an unknown department code or action, a date that is not"
                    + " YYYY-MM-DD (2000-01-01 to 2999-12-31), to before from, a cursor that is malformed or out of"
                    + " date (start again from the first page), or the removed page number (page through the log"
                    + " with cursor)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.VALIDATION_PROBLEM)))
    @ApiResponse(
            responseCode = "403",
            description = "No permission to read the audit log",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    AuditEventPageResponse listAuditEvents(
            @Parameter(
                            description =
                                    "Department code, e.g. serology; without it, every department and the rows of none")
                    @RequestParam(name = "department", required = false)
                    String department,
            @Parameter(description = "Only this action", schema = @Schema(implementation = AuditAction.class))
                    @RequestParam(name = "action", required = false)
                    String action,
            @Parameter(
                            description = "First Guyana calendar day (inclusive)",
                            schema = @Schema(type = "string", format = "date"))
                    @RequestParam(name = "from", required = false)
                    String from,
            @Parameter(
                            description = "Last Guyana calendar day (inclusive); on or after from",
                            schema = @Schema(type = "string", format = "date"))
                    @RequestParam(name = "to", required = false)
                    String to,
            // Removed (M1.19): received only to be refused, and left out of the API description.
            @Parameter(hidden = true) @RequestParam(name = KeysetCursor.OFFSET_PAGE, required = false) String page,
            @Parameter(
                            description = "A position from nextCursor or previousCursor of an earlier page, sent with"
                                    + " the same filters and days. Omit for the first page")
                    @RequestParam(name = "cursor", required = false)
                    String cursor) {
        return service.list(department, action, from, to, page, cursor);
    }
}
