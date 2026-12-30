package gy.gov.moh.nphrl.labplatform.qc;

import java.util.Objects;
import java.util.UUID;

/**
 * The closed review of a QC run was opened again because the run gained a new reject rule (plan S2.3a, S2.3b). The
 * earlier corrective action stays in the history. Carries ids only.
 *
 * @param eventId UUIDv7 of this event (audit deduplication)
 * @param runId the QC run
 * @param origin whether a newly entered reading or stored history led to this finding
 */
public record QcRunReopened(UUID eventId, UUID departmentId, UUID runId, QcEventOrigin origin) {

    public QcRunReopened {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(departmentId, "departmentId");
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(origin, "origin");
    }
}
