package gy.gov.moh.nphrl.labplatform.qc.internal;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Checkpoints of the QC backfill. Department-scoped by the Hibernate department filter from S1.6. */
public interface QcBackfillProgressRepository extends JpaRepository<QcBackfillProgress, UUID> {

    /**
     * The visible tests with at least one reading and no checkpoint at post-evaluation version {@code version} or
     * above, in a fixed order (S2.6b review, round 3: a checkpoint from before a hook of a higher version existed makes
     * the test pending again). A test without readings is never pending.
     */
    @Query("select distinct new gy.gov.moh.nphrl.labplatform.qc.internal.QcTestKey(m.departmentId, m.testDefinitionId)"
            + " from QcMeasurement m"
            + " where not exists (select 1 from QcBackfillProgress p where p.testDefinitionId = m.testDefinitionId"
            + " and p.postEvaluationVersion >= :version)"
            + " order by m.departmentId, m.testDefinitionId")
    List<QcTestKey> findPendingTests(@Param("version") int version);

    /**
     * Whether the test has its checkpoint at post-evaluation version {@code version} or above (the snapshot guard, S2.6b
     * review round 3).
     */
    boolean existsByTestDefinitionIdAndPostEvaluationVersionGreaterThanEqual(UUID testDefinitionId, int version);

    /**
     * Whether some test of the department has readings but no checkpoint at post-evaluation version {@code version} or
     * above (the snapshot guard of an unfiltered read).
     */
    @Query("select case when count(m) > 0 then true else false end from QcMeasurement m"
            + " where m.departmentId = :department"
            + " and not exists (select 1 from QcBackfillProgress p where p.testDefinitionId = m.testDefinitionId"
            + " and p.postEvaluationVersion >= :version)")
    boolean existsTestWithoutPostEvaluation(@Param("department") UUID departmentId, @Param("version") int version);

    /** The visible tests that have control lots. */
    @Query("select distinct new gy.gov.moh.nphrl.labplatform.qc.internal.QcTestKey(l.departmentId, l.testDefinitionId)"
            + " from QcLot l order by l.departmentId, l.testDefinitionId")
    List<QcTestKey> findTestsWithLots();
}
