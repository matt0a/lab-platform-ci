package gy.gov.moh.nphrl.labplatform.shared;

import java.net.URI;
import java.util.Comparator;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * RFC 9457 Problem Details answers shared by the API modules. Every text is fixed: callers never pass submitted
 * values, patient codes or accession numbers, because Spring MVC logs resolved exceptions (with their problem
 * properties) at DEBUG. No exception here has a cause, for the same reason.
 */
public final class Problems {

    public static final String INVALID_TITLE = "Invalid request";
    public static final String INVALID_DETAIL = "Check the highlighted fields.";
    public static final String MALFORMED_DETAIL = "The request body must be a JSON object.";
    public static final String TOO_COMPLEX_DETAIL =
            "The request body is too large, too deeply nested or contains a number that is too long.";

    /** S2.15: a retired test takes no new results or QC readings. */
    public static final String RETIRED_TEST_TITLE = "Test no longer offered";

    public static final String RETIRED_TEST_DETAIL = "This test is no longer offered.";

    /**
     * The problem type of {@link #auditUnavailable()} (main-application plan, section 5d, part (c); step M4.5): a
     * relative URI, stable, never resolved by clients.
     */
    public static final URI AUDIT_UNAVAILABLE_TYPE = URI.create("/problems/audit-unavailable");

    public static final String AUDIT_UNAVAILABLE_TITLE = "Could not record this view";

    public static final String AUDIT_UNAVAILABLE_DETAIL =
            "The record of who viewed this could not be saved, so nothing was shown. Try again in a moment.";

    private Problems() {}

    /**
     * One invalid input field.
     *
     * @param field the request field, query parameter or header name; for result attributes
     *     {@code attributes/<JSON Pointer of the form field>}, e.g. {@code attributes/index_value}
     * @param message what is wrong, in plain language, never the submitted value
     */
    public record FieldError(String field, String message) {}

    /** 400 with {@code errors: [{field, message}]}, sorted by field. */
    public static ErrorResponseException invalid(List<FieldError> errors) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, INVALID_DETAIL);
        problem.setTitle(INVALID_TITLE);
        problem.setProperty(
                "errors",
                errors.stream()
                        .sorted(Comparator.comparing(FieldError::field).thenComparing(FieldError::message))
                        .distinct()
                        .toList());
        return response(HttpStatus.BAD_REQUEST, problem);
    }

    /** 400 with one field error. */
    public static ErrorResponseException invalid(String field, String message) {
        return invalid(List.of(new FieldError(field, message)));
    }

    /** 400 for a body that is not a JSON object (or is too large); {@code errors} is empty. */
    public static ErrorResponseException malformed() {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, MALFORMED_DETAIL);
        problem.setTitle(INVALID_TITLE);
        problem.setProperty("errors", List.of());
        return response(HttpStatus.BAD_REQUEST, problem);
    }

    /** 400 for a body beyond the reader's structural limits (nesting, size, number length); {@code errors} is empty. */
    public static ErrorResponseException tooComplex() {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, TOO_COMPLEX_DETAIL);
        problem.setTitle(INVALID_TITLE);
        problem.setProperty("errors", List.of());
        return response(HttpStatus.BAD_REQUEST, problem);
    }

    /** 404 with the default title and a fixed detail. */
    public static ErrorResponseException notFound(String detail) {
        return response(HttpStatus.NOT_FOUND, ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, detail));
    }

    /** 409 with a fixed title and detail. */
    public static ErrorResponseException conflict(String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, detail);
        problem.setTitle(title);
        return response(HttpStatus.CONFLICT, problem);
    }

    /**
     * 409 for new data on a retired test (S2.15): the test is kept for its stored results but no longer offered, so a
     * result or QC run entered on it directly (not through the forms, which never offer it) is refused.
     */
    public static ErrorResponseException retiredTest() {
        return conflict(RETIRED_TEST_TITLE, RETIRED_TEST_DETAIL);
    }

    /**
     * 503 {@code audit-unavailable} (main-application plan, section 5d, parts (b) and (c); step M4.5): the audit row of a
     * patient-level read could not be committed because the database failed, so the answer is not written. A new
     * exception each call, with a fixed type, title and detail and no cause; {@code ApiExceptionHandler} writes it
     * through its inherited {@code ErrorResponseException} handling.
     */
    public static ErrorResponseException auditUnavailable() {
        ProblemDetail problem =
                ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, AUDIT_UNAVAILABLE_DETAIL);
        problem.setType(AUDIT_UNAVAILABLE_TYPE);
        problem.setTitle(AUDIT_UNAVAILABLE_TITLE);
        return response(HttpStatus.SERVICE_UNAVAILABLE, problem);
    }

    private static ErrorResponseException response(HttpStatus status, ProblemDetail problem) {
        return new ErrorResponseException(status, problem, null);
    }
}
