package gy.gov.moh.nphrl.labplatform.accessioning;

import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Samples as result entry and the results list need them. Part of the accessioning module's public API. Every read
 * is department-filtered (and checked against the department passed in): another department's sample is "not
 * found". Call inside the caller's transaction, after the caller checked its access to the department.
 */
public interface SampleLookup {

    /** The sample with this accession number in the department; empty if none (or another department's). */
    Optional<SampleRef> findInDepartment(UUID departmentId, String accessionNo);

    /** Accession numbers of the visible samples among {@code sampleIds}, by sample id. */
    Map<UUID, String> accessionNumbers(Collection<UUID> sampleIds);

    /**
     * What result entry needs of a sample.
     *
     * @param receivedAt copied to the result (the database keeps them equal)
     * @param patientSex {@code F}, {@code M} or {@code U}; selects the reference range
     */
    record SampleRef(UUID id, UUID departmentId, String accessionNo, Instant receivedAt, String patientSex) {

        /** Leaves out the accession number (an identifier). */
        @Override
        public String toString() {
            return "SampleRef[id=" + id + ", departmentId=" + departmentId + "]";
        }
    }
}
