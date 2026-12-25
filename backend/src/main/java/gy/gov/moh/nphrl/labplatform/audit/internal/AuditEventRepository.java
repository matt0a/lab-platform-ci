package gy.gov.moh.nphrl.labplatform.audit.internal;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Sort;
import org.springframework.data.domain.Window;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * The audit log: insert and read only. Deliberately a plain {@link Repository} declaring just these methods, not
 * a {@code JpaRepository}, so no delete, delete-all or batch update path exists in code (append-only, plan §2.2).
 *
 * <p>Not department-filtered: callers that read must first require {@code AUDIT_READ} through an all-departments
 * grant, {@code AccessContext.requireGlobalPermission(AUDIT_READ)} (D55, S3b.1: department-independent, not narrowed
 * by restricted departments; a department grant never gives it). Enforced by {@link AuditEventService}, the only
 * production reader (allow-listed in {@code DataAccessArchitectureTest}).
 */
public interface AuditEventRepository extends Repository<AuditEvent, UUID> {

    /** Inserts a new audit record (the entity is immutable, so saving an existing one never updates it). */
    AuditEvent save(AuditEvent event);

    /** {@link #save} followed by a flush, so constraint violations surface immediately. */
    AuditEvent saveAndFlush(AuditEvent event);

    Optional<AuditEvent> findById(UUID id);

    Optional<AuditEvent> findByEventId(UUID eventId);

    /** The audit log, newest first (paged). */
    Page<AuditEvent> findAllByOrderByOccurredAtDesc(Pageable pageable);

    /*
     * The audit log page (S3.5). One query per filter combination instead of "(:action is null or ...)", so each
     * prepared statement keeps one plan on its own index whichever filters other requests use. The time range
     * [from, to) is always given (PostgreSQL cannot type a null timestamp parameter in "? is null"; the service passes
     * open bounds). Sorted as the pageable says: occurred_at desc, id desc. Plans measured in S3.5 (V28).
     */

    /** Every department's rows and the rows of none. Runs on {@code audit_event_occurred_at_id_idx} (V28). */
    @Query("""
            select e from AuditEvent e
             where e.occurredAt >= :from
               and e.occurredAt < :to
            """)
    Page<AuditEvent> findPage(@Param("from") Instant from, @Param("to") Instant to, Pageable pageable);

    /** {@link #findPage} of one action. Runs on {@code audit_event_action_occurred_at_id_idx} (V28). */
    @Query("""
            select e from AuditEvent e
             where e.action = :action
               and e.occurredAt >= :from
               and e.occurredAt < :to
            """)
    Page<AuditEvent> findPageWithAction(
            @Param("action") String action, @Param("from") Instant from, @Param("to") Instant to, Pageable pageable);

    /** The rows of one department. Runs on {@code audit_event_department_occurred_at_idx} (V5). */
    @Query("""
            select e from AuditEvent e
             where e.departmentId = :departmentId
               and e.occurredAt >= :from
               and e.occurredAt < :to
            """)
    Page<AuditEvent> findPageInDepartment(
            @Param("departmentId") UUID departmentId,
            @Param("from") Instant from,
            @Param("to") Instant to,
            Pageable pageable);

    /** The rows of one department and one action. */
    @Query("""
            select e from AuditEvent e
             where e.departmentId = :departmentId
               and e.action = :action
               and e.occurredAt >= :from
               and e.occurredAt < :to
            """)
    Page<AuditEvent> findPageInDepartmentWithAction(
            @Param("departmentId") UUID departmentId,
            @Param("action") String action,
            @Param("from") Instant from,
            @Param("to") Instant to,
            Pageable pageable);

    /*
     * Keyset pages of the audit log (M1.12): the same four filter combinations as the offset pages above, as derived
     * queries, because Spring Data's scrolling API (a Window with a KeysetScrollPosition) is not supported on
     * string-based @Query methods. Spring Data adds the keyset predicate for the position, orders by the given sort
     * (occurred_at desc, id desc) and reads limit + 1 rows to tell whether there are more. Each count is the matching
     * offset page's count query, for the totals of a cursor page.
     */

    /** {@link #findPage} after or before a position. */
    Window<AuditEvent> findByOccurredAtGreaterThanEqualAndOccurredAtLessThan(
            Instant from, Instant to, ScrollPosition position, Sort sort, Limit limit);

    /** {@link #findPageWithAction} after or before a position. */
    Window<AuditEvent> findByActionAndOccurredAtGreaterThanEqualAndOccurredAtLessThan(
            String action, Instant from, Instant to, ScrollPosition position, Sort sort, Limit limit);

    /** {@link #findPageInDepartment} after or before a position. */
    Window<AuditEvent> findByDepartmentIdAndOccurredAtGreaterThanEqualAndOccurredAtLessThan(
            UUID departmentId, Instant from, Instant to, ScrollPosition position, Sort sort, Limit limit);

    /** {@link #findPageInDepartmentWithAction} after or before a position. */
    Window<AuditEvent> findByDepartmentIdAndActionAndOccurredAtGreaterThanEqualAndOccurredAtLessThan(
            UUID departmentId,
            String action,
            Instant from,
            Instant to,
            ScrollPosition position,
            Sort sort,
            Limit limit);

    long countByOccurredAtGreaterThanEqualAndOccurredAtLessThan(Instant from, Instant to);

    long countByActionAndOccurredAtGreaterThanEqualAndOccurredAtLessThan(String action, Instant from, Instant to);

    long countByDepartmentIdAndOccurredAtGreaterThanEqualAndOccurredAtLessThan(
            UUID departmentId, Instant from, Instant to);

    long countByDepartmentIdAndActionAndOccurredAtGreaterThanEqualAndOccurredAtLessThan(
            UUID departmentId, String action, Instant from, Instant to);

    long count();
}
