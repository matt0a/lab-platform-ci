package gy.gov.moh.nphrl.labplatform.alerts.internal;

import io.swagger.v3.oas.annotations.media.Schema;

/** The caller's open notification count, for the header (plan S3.3). */
@Schema(
        name = "NotificationSummary",
        description = "How many of your notifications are open",
        requiredProperties = {"open"})
record NotificationSummaryResponse(@Schema(minimum = "0") long open) {}
