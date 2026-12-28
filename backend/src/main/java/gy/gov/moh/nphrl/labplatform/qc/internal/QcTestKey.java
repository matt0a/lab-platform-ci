package gy.gov.moh.nphrl.labplatform.qc.internal;

import java.util.Objects;
import java.util.UUID;

/** One department's test: the unit of the QC backfill and the key of the per-test QC lock. */
public record QcTestKey(UUID departmentId, UUID testDefinitionId) {

    public QcTestKey {
        Objects.requireNonNull(departmentId, "departmentId");
        Objects.requireNonNull(testDefinitionId, "testDefinitionId");
    }
}
