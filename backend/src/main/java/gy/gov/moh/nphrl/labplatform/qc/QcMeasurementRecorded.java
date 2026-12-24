package gy.gov.moh.nphrl.labplatform.qc;

import java.util.Objects;
import java.util.UUID;

/**
 * A new control reading was recorded (plan S2.3b). Published once per new reading, in the recording transaction; the
 * backfill evaluates existing readings and never publishes it. Carries ids only: QC data has no patient data.
 *
 * @param eventId UUIDv7 of this event (audit deduplication)
 * @param testId the test definition of the reading
 * @param runId the QC run the reading belongs to
 * @param measurementId the new reading
 */
public record QcMeasurementRecorded(UUID eventId, UUID departmentId, UUID testId, UUID runId, UUID measurementId) {

    public QcMeasurementRecorded {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(departmentId, "departmentId");
        Objects.requireNonNull(testId, "testId");
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(measurementId, "measurementId");
    }
}
