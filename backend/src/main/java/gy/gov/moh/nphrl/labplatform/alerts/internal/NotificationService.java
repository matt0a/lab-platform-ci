package gy.gov.moh.nphrl.labplatform.alerts.internal;

import gy.gov.moh.nphrl.labplatform.alerts.NotificationAcknowledged;
import gy.gov.moh.nphrl.labplatform.config.ResultForms;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.qc.QcRunSubjects;
import gy.gov.moh.nphrl.labplatform.qc.QcRunSubjects.QcRunSubject;
import gy.gov.moh.nphrl.labplatform.results.ResultSubjects;
import gy.gov.moh.nphrl.labplatform.results.ResultSubjects.ResultSubject;
import gy.gov.moh.nphrl.labplatform.shared.KeysetCursor;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Sort;
import org.springframework.data.domain.Window;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The caller's notifications (plan S3.3): list, open count and acknowledgement.
 *
 * <p><b>Whose and where.</b> Only the caller's own notifications ({@code recipient_user_id}), and only in the
 * departments in which the caller holds {@code ALERT_READ} now, decided per department through {@link AccessContext}'s
 * public API (so a department the caller cannot see, or sees without {@code ALERT_READ}, never shows a notification;
 * this also holds for restricted departments, S3b.1). The department filter applies underneath. Acknowledging a
 * notification that is not the caller's, or not in those departments, is 404 with no change, whether or not it exists.
 *
 * <p><b>Messages.</b> Built at read time by subject type and rule ({@link AlertMessages}): a QC run's rule, or for a
 * result {@code CRE} "CRE detected in a culture" (S3b.11), and any other rule on a result
 * {@code <Test> result: rule <code>}. The subject's test comes from {@link QcRunSubjects} or {@link ResultSubjects}, so
 * it is shown only where the caller may read the run or result.
 *
 * <p><b>Acknowledgement.</b> The row is locked ({@code SELECT ... FOR UPDATE}), so concurrent acknowledgements queue:
 * the first sets the time and publishes {@link NotificationAcknowledged} (audited in the same transaction, metadata
 * only), the others find it acknowledged and change nothing.
 */
@Service
class NotificationService {

    /** Notifications per page. */
    static final int PAGE_SIZE = 50;

    static final String NOT_FOUND = "Notification not found.";

    private static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));

    private final NotificationRepository notifications;
    private final AlertEventRepository alerts;
    private final DepartmentDirectory departments;
    private final QcRunSubjects runs;
    private final ResultSubjects results;
    private final ResultForms forms;
    private final ApplicationEventPublisher events;

    NotificationService(
            NotificationRepository notifications,
            AlertEventRepository alerts,
            DepartmentDirectory departments,
            QcRunSubjects runs,
            ResultSubjects results,
            ResultForms forms,
            ApplicationEventPublisher events) {
        this.notifications = notifications;
        this.alerts = alerts;
        this.departments = departments;
        this.runs = runs;
        this.results = results;
        this.forms = forms;
        this.events = events;
    }

    /** Which notifications a list shows. */
    enum State {
        OPEN,
        ALL;

        /**
         * The state named by {@code value} ({@code open} when blank), or {@link #OPEN} with a field error on
         * {@code state} added to {@code errors} for anything but {@code open} or {@code all}.
         */
        static State parse(String value, List<FieldError> errors) {
            if (value == null || value.isBlank() || value.equals("open")) {
                return OPEN;
            }
            if (value.equals("all")) {
                return ALL;
            }
            errors.add(new FieldError("state", "must be open or all"));
            return OPEN;
        }
    }

    /**
     * One page of the caller's notifications in the chosen state, newest first ({@link #PAGE_SIZE} per page): the first
     * page, or (M1.13) the page after or before a cursor. The removed page number (M1.19) is refused
     * ({@link KeysetCursor#refuseOffsetPage}), with any value.
     *
     * <p><b>A cursor is only a position.</b> The recipient is the signed-in caller and the departments are those in
     * which the caller holds {@code ALERT_READ} now, on every page; neither comes from the cursor, so a cursor made from
     * another recipient's list, or forged on another recipient's row or a row in a department the caller cannot see,
     * moves only the starting point inside the caller's own rows. The cursor holds no state either: open and all page
     * independently, and a cursor of one replayed under the other reads that state's rows beyond its position.
     *
     * <p><b>Rows that change between pages.</b> A notification acknowledged while the caller pages through "open" is
     * left out of the later open pages (it is no longer open), and an acknowledged boundary row still marks its
     * position, so no row that stayed open is skipped or repeated; under "all" it keeps its place with its new state.
     * The totals count the rows as they are when the page is read.
     *
     * @throws org.springframework.web.ErrorResponseException 400 with every invalid parameter as a field error
     */
    @Transactional(readOnly = true)
    public NotificationPageResponse list(String state, String page, String cursor) {
        List<FieldError> errors = new ArrayList<>();
        State chosen = State.parse(state, errors);
        KeysetCursor.refuseOffsetPage(page, errors);
        KeysetCursor position = null;
        if (cursor != null && !cursor.isBlank()) {
            position = KeysetCursor.decode(cursor, errors);
        }
        if (!errors.isEmpty()) {
            throw Problems.invalid(errors);
        }
        Caller caller = caller();
        if (caller.departments().isEmpty()) {
            return new NotificationPageResponse(List.of(), PAGE_SIZE, 0, null, null);
        }

        List<Notification> rows;
        long totalItems;
        String nextCursor;
        String previousCursor;
        if (position == null) {
            // The first page (M1.19: there are no page numbers): the newest notifications, nothing before them.
            PageRequest request = PageRequest.of(0, PAGE_SIZE, NEWEST_FIRST);
            Page<Notification> found = chosen == State.OPEN
                    ? notifications.findByRecipientUserIdAndDepartmentIdInAndAcknowledgedAtIsNull(
                            caller.userId(), caller.departments().keySet(), request)
                    : notifications.findByRecipientUserIdAndDepartmentIdIn(
                            caller.userId(), caller.departments().keySet(), request);
            rows = found.getContent();
            totalItems = found.getTotalElements();
            nextCursor = !rows.isEmpty() && found.hasNext() ? text(afterRow(rows.getLast())) : null;
            previousCursor = null;
        } else {
            Window<Notification> window = scroll(caller, chosen, position, PAGE_SIZE);
            rows = window.getContent();
            totalItems = chosen == State.OPEN
                    ? notifications.countByRecipientUserIdAndDepartmentIdInAndAcknowledgedAtIsNull(
                            caller.userId(), caller.departments().keySet())
                    : notifications.countByRecipientUserIdAndDepartmentIdIn(
                            caller.userId(), caller.departments().keySet());
            if (rows.isEmpty()) {
                nextCursor = null;
                previousCursor = null;
            } else if (position.direction() == KeysetCursor.Direction.AFTER) {
                // Window.hasNext() is "more rows in the reading direction" (Spring Data reads limit + 1).
                nextCursor = window.hasNext() ? text(afterRow(rows.getLast())) : null;
                previousCursor = anyBeyond(caller, chosen, beforeRow(rows.getFirst()));
            } else {
                previousCursor = window.hasNext() ? text(beforeRow(rows.getFirst())) : null;
                nextCursor = anyBeyond(caller, chosen, afterRow(rows.getLast()));
            }
        }
        return new NotificationPageResponse(describe(rows, caller), PAGE_SIZE, totalItems, nextCursor, previousCursor);
    }

    @Transactional(readOnly = true)
    public NotificationSummaryResponse summary() {
        Caller caller = caller();
        if (caller.departments().isEmpty()) {
            return new NotificationSummaryResponse(0);
        }
        return new NotificationSummaryResponse(
                notifications.countByRecipientUserIdAndDepartmentIdInAndAcknowledgedAtIsNull(
                        caller.userId(), caller.departments().keySet()));
    }

    /**
     * Acknowledges one of the caller's notifications; acknowledging it again changes nothing.
     *
     * @throws org.springframework.web.ErrorResponseException 404 for an id that is not one of the caller's
     *     notifications in their alert departments (unknown, someone else's, malformed), with no change
     */
    @Transactional
    public NotificationResponse acknowledge(String id) {
        Caller caller = caller();
        UUID notificationId = parseId(id);
        if (notificationId == null || caller.departments().isEmpty()) {
            throw Problems.notFound(NOT_FOUND);
        }
        Notification notification = notifications
                .findByIdAndRecipientUserIdAndDepartmentIdIn(
                        notificationId, caller.userId(), caller.departments().keySet())
                .orElseThrow(() -> Problems.notFound(NOT_FOUND));
        if (notification.acknowledge(Instant.now())) {
            notifications.flush();
            // Privacy review of S3.3: audited in this transaction, metadata only; a repeat publishes nothing.
            events.publishEvent(new NotificationAcknowledged(
                    UuidV7.next(),
                    notification.getDepartmentId(),
                    notification.getId(),
                    caller.userId(),
                    notification.getAcknowledgedAt()));
        }
        return describe(List.of(notification), caller).getFirst();
    }

    // ---- helpers ----

    /** The signed-in caller and the departments (id to name and code) in which they hold ALERT_READ. */
    private Caller caller() {
        AccessContext access = AccessContextHolder.require();
        access.requirePermission(Permission.ALERT_READ);
        UUID userId = access.userId().orElseThrow(() -> new AccessDeniedException("Not permitted."));
        Map<UUID, DepartmentDirectory.Department> alertDepartments = departments.findAll().stream()
                .filter(department -> access.canSeeDepartment(department.id())
                        && access.hasPermission(department.id(), Permission.ALERT_READ))
                .collect(Collectors.toMap(DepartmentDirectory.Department::id, Function.identity()));
        return new Caller(userId, alertDepartments);
    }

    private List<NotificationResponse> describe(List<Notification> page, Caller caller) {
        if (page.isEmpty()) {
            return List.of();
        }
        Map<UUID, AlertEvent> alertsById =
                alerts
                        .findAllById(
                                page.stream().map(Notification::getAlertEventId).collect(Collectors.toSet()))
                        .stream()
                        .collect(Collectors.toMap(AlertEvent::getId, Function.identity()));
        Set<UUID> runIds = alertsById.values().stream()
                .map(AlertEvent::getQcRunId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<UUID, QcRunSubject> runSubjects = runs.describe(runIds);
        Set<UUID> resultIds = alertsById.values().stream()
                .map(AlertEvent::getResultId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<UUID, ResultSubject> resultSubjects = results.describe(resultIds);
        Map<UUID, ResultForms.TestLabels> labels = new HashMap<>();

        return page.stream()
                .map(notification -> {
                    AlertEvent alert = alertsById.get(notification.getAlertEventId());
                    if (alert == null) {
                        // Same department by the composite key, so never invisible while its notification is visible.
                        throw new IllegalStateException("A notification's alert is not visible.");
                    }
                    DepartmentDirectory.Department department =
                            caller.departments().get(alert.getDepartmentId());
                    QcRunSubject run = alert.getQcRunId() == null ? null : runSubjects.get(alert.getQcRunId());
                    ResultSubject result = alert.getResultId() == null ? null : resultSubjects.get(alert.getResultId());
                    UUID testDefinitionId =
                            run != null ? run.testDefinitionId() : result != null ? result.testDefinitionId() : null;
                    NotificationResponse.Test test = null;
                    if (testDefinitionId != null) {
                        ResultForms.TestLabel label = labels.computeIfAbsent(alert.getDepartmentId(), forms::labels)
                                .tests()
                                .get(testDefinitionId);
                        if (label != null) {
                            test = new NotificationResponse.Test(label.code(), label.name());
                        }
                    }
                    String testName = test == null ? null : test.name();
                    String message = alert.getSubjectType() == AlertSubjectType.RESULT
                            ? AlertMessages.resultMessage(testName, alert.getRuleCode())
                            : AlertMessages.qcRunMessage(testName, alert.getRuleCode());
                    NotificationResponse.Subject subject = new NotificationResponse.Subject(
                            alert.getSubjectType(),
                            alert.getQcRunId(),
                            run == null ? null : run.lotFor(alert.getRuleCode()),
                            run == null ? null : run.runAt(),
                            alert.getResultId(),
                            test);
                    return new NotificationResponse(
                            notification.getId(),
                            notification.getAcknowledgedAt() == null
                                    ? NotificationResponse.OPEN
                                    : NotificationResponse.ACKNOWLEDGED,
                            notification.getCreatedAt(),
                            notification.getAcknowledgedAt(),
                            new NotificationResponse.Department(department.code(), department.name()),
                            alert.getRuleCode(),
                            message,
                            subject);
                })
                .toList();
    }

    /**
     * Keyset paging (plan M1.13, as M1.10 for results and M1.12 for the audit log) with Spring Data's scrolling API: at
     * most {@code limit} of the caller's notifications in the state after or before the cursor's {@code (createdAt,
     * id)} in the list's order (time, then id, newest first), returned in that order. Spring Data adds the keyset
     * predicate ({@code createdAt < t or (createdAt = t and id < id)} for "after", mirrored for "before"), reads
     * {@code limit + 1} rows to tell whether there are more, and for "before" reads in the reverse order and turns the
     * rows back. The recipient and the departments come from {@code caller}, never from the cursor.
     *
     * <p>The cursor's time is read at the database's precision ({@link KeysetCursor#atMicroseconds}): truncated once to
     * the microsecond, and that one instant is both the keyset key and the time bound (a cursor this list wrote never
     * holds more; a forged one is only a position). The redundant time bound keeps the read to the cursor's side,
     * which changes no row (the keyset predicate implies it) but lets PostgreSQL read one range of the V25 index
     * {@code (recipient_user_id, created_at, id)} (or its open-only twin) from the cursor, at any depth: "after" keeps
     * the rows created at or before the cursor's time, "before" the rows created at or after it.
     */
    private Window<Notification> scroll(Caller caller, State state, KeysetCursor cursor, int limit) {
        Instant at = cursor.atMicroseconds();
        Map<String, Object> keys = Map.of("createdAt", at, "id", cursor.id());
        Limit max = Limit.of(limit);
        Set<UUID> departmentIds = caller.departments().keySet();
        if (cursor.direction() == KeysetCursor.Direction.AFTER) {
            ScrollPosition position = ScrollPosition.forward(keys);
            return state == State.OPEN
                    ? notifications
                            .findByRecipientUserIdAndDepartmentIdInAndAcknowledgedAtIsNullAndCreatedAtLessThanEqual(
                                    caller.userId(), departmentIds, at, position, NEWEST_FIRST, max)
                    : notifications.findByRecipientUserIdAndDepartmentIdInAndCreatedAtLessThanEqual(
                            caller.userId(), departmentIds, at, position, NEWEST_FIRST, max);
        }
        ScrollPosition position = ScrollPosition.backward(keys);
        return state == State.OPEN
                ? notifications
                        .findByRecipientUserIdAndDepartmentIdInAndAcknowledgedAtIsNullAndCreatedAtGreaterThanEqual(
                                caller.userId(), departmentIds, at, position, NEWEST_FIRST, max)
                : notifications.findByRecipientUserIdAndDepartmentIdInAndCreatedAtGreaterThanEqual(
                        caller.userId(), departmentIds, at, position, NEWEST_FIRST, max);
    }

    /**
     * {@code cursor}'s text if at least one of the caller's notifications in the state lies beyond it in its direction,
     * else null; null also for no cursor.
     */
    private String anyBeyond(Caller caller, State state, KeysetCursor cursor) {
        if (cursor == null) {
            return null;
        }
        return scroll(caller, state, cursor, 1).isEmpty() ? null : cursor.encode();
    }

    /**
     * The position after {@code notification}: the next page starts with the row that follows it. Null for a row
     * outside the years a cursor holds (only possible by writing it with SQL; rows are written with the server clock),
     * so its page is still answered, with no cursor on that side.
     */
    private static KeysetCursor afterRow(Notification notification) {
        return KeysetCursor.holds(notification.getCreatedAt())
                ? KeysetCursor.after(notification.getCreatedAt(), notification.getId())
                : null;
    }

    /** The position before {@code notification}: the previous page ends with the row that precedes it; null as above. */
    private static KeysetCursor beforeRow(Notification notification) {
        return KeysetCursor.holds(notification.getCreatedAt())
                ? KeysetCursor.before(notification.getCreatedAt(), notification.getId())
                : null;
    }

    /** The cursor's text; null for no cursor. */
    private static String text(KeysetCursor cursor) {
        return cursor == null ? null : cursor.encode();
    }

    private static UUID parseId(String id) {
        if (id == null || id.length() != 36) {
            return null;
        }
        try {
            return UUID.fromString(id);
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    private record Caller(UUID userId, Map<UUID, DepartmentDirectory.Department> departments) {}
}
