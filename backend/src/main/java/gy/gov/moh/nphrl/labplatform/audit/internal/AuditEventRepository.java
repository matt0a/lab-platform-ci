package gy.gov.moh.nphrl.labplatform.audit.internal;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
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

    /**
     * The rows of every visible department and the rows of none (main-application plan M3.7, erratum F2): a row of a
     * department not in {@code visible} (a sealed department, or one the reader's catalog does not know) is neither
     * listed nor counted. {@code visible} is never empty (it always holds {@code DepartmentFilter.NO_DEPARTMENT}).
     * A row of no department whose actor is in {@code withheld} (a user whose login the reader is not shown: one
     * granted only in sealed departments; unit M3-U3, review 1, finding 1) is neither listed nor counted either; rows
     * with a visible department and rows with no actor are untouched by it. {@code withheld} is never empty (it always
     * holds {@code AuditEventService.NO_USER}). A third predicate covers the one kind of row of no department and no
     * actor that still points at a withheld user (unit M3-U4, review 1, privacy finding 1; decision D329, extending
     * D325): a {@code USER_SESSION} row with no actor (the session reaper's {@code SIGNED_OUT}) is left out when a
     * {@code SIGNED_IN} row of the same entity id (the same session lifetime) has an actor in {@code withheld}. It is a
     * correlated {@code NOT EXISTS} probed on {@code audit_event_entity_idx} (V5, {@code (entity_type, entity_id)}), and
     * only for rows of that one kind: every other row is decided by the predicate's first three branches. The eight
     * queries without a department filter (this one, the one below, the four keyset reads and the two counts) carry all
     * three predicates in the same text. Spring Data derives the
     * page's count from this query, so the total counts exactly the rows a reader can page through. Runs on
     * {@code audit_event_occurred_at_id_idx} (V28), the department predicate applied as a filter;
     * under a generic plan, as before M3.7, the range is read backward on {@code audit_event_occurred_at_idx} with an
     * incremental sort (M3.7's first task recorded both, and the plans of every query M3.7 changed, against the queries
     * before it).
     */
    @Query("""
            select e from AuditEvent e
             where e.occurredAt >= :from
               and e.occurredAt < :to
               and (e.departmentId is null or e.departmentId in :visible)
               and (e.departmentId is not null or e.actorId is null or e.actorId not in :withheld)
               and (e.entityType <> 'USER_SESSION' or e.actorId is not null or e.departmentId is not null
                    or not exists (select 1 from AuditEvent s
                                    where s.entityType = 'USER_SESSION' and s.entityId = e.entityId
                                      and s.action = 'SIGNED_IN' and s.actorId in :withheld))
            """)
    Page<AuditEvent> findPage(
            @Param("from") Instant from,
            @Param("to") Instant to,
            @Param("visible") Collection<UUID> visible,
            @Param("withheld") Collection<UUID> withheld,
            Pageable pageable);

    /** {@link #findPage} of one action. Runs on {@code audit_event_action_occurred_at_id_idx} (V28). */
    @Query("""
            select e from AuditEvent e
             where e.action = :action
               and e.occurredAt >= :from
               and e.occurredAt < :to
               and (e.departmentId is null or e.departmentId in :visible)
               and (e.departmentId is not null or e.actorId is null or e.actorId not in :withheld)
               and (e.entityType <> 'USER_SESSION' or e.actorId is not null or e.departmentId is not null
                    or not exists (select 1 from AuditEvent s
                                    where s.entityType = 'USER_SESSION' and s.entityId = e.entityId
                                      and s.action = 'SIGNED_IN' and s.actorId in :withheld))
            """)
    Page<AuditEvent> findPageWithAction(
            @Param("action") String action,
            @Param("from") Instant from,
            @Param("to") Instant to,
            @Param("visible") Collection<UUID> visible,
            @Param("withheld") Collection<UUID> withheld,
            Pageable pageable);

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
     * Keyset pages of the two unfiltered combinations (main-application plan M3.7, erratum F2's fallback), written out
     * as @Query methods with the visible-department predicate and the keyset condition, because the derived form F2
     * first named ("(range and department in visible) or (range and no department)", the range bound twice) is read
     * out of order under a generic plan: the step's first task found PostgreSQL 17, with plan_cache_mode =
     * force_generic_plan, reading the action combination through a BitmapOr and a full sort, and the plain one along
     * the whole index with the range only as a filter (step evidence M3.7.md, "First task"). Written out, the range is
     * bound once and stays an index condition, and the predicate is the offset pages' own text.
     *
     * Each reads the page size plus one row (pass that as the pageable's size, page 0, unsorted: the order is in the
     * query), which tells whether there are more. "After" (the next page, older rows) reads newest first; "before" (the
     * previous page, newer rows) reads oldest first, so the rows read are those nearest the cursor, and the caller turns
     * them back for display (as Spring Data's backward scroll did). The caller narrows the range to the cursor's side,
     * so PostgreSQL reads one range of the index from the cursor, at any depth.
     */

    /** {@link #findPage}'s rows after a position ({@code (at, id)}), newest first. */
    @Query("""
            select e from AuditEvent e
             where e.occurredAt >= :from
               and e.occurredAt < :to
               and (e.departmentId is null or e.departmentId in :visible)
               and (e.departmentId is not null or e.actorId is null or e.actorId not in :withheld)
               and (e.entityType <> 'USER_SESSION' or e.actorId is not null or e.departmentId is not null
                    or not exists (select 1 from AuditEvent s
                                    where s.entityType = 'USER_SESSION' and s.entityId = e.entityId
                                      and s.action = 'SIGNED_IN' and s.actorId in :withheld))
               and (e.occurredAt < :at or (e.occurredAt = :at and e.id < :id))
             order by e.occurredAt desc, e.id desc
            """)
    List<AuditEvent> findPageAfter(
            @Param("from") Instant from,
            @Param("to") Instant to,
            @Param("visible") Collection<UUID> visible,
            @Param("withheld") Collection<UUID> withheld,
            @Param("at") Instant at,
            @Param("id") UUID id,
            Pageable pageable);

    /** {@link #findPage}'s rows before a position ({@code (at, id)}), oldest first (nearest the cursor first). */
    @Query("""
            select e from AuditEvent e
             where e.occurredAt >= :from
               and e.occurredAt < :to
               and (e.departmentId is null or e.departmentId in :visible)
               and (e.departmentId is not null or e.actorId is null or e.actorId not in :withheld)
               and (e.entityType <> 'USER_SESSION' or e.actorId is not null or e.departmentId is not null
                    or not exists (select 1 from AuditEvent s
                                    where s.entityType = 'USER_SESSION' and s.entityId = e.entityId
                                      and s.action = 'SIGNED_IN' and s.actorId in :withheld))
               and (e.occurredAt > :at or (e.occurredAt = :at and e.id > :id))
             order by e.occurredAt asc, e.id asc
            """)
    List<AuditEvent> findPageBefore(
            @Param("from") Instant from,
            @Param("to") Instant to,
            @Param("visible") Collection<UUID> visible,
            @Param("withheld") Collection<UUID> withheld,
            @Param("at") Instant at,
            @Param("id") UUID id,
            Pageable pageable);

    /** {@link #findPageWithAction}'s rows after a position, newest first. */
    @Query("""
            select e from AuditEvent e
             where e.action = :action
               and e.occurredAt >= :from
               and e.occurredAt < :to
               and (e.departmentId is null or e.departmentId in :visible)
               and (e.departmentId is not null or e.actorId is null or e.actorId not in :withheld)
               and (e.entityType <> 'USER_SESSION' or e.actorId is not null or e.departmentId is not null
                    or not exists (select 1 from AuditEvent s
                                    where s.entityType = 'USER_SESSION' and s.entityId = e.entityId
                                      and s.action = 'SIGNED_IN' and s.actorId in :withheld))
               and (e.occurredAt < :at or (e.occurredAt = :at and e.id < :id))
             order by e.occurredAt desc, e.id desc
            """)
    List<AuditEvent> findPageWithActionAfter(
            @Param("action") String action,
            @Param("from") Instant from,
            @Param("to") Instant to,
            @Param("visible") Collection<UUID> visible,
            @Param("withheld") Collection<UUID> withheld,
            @Param("at") Instant at,
            @Param("id") UUID id,
            Pageable pageable);

    /** {@link #findPageWithAction}'s rows before a position, oldest first (nearest the cursor first). */
    @Query("""
            select e from AuditEvent e
             where e.action = :action
               and e.occurredAt >= :from
               and e.occurredAt < :to
               and (e.departmentId is null or e.departmentId in :visible)
               and (e.departmentId is not null or e.actorId is null or e.actorId not in :withheld)
               and (e.entityType <> 'USER_SESSION' or e.actorId is not null or e.departmentId is not null
                    or not exists (select 1 from AuditEvent s
                                    where s.entityType = 'USER_SESSION' and s.entityId = e.entityId
                                      and s.action = 'SIGNED_IN' and s.actorId in :withheld))
               and (e.occurredAt > :at or (e.occurredAt = :at and e.id > :id))
             order by e.occurredAt asc, e.id asc
            """)
    List<AuditEvent> findPageWithActionBefore(
            @Param("action") String action,
            @Param("from") Instant from,
            @Param("to") Instant to,
            @Param("visible") Collection<UUID> visible,
            @Param("withheld") Collection<UUID> withheld,
            @Param("at") Instant at,
            @Param("id") UUID id,
            Pageable pageable);

    /**
     * The count of {@link #findPage}'s rows, for a cursor page's total: the same predicate as the page, so a total
     * counts exactly the rows a reader can page through.
     */
    @Query("""
            select count(e) from AuditEvent e
             where e.occurredAt >= :from
               and e.occurredAt < :to
               and (e.departmentId is null or e.departmentId in :visible)
               and (e.departmentId is not null or e.actorId is null or e.actorId not in :withheld)
               and (e.entityType <> 'USER_SESSION' or e.actorId is not null or e.departmentId is not null
                    or not exists (select 1 from AuditEvent s
                                    where s.entityType = 'USER_SESSION' and s.entityId = e.entityId
                                      and s.action = 'SIGNED_IN' and s.actorId in :withheld))
            """)
    long countPage(
            @Param("from") Instant from,
            @Param("to") Instant to,
            @Param("visible") Collection<UUID> visible,
            @Param("withheld") Collection<UUID> withheld);

    /** The count of {@link #findPageWithAction}'s rows. */
    @Query("""
            select count(e) from AuditEvent e
             where e.action = :action
               and e.occurredAt >= :from
               and e.occurredAt < :to
               and (e.departmentId is null or e.departmentId in :visible)
               and (e.departmentId is not null or e.actorId is null or e.actorId not in :withheld)
               and (e.entityType <> 'USER_SESSION' or e.actorId is not null or e.departmentId is not null
                    or not exists (select 1 from AuditEvent s
                                    where s.entityType = 'USER_SESSION' and s.entityId = e.entityId
                                      and s.action = 'SIGNED_IN' and s.actorId in :withheld))
            """)
    long countPageWithAction(
            @Param("action") String action,
            @Param("from") Instant from,
            @Param("to") Instant to,
            @Param("visible") Collection<UUID> visible,
            @Param("withheld") Collection<UUID> withheld);

    /*
     * Keyset pages of one department (M1.12), unchanged by M3.7: derived queries, because Spring Data's scrolling API
     * (a Window with a KeysetScrollPosition) is not supported on string-based @Query methods. Spring Data adds the
     * keyset predicate for the position, orders by the given sort (occurred_at desc, id desc) and reads limit + 1 rows
     * to tell whether there are more. Each count is the matching offset page's count query, for the totals of a cursor
     * page.
     */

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

    long countByDepartmentIdAndOccurredAtGreaterThanEqualAndOccurredAtLessThan(
            UUID departmentId, Instant from, Instant to);

    long countByDepartmentIdAndActionAndOccurredAtGreaterThanEqualAndOccurredAtLessThan(
            UUID departmentId, String action, Instant from, Instant to);

    long count();
}
