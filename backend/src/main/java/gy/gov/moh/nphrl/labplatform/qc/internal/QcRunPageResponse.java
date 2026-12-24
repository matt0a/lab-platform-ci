package gy.gov.moh.nphrl.labplatform.qc.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * One page of the QC runs list (plan S2.6a), newest run first; paged by cursor only (plans M1.11, M1.19: no page
 * numbers).
 */
@Schema(
        name = "QcRunPage",
        description = "One page of QC runs, newest first",
        requiredProperties = {"items", "size", "totalItems", "nextCursor", "previousCursor"})
record QcRunPageResponse(
        List<QcRunResponse> items,

        @Schema(description = "Page size", minimum = "1", maximum = "200")
        int size,

        @Schema(description = "Runs matching the filters") long totalItems,

        @Schema(
                types = {"string", "null"},
                description =
                        "Send as cursor (with the same filters and size) for the next page; null on the last" + " page")
        String nextCursor,

        @Schema(
                types = {"string", "null"},
                description = "Send as cursor (with the same filters and size) for the previous page; null on the"
                        + " first page")
        String previousCursor) {}
