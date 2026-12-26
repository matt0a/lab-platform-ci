package gy.gov.moh.nphrl.labplatform.alerts.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * One page of the caller's notifications (plan S3.3), newest first. Paged by cursor only (plans M1.13, M1.19: no page
 * numbers).
 */
@Schema(
        name = "NotificationPage",
        description = "One page of your notifications, newest first",
        requiredProperties = {"items", "size", "totalItems", "nextCursor", "previousCursor"})
record NotificationPageResponse(
        List<NotificationResponse> items,

        @Schema(description = "Page size", minimum = "1") int size,

        @Schema(description = "Notifications in the chosen state")
        long totalItems,

        @Schema(
                types = {"string", "null"},
                description = "Send as cursor (with the same state) for the next page; null on the last page")
        String nextCursor,

        @Schema(
                types = {"string", "null"},
                description = "Send as cursor (with the same state) for the previous page; null on the first page")
        String previousCursor) {}
