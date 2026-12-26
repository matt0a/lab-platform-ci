package gy.gov.moh.nphrl.labplatform.jobs.internal;

import gy.gov.moh.nphrl.labplatform.jobs.JobQueue;
import java.util.Optional;
import java.util.UUID;

/**
 * Test-only fixture for {@code PortabilityArchitectureTest} (plan M2.4): a type inside {@code jobs.internal}, public
 * only so that a planted violation in another package can depend on it, and a {@link JobQueue} implementation in the
 * right package (the compliant case of the adapter rule). Never a bean (no stereotype annotation), never called.
 */
public final class PlantedJobsInternal implements JobQueue {

    @Override
    public Optional<UUID> enqueue(UUID departmentId, String kind, Record payload, String dedupeKey) {
        throw new UnsupportedOperationException("architecture fixture, never called");
    }
}
