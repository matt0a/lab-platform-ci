package gy.gov.moh.nphrl.labplatform.qc;

import java.util.Objects;
import java.util.UUID;

/**
 * A corrective action closed the open review of a rejected QC run (plan S2.3b, S2.6b). Published when the review
 * closes, in the closing transaction. Carries ids only, never the action text.
 *
 * @param eventId UUIDv7 of this event (audit deduplication)
 * @param runId the QC run whose review was closed
 * @param correctiveActionId the corrective action recorded (plan S2.6b)
 */
public record QcCorrectiveActionRecorded(UUID eventId, UUID departmentId, UUID runId, UUID correctiveActionId) {

    public QcCorrectiveActionRecorded {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(departmentId, "departmentId");
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(correctiveActionId, "correctiveActionId");
    }
}
