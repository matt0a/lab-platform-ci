package gy.gov.moh.nphrl.labplatform.audit.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * One page of the audit log (plan S3.5), newest first, with every department for the department filter: audit readers
 * filter by any department, restricted ones included (D55), which the Admin's {@code /me} does not list. Paged by
 * cursor only (plans M1.12, M1.19: no page numbers).
 */
@Schema(
        name = "AuditEventPage",
        description = "One page of the audit log, newest first",
        requiredProperties = {"items", "size", "totalItems", "departments", "nextCursor", "previousCursor"})
record AuditEventPageResponse(
        List<AuditEventResponse> items,

        @Schema(description = "Page size (fixed)", minimum = "1")
        int size,

        @Schema(description = "Audit rows matching the filters")
        long totalItems,

        @Schema(description = "Every department by code, for the department filter (restricted ones included)")
        List<AuditEventResponse.Department> departments,

        @Schema(
                types = {"string", "null"},
                description =
                        "Send as cursor (with the same filters and days) for the next page; null on the last" + " page")
        String nextCursor,

        @Schema(
                types = {"string", "null"},
                description = "Send as cursor (with the same filters and days) for the previous page; null on the"
                        + " first page")
        String previousCursor) {}
