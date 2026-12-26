package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.OperationKind;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * Operations through JPA (department-filtered, writes checked by the write guard). Row locks are taken with SQL by
 * {@link OperationStore}. A plain {@link Repository}: no delete.
 */
interface OperationRecordRepository extends Repository<OperationRecord, UUID> {

    Optional<OperationRecord> findById(UUID id);

    OperationRecord saveAndFlush(OperationRecord operation);

    /**
     * True if {@code userId} has an unresolved operation of this department and kind: ISSUED, or resolved but not
     * acknowledged (an ISSUED operation is never acknowledged, so both are "not acknowledged").
     */
    @Query("""
            select count(o) > 0 from OperationRecord o
             where o.userId = :userId and o.departmentId = :departmentId and o.kind = :kind
               and o.acknowledgedAt is null
            """)
    boolean existsUnresolved(
            @Param("userId") UUID userId, @Param("departmentId") UUID departmentId, @Param("kind") OperationKind kind);

    /** The user's unresolved operations of one department, oldest first (no age cutoff). */
    @Query("""
            select o from OperationRecord o
             where o.userId = :userId and o.departmentId = :departmentId and o.acknowledgedAt is null
             order by o.issuedAt, o.id
            """)
    List<OperationRecord> findUnresolved(@Param("userId") UUID userId, @Param("departmentId") UUID departmentId);

    /**
     * The later saves of {@code operation} (main-application plan M1.6a): the COMPLETED operations of its own user,
     * department and kind (all three taken from the operation) issued at or after it, the operation itself excluded,
     * ordered by issue time then id, at most {@code max} rows read.
     */
    default List<OperationRecord> findLaterCompleted(OperationRecord operation, int max) {
        return findInStatusIssuedSince(
                operation.getUserId(),
                operation.getDepartmentId(),
                operation.getKind(),
                OperationRecord.Status.COMPLETED,
                operation.getIssuedAt(),
                operation.getId(),
                PageRequest.of(0, max));
    }

    /**
     * The user's ABANDONED operations of one department and kind whose {@code resolved_at} is at or after
     * {@code resolvedSince}, acknowledged or not, ordered by issue time then id, at most {@code max} rows read
     * (main-application plan M1.6a).
     */
    default List<OperationRecord> findRecentlyAbandoned(
            UUID userId, UUID departmentId, OperationKind kind, Instant resolvedSince, int max) {
        return findInStatusResolvedSince(
                userId, departmentId, kind, OperationRecord.Status.ABANDONED, resolvedSince, PageRequest.of(0, max));
    }

    /** {@link #findLaterCompleted}'s query (department-filtered JPQL); the status is a parameter, never a literal. */
    @Query("""
            select o from OperationRecord o
             where o.userId = :userId and o.departmentId = :departmentId and o.kind = :kind
               and o.status = :status and o.issuedAt >= :issuedSince and o.id <> :excludedId
             order by o.issuedAt, o.id
            """)
    List<OperationRecord> findInStatusIssuedSince(
            @Param("userId") UUID userId,
            @Param("departmentId") UUID departmentId,
            @Param("kind") OperationKind kind,
            @Param("status") OperationRecord.Status status,
            @Param("issuedSince") Instant issuedSince,
            @Param("excludedId") UUID excludedId,
            Pageable page);

    /** {@link #findRecentlyAbandoned}'s query (department-filtered JPQL); the status is a parameter. */
    @Query("""
            select o from OperationRecord o
             where o.userId = :userId and o.departmentId = :departmentId and o.kind = :kind
               and o.status = :status and o.resolvedAt >= :resolvedSince
             order by o.issuedAt, o.id
            """)
    List<OperationRecord> findInStatusResolvedSince(
            @Param("userId") UUID userId,
            @Param("departmentId") UUID departmentId,
            @Param("kind") OperationKind kind,
            @Param("status") OperationRecord.Status status,
            @Param("resolvedSince") Instant resolvedSince,
            Pageable page);
}
