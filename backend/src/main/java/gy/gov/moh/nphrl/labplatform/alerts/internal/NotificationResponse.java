package gy.gov.moh.nphrl.labplatform.alerts.internal;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

/**
 * One notification of the caller (plan S3.3, S3b.11). The message is built at read time from the test, department and
 * rule code; the run time is a field of its own, formatted by the frontend. No patient identifier and no free text: a
 * RESULT subject carries the result's id only.
 *
 * @param state {@code OPEN} or {@code ACKNOWLEDGED}
 * @param acknowledgedAt null while open
 * @param subject what the alert is about, typed by {@code subject.type}
 */
@Schema(
        name = "Notification",
        description = "One of your notifications: an alert raised for one of your departments",
        requiredProperties = {"id", "state", "createdAt", "department", "ruleCode", "message", "subject"})
record NotificationResponse(
        UUID id,
        @Schema(allowableValues = {"OPEN", "ACKNOWLEDGED"}) String state,

        @Schema(description = "When the notification was delivered (UTC)")
        Instant createdAt,

        @Schema(description = "When you acknowledged it (UTC); absent while open", nullable = true)
        Instant acknowledgedAt,

        Department department,

        @Schema(description = "The rule found, e.g. 1-3s or CRE", example = "1-3s")
        String ruleCode,

        @Schema(
                description = "Plain-language summary, e.g. \"Glucose QC run rejected by rule 1-3s\" or \"CRE detected"
                        + " in a culture\"")
        String message,

        Subject subject) {

    static final String OPEN = "OPEN";
    static final String ACKNOWLEDGED = "ACKNOWLEDGED";

    /** The alert's department. */
    @Schema(
            name = "NotificationDepartment",
            requiredProperties = {"code", "name"})
    record Department(String code, String name) {}

    /** A test, by code and display name. */
    @Schema(
            name = "NotificationTest",
            requiredProperties = {"code", "name"})
    record Test(String code, String name) {}

    /**
     * What the alert is about. {@code QC_RUN}: {@code runId}, {@code lotId} (the control lot whose Levey-Jennings chart
     * shows the rule), {@code test} and {@code runAt}. {@code RESULT} (S3b.11, a CRE culture): {@code resultId} and
     * {@code test}.
     */
    @Schema(
            name = "NotificationSubject",
            description = "What the alert is about. QC_RUN: runId, lotId, test and runAt. RESULT (S3b.11): resultId and"
                    + " test. Fields that do not apply to the type are absent.",
            requiredProperties = {"type"})
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Subject(
            AlertSubjectType type,
            @Schema(description = "The QC run (QC_RUN)") UUID runId,

            @Schema(description = "The control lot whose Levey-Jennings chart shows the rule (QC_RUN)")
            UUID lotId,

            @Schema(description = "When the run was performed, UTC (QC_RUN)")
            Instant runAt,

            @Schema(description = "The result (RESULT)") UUID resultId,
            Test test) {}
}
