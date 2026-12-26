package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.time.Duration;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * Problem Details answers of the login endpoint. Messages are fixed texts: they never contain the username or
 * the password, and a failed login never says which of the two was wrong. Spring MVC logs resolved exceptions
 * at DEBUG including the problem's properties, so nothing submitted may ever be put into one.
 */
final class LoginProblems {

    static final String FAILED_TITLE = "Sign-in failed";
    static final String FAILED_DETAIL = "The username or password is incorrect.";
    static final String TOO_MANY_TITLE = "Too many sign-in attempts";
    static final String TOO_MANY_DETAIL = "Too many failed sign-in attempts. Wait a minute and try again.";
    static final String INVALID_TITLE = "Invalid sign-in request";
    static final String INVALID_DETAIL = "Check the highlighted fields.";
    static final String MALFORMED_DETAIL =
            "The request body must be a JSON object with a \"username\" and a \"password\".";
    static final String BUSY_TITLE = "Sign-in is busy";
    static final String BUSY_DETAIL = "Too many sign-ins are being checked at once. Try again in a moment.";

    private LoginProblems() {}

    /** One invalid input field; {@code message} is a fixed text, never the submitted value. */
    record FieldError(String field, String message) {}

    /**
     * 401: unknown user, wrong password or disabled user, indistinguishable. Carries the same
     * {@code WWW-Authenticate: Bearer} challenge as every other 401 of the API.
     */
    static ErrorResponseException failed() {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, FAILED_DETAIL);
        problem.setTitle(FAILED_TITLE);
        ErrorResponseException exception = response(HttpStatus.UNAUTHORIZED, problem);
        exception.getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        return exception;
    }

    /** 429 with {@code Retry-After} in whole seconds (at least 1). */
    static ErrorResponseException tooManyAttempts(Duration retryAfter) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, TOO_MANY_DETAIL);
        problem.setTitle(TOO_MANY_TITLE);
        ErrorResponseException exception = response(HttpStatus.TOO_MANY_REQUESTS, problem);
        exception.getHeaders().set(HttpHeaders.RETRY_AFTER, Long.toString(wholeSeconds(retryAfter)));
        return exception;
    }

    /** 400 with {@code errors: [{field, message}]} for the form to show next to the inputs. */
    static ErrorResponseException invalid(List<FieldError> errors) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, INVALID_DETAIL);
        problem.setTitle(INVALID_TITLE);
        problem.setProperty("errors", List.copyOf(errors));
        return response(HttpStatus.BAD_REQUEST, problem);
    }

    /** 400 for a body that is not a JSON object (or is too large); {@code errors} is empty. */
    static ErrorResponseException malformed() {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, MALFORMED_DETAIL);
        problem.setTitle(INVALID_TITLE);
        problem.setProperty("errors", List.of());
        return response(HttpStatus.BAD_REQUEST, problem);
    }

    /** 503 when the global cap on concurrent password checks is exhausted for too long. */
    static ErrorResponseException busy() {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, BUSY_DETAIL);
        problem.setTitle(BUSY_TITLE);
        ErrorResponseException exception = response(HttpStatus.SERVICE_UNAVAILABLE, problem);
        exception.getHeaders().set(HttpHeaders.RETRY_AFTER, "1");
        return exception;
    }

    private static long wholeSeconds(Duration duration) {
        return Math.max(1, (duration.toMillis() + 999) / 1000);
    }

    /** No cause, ever: a cause's message could quote submitted text. */
    private static ErrorResponseException response(HttpStatus status, ProblemDetail problem) {
        return new ErrorResponseException(status, problem, null);
    }
}
