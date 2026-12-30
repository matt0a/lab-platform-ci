package gy.gov.moh.nphrl.labplatform.imports.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * One page of a department's loads, newest first (main-application plan 5c, step S5.10d; Erratum 1's E24).
 *
 * @param items the loads of the page
 * @param nextCursor the position of the next page; null on the last page
 * @param uploadLimitBytes the body limit in force ({@code labplatform.imports.body-limit-bytes}), so that the screen
 *     refuses a larger file before sending it (S5.18)
 */
@Schema(
        name = "ImportLoadPage",
        description = "One page of a department's loads, newest first",
        requiredProperties = {"items", "nextCursor", "uploadLimitBytes"})
record ImportLoadsPage(
        List<ImportLoadResponse> items,

        @Schema(
                types = {"string", "null"},
                description = "Send as cursor (with the same department) for the next page; null on the last page")
        String nextCursor,

        @Schema(description = "The largest file one upload can take, in bytes")
        int uploadLimitBytes) {

    ImportLoadsPage {
        items = List.copyOf(items);
    }
}
