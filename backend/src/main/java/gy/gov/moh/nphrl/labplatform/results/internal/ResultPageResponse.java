package gy.gov.moh.nphrl.labplatform.results.internal;

import gy.gov.moh.nphrl.labplatform.shared.AuditedPage;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * One page of the results list, paged by cursor only (plans M1.10, M1.19: no page numbers).
 *
 * <p>An audited page (main-application plan, section 5d, step M4.6): {@link #auditedItems()} is its own list component,
 * the same instance, so the count written is the count served; the compact constructor copies the list, so a page
 * cannot change after it is wrapped.
 */
@Schema(
        name = "ResultPage",
        description = "One page of results, newest received first unless sorted otherwise",
        requiredProperties = {"items", "size", "totalItems", "nextCursor", "previousCursor"})
record ResultPageResponse(
        List<ResultResponse> items,

        @Schema(description = "Page size", minimum = "1", maximum = "200")
        int size,

        @Schema(description = "Results matching the filters")
        long totalItems,

        @Schema(
                types = {"string", "null"},
                description = "Send as cursor (with the same filters, sort and size) for the next page; null on the"
                        + " last page")
        String nextCursor,

        @Schema(
                types = {"string", "null"},
                description = "Send as cursor (with the same filters, sort and size) for the previous page; null on"
                        + " the first page")
        String previousCursor)
        implements AuditedPage<ResultResponse> {

    ResultPageResponse {
        items = List.copyOf(items);
    }

    @Override
    public List<ResultResponse> auditedItems() {
        return items;
    }
}
