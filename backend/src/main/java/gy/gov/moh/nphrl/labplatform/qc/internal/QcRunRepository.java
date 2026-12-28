package gy.gov.moh.nphrl.labplatform.qc.internal;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * QC runs. Department-scoped by the Hibernate department filter from S1.6; the runs list of S2.6a adds the department
 * condition to its specification as well.
 */
public interface QcRunRepository extends JpaRepository<QcRun, UUID>, JpaSpecificationExecutor<QcRun> {

    /** Every run of one department and test (the QC evaluation recomputes their statuses). */
    List<QcRun> findByDepartmentIdAndTestDefinitionId(UUID departmentId, UUID testDefinitionId);

    /**
     * The department and test of a visible run, as plain values: the run is not loaded into the persistence context,
     * so the QC evaluation can take the per-test lock first and only then load the run (never a copy read before the
     * lock). Empty for an unknown run and for a run of a department the scope cannot see (department filter). Not a
     * permission check: a Viewer sees the department, so a caller that answers a client requires {@code QC_READ} or
     * its own write permission in the run's department before it says anything else (as
     * {@code QcEntryService.enteringRun} does; adversarial review of unit M3-U2).
     */
    @Query("select new gy.gov.moh.nphrl.labplatform.qc.internal.QcRunKey(r.id, r.departmentId, r.testDefinitionId)"
            + " from QcRun r where r.id = :id")
    Optional<QcRunKey> findKeyById(@Param("id") UUID id);

    /**
     * When a visible run was performed, as a plain value (like {@link #findKeyById}, without loading the run before
     * the per-test lock). {@code run_at} never changes.
     */
    @Query("select r.runAt from QcRun r where r.id = :id")
    Optional<Instant> findRunAtById(@Param("id") UUID id);
}
