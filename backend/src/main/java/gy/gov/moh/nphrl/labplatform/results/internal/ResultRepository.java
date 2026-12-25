package gy.gov.moh.nphrl.labplatform.results.internal;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Results. The list query runs on the index {@code result_department_received_at_idx}, and its keyset pages (M1.10,
 * {@code findBy} with a scroll position) on {@code result_department_received_at_id_idx} (V34). Department-scoped by the
 * Hibernate department filter from S1.6 in addition to the explicit department parameter. Specifications (the
 * filtered results list) are criteria queries, so the department filter applies to them too.
 */
public interface ResultRepository extends JpaRepository<Result, UUID>, JpaSpecificationExecutor<Result> {

    /**
     * One department's results received in {@code [from, to)}, paged and sorted as requested (results list).
     */
    @Query("""
            select r from Result r
             where r.departmentId = :departmentId and r.receivedAt >= :from and r.receivedAt < :to
            """)
    Page<Result> findByDepartmentReceivedBetween(
            @Param("departmentId") UUID departmentId,
            @Param("from") Instant from,
            @Param("to") Instant to,
            Pageable pageable);

    /**
     * The live results of test {@code testDefinitionId} for the samples {@code sampleIds} in the department, in one
     * statement, as projections (main-application plan S5.8: a file's classification; never managed entities). The
     * department filter applies as well as the explicit department.
     */
    @Query("""
            select new gy.gov.moh.nphrl.labplatform.results.internal.LiveResult(
                       r.id, r.sampleId, r.version, r.attributes, r.releasedAt)
              from Result r
             where r.departmentId = :departmentId and r.testDefinitionId = :testDefinitionId
               and r.sampleId in :sampleIds
            """)
    List<LiveResult> findLive(
            @Param("departmentId") UUID departmentId,
            @Param("testDefinitionId") UUID testDefinitionId,
            @Param("sampleIds") Collection<UUID> sampleIds);

    /** True if the sample already has a result for the test (one result per test per sample, D8). */
    boolean existsBySampleIdAndTestDefinitionId(UUID sampleId, UUID testDefinitionId);
}
