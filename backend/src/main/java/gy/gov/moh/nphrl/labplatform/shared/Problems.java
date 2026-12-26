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

    /**
     * The problem type of {@link #roleNotGivable()} (main-application plan, section 5a (d) "Rules", Errata 4 to section
     * 5a, X43; D331): a role the caller may not give. Relative, stable, never resolved by clients. The nine constants of
     * the three administration answers are private, so the answers exist only through their factories, which
     * {@code AdministrationRulesArchitectureTest} lets {@code AdministrationRules.problemFor} alone call; their type
     * strings appear in no other production class (the same test, code review of unit M3-U3a, round 1, finding 1).
     */
    private static final URI ROLE_NOT_GIVABLE_TYPE = URI.create("/problems/role-not-givable");

    private static final String ROLE_NOT_GIVABLE_TITLE = "Role not available";

    private static final String ROLE_NOT_GIVABLE_DETAIL = "Only an account with the Admin role can give this role.";

    /** The problem type of {@link #lastAdmin()} (section 5a (d) "Rules", X43; D331): one Admin always remains. */
    private static final URI LAST_ADMIN_TYPE = URI.create("/problems/last-admin");

    private static final String LAST_ADMIN_TITLE = "The last Admin must remain";

    private static final String LAST_ADMIN_DETAIL =
            "This change would leave no active account with the Admin role. At least one must remain.";

    /**
     * The problem type of {@link #adminAccountProtected()} (section 5a (d) "Rules", X43; D345): an account that holds
     * an all-departments role is changed only by an Admin.
     */
    private static final URI ADMIN_ACCOUNT_PROTECTED_TYPE = URI.create("/problems/admin-account-protected");

    private static final String ADMIN_ACCOUNT_PROTECTED_TITLE = "Account not available";

    private static final String ADMIN_ACCOUNT_PROTECTED_DETAIL =
            "Only an account with the Admin role can turn off this account, cancel its invitation or change its roles.";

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

    /**
     * 409 {@code role-not-givable} (main-application plan, section 5a (d) "Rules", Errata 4 to section 5a, X43 and X46;
     * D331): the caller may not give this role. Fixed type, title and detail, naming no account, role or value, and no
     * cause. Built only by {@code identity.internal.AdministrationRules.problemFor} ({@code
     * AdministrationRulesArchitectureTest}).
     */
    public static ErrorResponseException roleNotGivable() {
        return typedConflict(ROLE_NOT_GIVABLE_TYPE, ROLE_NOT_GIVABLE_TITLE, ROLE_NOT_GIVABLE_DETAIL);
    }

    /**
     * 409 {@code last-admin} (section 5a (d) "Rules", X43 and X46; D331): the change would leave no effective Admin.
     * Fixed texts, no cause. Built only by {@code AdministrationRules.problemFor}.
     */
    public static ErrorResponseException lastAdmin() {
        return typedConflict(LAST_ADMIN_TYPE, LAST_ADMIN_TITLE, LAST_ADMIN_DETAIL);
    }

    /**
     * 409 {@code admin-account-protected} (section 5a (d) "Rules", X43 and X46; D345): an account that holds an
     * all-departments role is changed only by an Admin. Fixed texts, no cause. Built only by
     * {@code AdministrationRules.problemFor}.
     */
    public static ErrorResponseException adminAccountProtected() {
        return typedConflict(
                ADMIN_ACCOUNT_PROTECTED_TYPE, ADMIN_ACCOUNT_PROTECTED_TITLE, ADMIN_ACCOUNT_PROTECTED_DETAIL);
    }

    private static ErrorResponseException typedConflict(URI type, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, detail);
        problem.setType(type);
        problem.setTitle(title);
        return response(HttpStatus.CONFLICT, problem);
    }

    private static ErrorResponseException response(HttpStatus status, ProblemDetail problem) {
        return new ErrorResponseException(status, problem, null);
    }
}
