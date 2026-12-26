package gy.gov.moh.nphrl.labplatform.audit.internal;

import gy.gov.moh.nphrl.labplatform.shared.KeysetCursor;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.web.ErrorResponseException;

/**
 * The validated query parameters of {@code GET /api/v1/audit-events} (plan S3.5). Parameters arrive as text and are
 * checked here, so every problem is a 400 field error with a fixed message (never the submitted value), and every
 * invalid field of a request is reported in one answer.
 *
 * <p>{@code from} and {@code to} are whole America/Guyana calendar days, both inclusive: the query selects
 * {@code occurred_at} in the half-open UTC range {@code [start of from, start of the day after to)}.
 *
 * @param departmentId the department filter; null for every department and the rows that belong to none
 * @param action the action filter; null for every action
 * @param from occurred at or after (inclusive); null for no lower bound
 * @param to occurred before (exclusive); null for no upper bound
 * @param cursor keyset position (M1.12): the page after or before this boundary row in the list's order (time, then
 *     id, newest first); null for the first page. The log has no page numbers (M1.19), so no page skips rows (no
 *     OFFSET) and a page costs the same at any depth
 */
record AuditEventQuery(UUID departmentId, AuditAction action, Instant from, Instant to, KeysetCursor cursor) {

    static final ZoneId GUYANA = ZoneId.of("America/Guyana");

    /** Audit rows per page (fixed). */
    static final int PAGE_SIZE = 50;

    static final LocalDate FIRST_DAY = LocalDate.of(2000, 1, 1);
    static final LocalDate LAST_DAY = LocalDate.of(2999, 12, 31);

    static final String DATE_MESSAGE = "must be a date YYYY-MM-DD from 2000-01-01 to 2999-12-31";
    static final String DEPARTMENT_MESSAGE = "is not a known department code";
    static final String ACTION_MESSAGE = "is not a known audit action";
    static final String RANGE_MESSAGE = "must be on or after from";

    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    /**
     * @param departmentsByCode every department a reader may name (code to id), restricted ones included: holders of
     *     {@code AUDIT_READ} read every unsealed department's audit rows (D55). Sealed departments, and departments the
     *     reader's catalog does not know, are not in it (main-application plan M3.7), so their code is refused like a
     *     code that does not exist
     * @param page the removed page-number parameter as received (null when not sent): refused when sent, with any value
     *     ({@link KeysetCursor#refuseOffsetPage}; M1.19)
     * @param cursor a cursor from {@code nextCursor} or {@code previousCursor}; blank for none (the first page)
     * @throws ErrorResponseException 400 with {@code errors: [{field, message}]}
     */
    static AuditEventQuery parse(
            String department,
            String action,
            String from,
            String to,
            String page,
            String cursor,
            Map<String, UUID> departmentsByCode) {
        List<FieldError> errors = new ArrayList<>();
        UUID departmentId = null;
        if (department != null && !department.isBlank()) {
            departmentId = departmentsByCode.get(department);
            if (departmentId == null) {
                errors.add(new FieldError("department", DEPARTMENT_MESSAGE));
            }
        }
        AuditAction actionFilter = null;
        if (action != null && !action.isBlank()) {
            actionFilter = actionNamed(action);
            if (actionFilter == null) {
                errors.add(new FieldError("action", ACTION_MESSAGE));
            }
        }
        LocalDate fromDay = day("from", from, errors);
        LocalDate toDay = day("to", to, errors);
        if (fromDay != null && toDay != null && toDay.isBefore(fromDay)) {
            errors.add(new FieldError("to", RANGE_MESSAGE));
        }
        KeysetCursor.refuseOffsetPage(page, errors);
        KeysetCursor position = null;
        if (cursor != null && !cursor.isBlank()) {
            position = KeysetCursor.decode(cursor, errors);
        }
        if (!errors.isEmpty()) {
            throw Problems.invalid(errors);
        }
        return new AuditEventQuery(
                departmentId,
                actionFilter,
                fromDay == null ? null : startOf(fromDay),
                toDay == null ? null : startOf(toDay.plusDays(1)),
                position);
    }

    private static AuditAction actionNamed(String name) {
        for (AuditAction candidate : AuditAction.values()) {
            if (candidate.name().equals(name)) {
                return candidate;
            }
        }
        return null;
    }

    private static Instant startOf(LocalDate day) {
        return day.atStartOfDay(GUYANA).toInstant();
    }

    private static LocalDate day(String field, String value, List<FieldError> errors) {
        if (value == null || value.isBlank()) {
            return null;
        }
        if (DATE.matcher(value).matches()) {
            try {
                LocalDate parsed = LocalDate.parse(value);
                if (!parsed.isBefore(FIRST_DAY) && !parsed.isAfter(LAST_DAY)) {
                    return parsed;
                }
            } catch (DateTimeParseException notADate) {
                // reported below
            }
        }
        errors.add(new FieldError(field, DATE_MESSAGE));
        return null;
    }
}
