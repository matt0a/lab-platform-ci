package gy.gov.moh.nphrl.labplatform.qc.internal;

import java.util.UUID;

/** A run's id with its department and test: what the per-test QC lock needs before the run itself is loaded. */
public record QcRunKey(UUID runId, UUID departmentId, UUID testDefinitionId) {}
