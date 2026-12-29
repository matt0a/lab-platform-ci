package gy.gov.moh.nphrl.labplatform.qc.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

/**
 * A corrective action as the API returns it (plan S2.6b): the create's response, the record linked from a completed
 * {@code qc_corrective_action} save, and each action listed in the Levey-Jennings data. No patient data.
 */
@Schema(
        name = "QcCorrectiveAction",
        description = "What was done about a rejected QC run; recording it closed the run's open review",
        requiredProperties = {"id", "runId", "department", "test", "action", "recordedAt"})
record QcCorrectiveActionResponse(
        @Schema(format = "uuid") UUID id,

        @Schema(format = "uuid", description = "The run whose review the action closed")
        UUID runId,

        @Schema(description = "Department code") String department,
        @Schema(description = "Test code, e.g. glucose") String test,
        @Schema(description = "What was done, as recorded") String action,

        @Schema(description = "When the action was recorded (the review closed then)")
        Instant recordedAt) {

    static QcCorrectiveActionResponse of(QcCorrectiveAction action, String departmentCode, String testCode) {
        return new QcCorrectiveActionResponse(
                action.getId(),
                action.getQcRunId(),
                departmentCode,
                testCode,
                action.getAction(),
                action.getRecordedAt());
    }

    /** Leaves out the text. */
    @Override
    public String toString() {
        return "QcCorrectiveActionResponse[id=" + id + ", runId=" + runId + "]";
    }
}
