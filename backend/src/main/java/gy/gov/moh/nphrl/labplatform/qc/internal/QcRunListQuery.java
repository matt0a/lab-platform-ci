package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.shared.KeysetCursor;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
import java.util.ArrayList;
import java.util.List;
import org.springframework.web.ErrorResponseException;

/**
 * The validated query parameters of {@code GET /api/v1/qc/runs} (plan S2.6a). Parameters arrive as text and are
 * checked here, so every problem is a 400 field error with a fixed message (never the submitted value).
 *
 * @param test test code filter; null for every test
 * @param status derived status filter; null for every status
 * @param review review state filter; null for every review state
 * @param size 1 to {@link #MAX_SIZE}
 * @param cursor keyset position (M1.11): the page after or before this boundary run in the list's order (run time,
 *     then id, newest first); null for the first page. The list has no page numbers (M1.19).
 */
record QcRunListQuery(
        String department, String test, QcRunStatus status, QcReviewState review, int size, KeysetCursor cursor) {

    static final int DEFAULT_SIZE = 50;
    static final int MAX_SIZE = 200;

    /**
     * @param page the removed page-number parameter as received (null when not sent): refused when sent, with any value
     *     ({@link KeysetCursor#refuseOffsetPage}; M1.19)
     * @param cursor a cursor from {@code nextCursor} or {@code previousCursor}; blank for none (the first page)
     * @throws ErrorResponseException 400 with {@code errors: [{field, message}]}
     */
    static QcRunListQuery parse(
            String department, String test, String status, String review, String page, String size, String cursor) {
        List<FieldError> errors = new ArrayList<>();
        if (department == null || department.isBlank()) {
            errors.add(new FieldError("department", "is required"));
        } else if (department.length() > 64) {
            errors.add(new FieldError("department", "is too long"));
        }
        String testCode = test == null || test.isBlank() ? null : test;
        if (testCode != null && testCode.length() > 64) {
            errors.add(new FieldError("test", "is too long"));
        }
        QcRunStatus statusFilter = null;
        if (status != null && !status.isBlank()) {
            statusFilter = switch (status) {
                case "ACCEPTED" -> QcRunStatus.ACCEPTED;
                case "WARNING" -> QcRunStatus.WARNING;
                case "REJECTED" -> QcRunStatus.REJECTED;
                default -> {
                    errors.add(new FieldError("status", "must be ACCEPTED, WARNING or REJECTED"));
                    yield null;
                }
            };
        }
        QcReviewState reviewFilter = null;
        if (review != null && !review.isBlank()) {
            reviewFilter = switch (review) {
                case "NONE" -> QcReviewState.NONE;
                case "OPEN" -> QcReviewState.OPEN;
                case "CLOSED" -> QcReviewState.CLOSED;
                default -> {
                    errors.add(new FieldError("review", "must be NONE, OPEN or CLOSED"));
                    yield null;
                }
            };
        }
        KeysetCursor.refuseOffsetPage(page, errors);
        int pageSize = integer("size", size, DEFAULT_SIZE, 1, MAX_SIZE, errors);
        KeysetCursor position = null;
        if (cursor != null && !cursor.isBlank()) {
            position = KeysetCursor.decode(cursor, errors);
        }
        if (!errors.isEmpty()) {
            throw Problems.invalid(errors);
        }
        return new QcRunListQuery(department, testCode, statusFilter, reviewFilter, pageSize, position);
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
