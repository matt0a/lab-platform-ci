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

    /**
     * The sample with this accession number in the department; empty if none (or another department's).
     *
     * <p><b>Not a permission check.</b> It only asks whether the caller can see the department at all (any permission
     * there, a Viewer's {@code DASHBOARD_READ} included), so on its own it would tell a Viewer whether a sample exists.
     * Every caller must first require the permission its own path needs in {@code departmentId}: {@code RESULT_ENTER}
     * for result entry (today's only caller, {@code ResultService.enterOnce}, after {@code enteringDepartment}), or
     * {@code RESULT_READ} for a read (unit M3-U2's privacy review).
     */
    Optional<SampleRef> findInDepartment(UUID departmentId, String accessionNo);

    /**
     * The samples of the department among {@code accessionNumbers}, by accession number, read in <b>one</b> statement
     * (main-application plan S5.7: a file's samples, at most {@link #MAX_BULK_NUMBERS}). A number that is not well
     * formed, names no sample, or names another department's sample is simply absent: the caller cannot tell those
     * apart. Empty when the current scope cannot see the department. Read-only; joins the caller's transaction.
     *
     * <p><b>Not a permission check</b>, as {@link #findInDepartment}: every caller first requires the permission its
     * own path needs in {@code departmentId} ({@code IMPORT_LOAD} for a file's load, plan section 5c).
     *
     * @throws IllegalArgumentException for more than {@link #MAX_BULK_NUMBERS} numbers
     */
    Map<String, SampleRef> findAllInDepartment(UUID departmentId, Collection<String> accessionNumbers);

    /** The most numbers {@link #findAllInDepartment} takes at once: the hard bound of a file's data rows. */
    int MAX_BULK_NUMBERS = 20_000;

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
