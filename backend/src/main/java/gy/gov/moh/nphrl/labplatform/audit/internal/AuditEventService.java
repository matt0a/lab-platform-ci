package gy.gov.moh.nphrl.labplatform.audit.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.identity.UserLogins;
import gy.gov.moh.nphrl.labplatform.shared.KeysetCursor;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Sort;
import org.springframework.data.domain.Window;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The audit log page (plan S3.5, D55): the only production reader of {@code audit_event} (allow-listed in
 * {@code DataAccessArchitectureTest}).
 *
 * <p><b>Who.</b> Holders of {@code AUDIT_READ} through an all-departments grant (today the Admin, the Director and,
 * from main-application plan M3.4b, the quality assurance role; the reader is decided by the permission, never by
 * the role, so every role that holds it reads the same page),
 * checked first with {@code AccessContext.requireGlobalPermission}: a department grant never gives it, and it is not
 * narrowed by restricted departments, so holders read every unsealed department's rows, Microbiology and other
 * restricted departments included, and the rows that belong to no department. The audit table has no department
 * filter, by design (S1.6). Every holder sees the same departments: decision D324 replaces the part of D321 that gave
 * quality assurance staff the Admin role, and the quality assurance role (M3.4b; {@code AUDIT_READ} and
 * {@code USER_ADMIN} only, through an all-departments grant) reads this page as the Admin and the Director do; a
 * reading ever narrowed per department would change {@link #visibleDepartments}'s input, not the queries.
 *
 * <p><b>What.</b> Metadata only: time, the actor's role login, action, entity type and department. The {@code diff},
 * entity ids and event ids are never returned, so no value, patient code or accession number can reach the page. A
 * cursor ({@code nextCursor}, {@code previousCursor}) carries the audit row's own id: a key generated for the audit row
 * (a UUIDv7, random apart from its time), not the entity id or the event id, and accepted by no endpoint (M1-U5 privacy
 * review, note 1).
 *
 * <p><b>Sealed departments</b> (main-application plan M3.7, erratum F2; an exception to D55 that decision row 15 must
 * confirm before any department is sealed). For every reader, the Admin, the Director and the quality assurance role
 * alike, the page names only the departments the reader's catalog knows and that are not sealed (in the catalog and in
 * the table): a sealed department, or one the catalog does not know yet (counted as sealed), is not offered for the
 * filter, its code is refused like a code that does not exist (400), and its rows are neither listed nor counted.
 * Without a department filter the queries themselves carry
 * {@code (department_id IS NULL OR department_id IN (:visible))}, the count in the same query, so a total counts
 * exactly the rows a reader can page through and a cursor is made only from a returned, visible row. Rows of no
 * department stay listed, except those whose actor's login the reader is not shown (unit M3-U3, review 1, finding 1): such a row (a sealed department's staff member's refused accession lookup, from M3.10
 * their sign-ins) would tell every reader that a sealed department exists and when its staff work, so it is neither
 * listed nor counted, by a second predicate in the same eight queries,
 * {@code (department_id IS NOT NULL OR actor_id IS NULL OR actor_id NOT IN (:withheld))}, with {@code :withheld} read
 * once per request from {@link UserLogins#withheldUsers}. The reaper's end of such a user's session (a
 * {@code SIGNED_OUT} row with no department and no actor, a system event) would tell the same through its time, so it is
 * left out and not counted too (unit M3-U4, review 1, privacy finding 1; decision D329, a technical choice extending
 * D325, for the Director to confirm with decision row 15): a third predicate in the same eight queries leaves out a
 * {@code USER_SESSION} row with no actor when a {@code SIGNED_IN} row of the same entity id (the same lifetime; both rows
 * are kept for the same time) has an actor in {@code :withheld}. A reaped end of a user who is not withheld stays listed,
 * as {@code SYSTEM}. These rows stay in the table but have no reader in the application until decision row 15 names one
 * (register item 138); meanwhile decision D318's ground that each timed look-up attempt writes an audit entry does not
 * hold for staff granted only in a sealed department, since nobody can read those entries here. An actor whose login
 * {@link UserLogins} leaves out, on a row
 * that is still listed (one with a visible department, for example written before the user's grants moved to a sealed
 * department), is shown as {@code WITHHELD} (M3.7a), with no login and never by id.
 */
@Service
class AuditEventService {

    /** Newest first, ties by id (largest first), so paging is stable. */
    private static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("occurredAt"), Sort.Order.desc("id"));

    /**
     * The bounds used when {@code from} or {@code to} is not given: far outside any time the application can record
     * (rows are written with the server clock), and outside the accepted filter days (2000 to 2999), so an open bound
     * never hides a row.
     */
    static final Instant OPEN_FROM = Instant.parse("1900-01-01T00:00:00Z");

    static final Instant OPEN_TO = Instant.parse("9999-01-01T00:00:00Z");

    private final AuditEventRepository events;
    private final DepartmentDirectory departments;
    private final UserLogins logins;

    AuditEventService(AuditEventRepository events, DepartmentDirectory departments, UserLogins logins) {
        this.events = events;
        this.departments = departments;
        this.logins = logins;
    }

    /**
     * One page of the audit log, newest first ({@link AuditEventQuery#PAGE_SIZE} per page): the first page, or (M1.12)
     * the page after or before a cursor. A cursor is only a position: the permission check, the filters and the days
     * apply on every page exactly as on the first. The removed page number (M1.19) is refused, after the permission
     * check, as every other invalid parameter is.
     *
     * @throws org.springframework.security.access.AccessDeniedException without a global {@code AUDIT_READ}
     * @throws org.springframework.web.ErrorResponseException 400 for invalid parameters (after the permission check)
     */
    @Transactional(readOnly = true)
    public AuditEventPageResponse list(
            String department, String action, String from, String to, String page, String cursor) {
        AccessContext access = AccessContextHolder.require();
        access.requireGlobalPermission(Permission.AUDIT_READ);
        // M3.7 (erratum F2): only departments the reader's catalog knows and that are not sealed, in the catalog and in
        // the table alike, are named, offered or listed; the rest is unknown to the page (its code a 400).
        Set<UUID> catalogUnsealed = access.catalogDepartmentsNotSealed();
        List<DepartmentDirectory.Department> all = departments.findAll().stream()
                .filter(each -> !each.sealed() && catalogUnsealed.contains(each.id()))
                .toList();
        Map<String, UUID> byCode = new HashMap<>();
        Map<UUID, AuditEventResponse.Department> byId = new HashMap<>();
        for (DepartmentDirectory.Department each : all) {
            byCode.put(each.code(), each.id());
            byId.put(each.id(), new AuditEventResponse.Department(each.code(), each.name()));
        }
        AuditEventQuery query = AuditEventQuery.parse(department, action, from, to, page, cursor, byCode);
        // Unit M3-U3, review 1, finding 1: the users whose login this reader is not shown, read once per request and
        // bound to every query without a department filter, so their rows of no department are neither listed nor
        // counted (a row of no department carrying such a user would otherwise say a sealed department has staff).
        Filter filter = new Filter(
                query.departmentId(),
                query.action() == null ? null : query.action().name(),
                query.from() == null ? OPEN_FROM : query.from(),
                query.to() == null ? OPEN_TO : query.to(),
                visibleDepartments(byId.keySet()),
                query.departmentId() == null ? withheldActors(logins.withheldUsers()) : Set.of(NO_USER));

        List<AuditEvent> rows;
        long totalItems;
        String nextCursor;
        String previousCursor;
        if (query.cursor() == null) {
            // The first page (M1.19: there are no page numbers): the newest rows, nothing before them.
            Page<AuditEvent> found = filterPage(filter, PageRequest.of(0, AuditEventQuery.PAGE_SIZE, NEWEST_FIRST));
            rows = found.getContent();
            totalItems = found.getTotalElements();
            nextCursor = !rows.isEmpty() && found.hasNext() ? text(afterRow(rows.getLast())) : null;
            previousCursor = null;
        } else {
            Rows read = scroll(filter, query.cursor(), AuditEventQuery.PAGE_SIZE);
            rows = read.rows();
            totalItems = count(filter);
            if (rows.isEmpty()) {
                nextCursor = null;
                previousCursor = null;
            } else if (query.cursor().direction() == KeysetCursor.Direction.AFTER) {
                // more is "more rows in the reading direction" (limit + 1 rows are read).
                nextCursor = read.more() ? text(afterRow(rows.getLast())) : null;
                previousCursor = anyBeyond(filter, beforeRow(rows.getFirst()));
            } else {
                previousCursor = read.more() ? text(beforeRow(rows.getFirst())) : null;
                nextCursor = anyBeyond(filter, afterRow(rows.getLast()));
            }
        }

        Set<UUID> actorIds = rows.stream()
                .map(AuditEvent::getActorId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<UUID, String> actors = logins.loginsOf(actorIds);
        List<AuditEventResponse> items = rows.stream()
                .map(event -> {
                    // M3.7a: who acted in one of three kinds. A login UserLogins leaves out (a user granted only in
                    // sealed departments, M3.7) is WITHHELD: no login and no id, never shown as a system action.
                    AuditEventResponse.Actor actor = AuditEventResponse.actorOf(
                            event.getActorId() != null,
                            event.getActorId() == null ? null : actors.get(event.getActorId()));
                    return new AuditEventResponse(
                            event.getOccurredAt(),
                            actor.login(),
                            actor.kind(),
                            event.getAction(),
                            event.getEntityType(),
                            event.getDepartmentId() == null ? null : department(byId, event.getDepartmentId()));
                })
                .toList();
        return new AuditEventPageResponse(
                items,
                AuditEventQuery.PAGE_SIZE,
                totalItems,
                all.stream().map(each -> byId.get(each.id())).toList(),
                nextCursor,
                previousCursor);
    }

    /**
     * The validated filters with both time bounds set (open bounds as {@link #OPEN_FROM} and {@link #OPEN_TO}). Each
     * read below runs the repository query of their combination: one query per combination, so each keeps its own plan
     * and index (S3.5).
     *
     * @param departmentId null for every visible department and the rows of none
     * @param action null for every action
     * @param visible the departments whose rows may be listed when no department is asked for ({@link
     *     #visibleDepartments}); never empty
     * @param withheld the users whose rows of no department are left out when no department is asked for ({@link
     *     #withheldActors}); never empty
     */
    private record Filter(
            UUID departmentId, String action, Instant from, Instant to, Set<UUID> visible, Set<UUID> withheld) {

        Filter within(Instant narrowedFrom, Instant narrowedTo) {
            return new Filter(departmentId, action, narrowedFrom, narrowedTo, visible, withheld);
        }
    }

    /**
     * An id no user has (users get random UUIDv7 ids), so the withheld set is never empty and no query binds an empty
     * {@code NOT IN ()}.
     */
    static final UUID NO_USER = new UUID(0L, 0L);

    /**
     * The users whose rows of no department the page leaves out (unit M3-U3, review 1, finding 1): {@code withheld}, the
     * users whose login the reader is not shown ({@link UserLogins#withheldUsers}), plus {@link #NO_USER}, so the set is
     * never empty. Rows with no actor (system actions) are kept by their own branch ({@code actor_id IS NULL}), except
     * the reaper's end of a withheld user's session, which the third predicate finds through the session's
     * {@code SIGNED_IN} row (decision D329).
     */
    static Set<UUID> withheldActors(Set<UUID> withheld) {
        Set<UUID> actors = new HashSet<>(withheld);
        actors.add(NO_USER);
        return Set.copyOf(actors);
    }

    /**
     * The departments whose rows the page may list (main-application plan M3.7, erratum F2): {@code listed}, the
     * departments the reader's catalog knows and that are not sealed, plus {@link DepartmentFilter#NO_DEPARTMENT}, so
     * the set is never empty and no query binds an empty {@code IN ()} (an id no department has, so it matches nothing).
     * Rows of no department are listed by their own branch ({@code department_id IS NULL}).
     */
    static Set<UUID> visibleDepartments(Set<UUID> listed) {
        Set<UUID> visible = new HashSet<>(listed);
        visible.add(DepartmentFilter.NO_DEPARTMENT);
        return Set.copyOf(visible);
    }

    private Page<AuditEvent> filterPage(Filter filter, PageRequest request) {
        if (filter.departmentId() == null) {
            return filter.action() == null
                    ? events.findPage(filter.from(), filter.to(), filter.visible(), filter.withheld(), request)
                    : events.findPageWithAction(
                            filter.action(), filter.from(), filter.to(), filter.visible(), filter.withheld(), request);
        }
        return filter.action() == null
                ? events.findPageInDepartment(filter.departmentId(), filter.from(), filter.to(), request)
                : events.findPageInDepartmentWithAction(
                        filter.departmentId(), filter.action(), filter.from(), filter.to(), request);
    }

    private long count(Filter filter) {
        if (filter.departmentId() == null) {
            return filter.action() == null
                    ? events.countPage(filter.from(), filter.to(), filter.visible(), filter.withheld())
                    : events.countPageWithAction(
                            filter.action(), filter.from(), filter.to(), filter.visible(), filter.withheld());
        }
        return filter.action() == null
                ? events.countByDepartmentIdAndOccurredAtGreaterThanEqualAndOccurredAtLessThan(
                        filter.departmentId(), filter.from(), filter.to())
                : events.countByDepartmentIdAndActionAndOccurredAtGreaterThanEqualAndOccurredAtLessThan(
                        filter.departmentId(), filter.action(), filter.from(), filter.to());
    }

    /**
     * At most {@code limit} rows of a keyset read, in the list's order (newest first).
     *
     * @param more true if at least one more row lies beyond them in the reading direction
     */
    private record Rows(List<AuditEvent> rows, boolean more) {

        boolean isEmpty() {
            return rows.isEmpty();
        }
    }

    /**
     * Keyset paging (plan M1.12, as M1.10 for results): at most {@code limit} rows of {@code filter} after or before the
     * cursor's {@code (occurredAt, id)} in the list's order (time, then id, newest first), returned in that order. The
     * keyset predicate is {@code occurredAt < t or (occurredAt = t and id < id)} for "after", mirrored for "before";
     * {@code limit + 1} rows are read to tell whether there are more, and "before" reads in the reverse order and turns
     * the rows back. For one department this is Spring Data's scrolling API on the derived queries; without a department
     * (main-application plan M3.7, erratum F2's fallback) it is the repository's written-out queries, which carry the
     * visible departments ({@link AuditEventRepository#findPageAfter} and the three like it). The cursor is only a
     * position: the filters and days apply as on any page, and the caller holds a global {@code AUDIT_READ}, checked
     * before this runs.
     *
     * <p>The time range is narrowed to the cursor's side, which changes no row (the keyset predicate implies it) but
     * lets PostgreSQL read one range of the V28 index (or the V5 department index) from the cursor, at any depth:
     * "after" keeps the rows at or before the cursor's time, as {@code occurredAt < t'} with {@code t'} the next
     * microsecond after {@code t} ({@code timestamptz} holds microseconds, so no row lies between); "before" keeps the
     * rows at or after it, as {@code occurredAt >= t}.
     *
     * <p>A cursor's time is read at the database's precision ({@link KeysetCursor#atMicroseconds}): truncated once to
     * the microsecond, and that one instant {@code t} is both the keyset key and the bound, in both directions (M1-U5
     * review, finding 1: a forged time with nanoseconds was rounded by the JDBC driver as a key but truncated as a
     * bound, so the two disagreed at the boundary).
     */
    private Rows scroll(Filter filter, KeysetCursor cursor, int limit) {
        boolean forward = cursor.direction() == KeysetCursor.Direction.AFTER;
        Instant at = cursor.atMicroseconds();
        Filter side;
        if (forward) {
            Instant nextMicrosecond = at.plus(1, ChronoUnit.MICROS);
            side = filter.within(filter.from(), nextMicrosecond.isBefore(filter.to()) ? nextMicrosecond : filter.to());
        } else {
            side = filter.within(at.isAfter(filter.from()) ? at : filter.from(), filter.to());
        }
        if (side.departmentId() == null) {
            return visibleRows(side, forward, at, cursor.id(), limit);
        }
        Map<String, Object> keys = Map.of("occurredAt", at, "id", cursor.id());
        ScrollPosition position = forward ? ScrollPosition.forward(keys) : ScrollPosition.backward(keys);
        Limit max = Limit.of(limit);
        Window<AuditEvent> window = side.action() == null
                ? events.findByDepartmentIdAndOccurredAtGreaterThanEqualAndOccurredAtLessThan(
                        side.departmentId(), side.from(), side.to(), position, NEWEST_FIRST, max)
                : events.findByDepartmentIdAndActionAndOccurredAtGreaterThanEqualAndOccurredAtLessThan(
                        side.departmentId(), side.action(), side.from(), side.to(), position, NEWEST_FIRST, max);
        // Window.hasNext() is "more rows in the reading direction" (Spring Data reads limit + 1).
        return new Rows(window.getContent(), window.hasNext());
    }

    /**
     * The keyset read without a department (M3.7, erratum F2's fallback): {@code limit + 1} rows of the visible
     * departments and of no department, nearest the cursor first; the extra row only says there are more and is
     * dropped; a "before" read is turned back to the list's order.
     */
    private Rows visibleRows(Filter side, boolean forward, Instant at, UUID id, int limit) {
        PageRequest firstRows = PageRequest.of(0, limit + 1);
        List<AuditEvent> nearestFirst;
        if (forward) {
            nearestFirst = side.action() == null
                    ? events.findPageAfter(side.from(), side.to(), side.visible(), side.withheld(), at, id, firstRows)
                    : events.findPageWithActionAfter(
                            side.action(), side.from(), side.to(), side.visible(), side.withheld(), at, id, firstRows);
        } else {
            nearestFirst = side.action() == null
                    ? events.findPageBefore(side.from(), side.to(), side.visible(), side.withheld(), at, id, firstRows)
                    : events.findPageWithActionBefore(
                            side.action(), side.from(), side.to(), side.visible(), side.withheld(), at, id, firstRows);
        }
        boolean more = nearestFirst.size() > limit;
        List<AuditEvent> page = nearestFirst.subList(0, Math.min(limit, nearestFirst.size()));
        return new Rows(List.copyOf(forward ? page : page.reversed()), more);
    }

    /**
     * {@code cursor}'s text if at least one row of {@code filter} lies beyond it in its direction, else null; null also
     * for no cursor.
     */
    private String anyBeyond(Filter filter, KeysetCursor cursor) {
        if (cursor == null) {
            return null;
        }
        return scroll(filter, cursor, 1).isEmpty() ? null : cursor.encode();
    }

    /**
     * The position after {@code event}: the next page starts with the row that follows it. Null for a row outside the
     * years a cursor holds; no such row is ever listed (the list's open bounds are {@link #OPEN_FROM} and
     * {@link #OPEN_TO}, and rows are written with the server clock), so this only keeps the list from failing.
     */
    private static KeysetCursor afterRow(AuditEvent event) {
        return KeysetCursor.holds(event.getOccurredAt())
                ? KeysetCursor.after(event.getOccurredAt(), event.getId())
                : null;
    }

    /** The position before {@code event}: the previous page ends with the row that precedes it; null as above. */
    private static KeysetCursor beforeRow(AuditEvent event) {
        return KeysetCursor.holds(event.getOccurredAt())
                ? KeysetCursor.before(event.getOccurredAt(), event.getId())
                : null;
    }

    /** The cursor's text; null for no cursor. */
    private static String text(KeysetCursor cursor) {
        return cursor == null ? null : cursor.encode();
    }

    /** The department; departments are never deleted (foreign key with ON DELETE RESTRICT). */
    private static AuditEventResponse.Department department(
            Map<UUID, AuditEventResponse.Department> byId, UUID departmentId) {
        AuditEventResponse.Department department = byId.get(departmentId);
        if (department == null) {
            throw new IllegalStateException("An audit row names a department that does not exist.");
        }
        return department;
    }
}
