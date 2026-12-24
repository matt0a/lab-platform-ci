package gy.gov.moh.nphrl.labplatform.results.internal;

import gy.gov.moh.nphrl.labplatform.shared.KeysetCursor;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import org.springframework.web.ErrorResponseException;

/**
 * The validated query parameters of {@code GET /api/v1/results}. Parameters arrive as text and are checked here, so
 * every problem is a 400 field error with a fixed message (never the submitted value).
 *
 * @param test test code filter; null for every test
 * @param from received at or after (inclusive); null for no lower bound
 * @param to received before (exclusive); null for no upper bound
 * @param status {@code ENTERED} or {@code VERIFIED}; null for both
 * @param size 1 to {@link #MAX_SIZE}
 * @param ascending sort by received time ascending instead of the default newest first
 * @param cursor keyset position (M1.10): the page after or before this boundary row in the sort order; null for the
 *     first page. The list has no page numbers (M1.19).
 */
record ResultListQuery(
        String department,
        String test,
        Instant from,
        Instant to,
        ResultStatus status,
        int size,
        boolean ascending,
        KeysetCursor cursor) {

    static final int DEFAULT_SIZE = 50;
    static final int MAX_SIZE = 200;
    static final String DEFAULT_SORT = "receivedAt,desc";

    /**
     * @param page the removed page-number parameter as received (null when not sent): refused when sent, with any value
     *     ({@link KeysetCursor#refuseOffsetPage}; M1.19)
     * @param cursor a cursor from {@code nextCursor} or {@code previousCursor}; blank for none (the first page)
     * @throws ErrorResponseException 400 with {@code errors: [{field, message}]}
     */
    static ResultListQuery parse(
            String department,
            String test,
            String from,
            String to,
            String status,
            String page,
            String size,
            String sort,
            String cursor) {
        List<FieldError> errors = new ArrayList<>();
        if (department == null || department.isBlank()) {
            errors.add(new FieldError("department", "is required"));
        }
        String testCode = test == null || test.isBlank() ? null : test;
        Instant fromInstant = instant("from", from, errors);
        Instant toInstant = instant("to", to, errors);
        if (fromInstant != null && toInstant != null && !fromInstant.isBefore(toInstant)) {
            errors.add(new FieldError("to", "must be after from"));
        }
        ResultStatus statusFilter = null;
        if (status != null && !status.isBlank()) {
            if (status.equals("ENTERED") || status.equals("VERIFIED")) {
                statusFilter = ResultStatus.valueOf(status);
            } else {
                errors.add(new FieldError("status", "must be ENTERED or VERIFIED"));
            }
        }
        KeysetCursor.refuseOffsetPage(page, errors);
        int pageSize = integer("size", size, DEFAULT_SIZE, 1, MAX_SIZE, errors);
        boolean ascending = false;
        if (sort != null && !sort.isBlank()) {
            if (sort.equals("receivedAt,asc")) {
                ascending = true;
            } else if (!sort.equals(DEFAULT_SORT)) {
                errors.add(new FieldError("sort", "must be receivedAt,desc or receivedAt,asc"));
            }
        }
        KeysetCursor position = null;
        if (cursor != null && !cursor.isBlank()) {
            position = KeysetCursor.decode(cursor, errors);
        }
        if (!errors.isEmpty()) {
            throw Problems.invalid(errors);
        }
        return new ResultListQuery(
                department, testCode, fromInstant, toInstant, statusFilter, pageSize, ascending, position);
    }

    private static Instant instant(String field, String value, List<FieldError> errors) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (DateTimeParseException notADateTime) {
            errors.add(new FieldError(field, "must be a date and time with an offset, e.g. 2026-11-17T00:00:00-04:00"));
            return null;
        }
    }

    private static int integer(String field, String value, int fallback, int min, int max, List<FieldError> errors) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            int parsed = Integer.parseInt(value);
            if (parsed >= min && parsed <= max) {
                return parsed;
            }
        } catch (NumberFormatException notANumber) {
            // reported below
        }
        errors.add(new FieldError(field, "must be a whole number from " + min + " to " + max));
        return fallback;
    }
}
