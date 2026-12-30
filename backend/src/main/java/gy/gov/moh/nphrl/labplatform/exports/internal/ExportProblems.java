package gy.gov.moh.nphrl.labplatform.exports.internal;

import java.net.URI;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * The exports' own Problem Details answers (plan S3.1). Fixed texts only, never a submitted value, and no cause (Spring
 * MVC logs resolved exceptions at DEBUG).
 */
final class ExportProblems {

    static final String TOO_MANY_ROWS_TITLE = "Too many rows";
    static final String TOO_MANY_ROWS_DETAIL = "Choose a shorter time range.";

    static final String FAILED_TITLE = "The export could not be created";
    static final String FAILED_DETAIL = "Nothing was exported. Try again; if it keeps failing, report it.";

    static final String BUSY_TITLE = "Exports are busy";
    static final String BUSY_DETAIL = "Another export is being prepared. Try again in a moment.";
    static final long BUSY_RETRY_AFTER_SECONDS = 5;

    static final String FORMAT_NOT_FOUND = "Export format not found.";
    static final String DEPARTMENT_NOT_FOUND = "Department not found.";

    /**
     * An unknown or inactive facility on a culture export (plan S3b.12): the same text as the AMR API's answer
     * ({@code AmrMetricsService.FACILITY_NOT_FOUND}, redeclared because the analytics internals are not visible here).
     */
    static final String FACILITY_NOT_FOUND = "Facility not found.";

    /** The field error of a facility on an export without the culture layout (plan S3b.12). */
    static final String FACILITY_NOT_AVAILABLE = "is only available for Microbiology exports";

    /** Path-free {@code instance} (never the request path). */
    private static final URI INSTANCE = URI.create("/");

    private ExportProblems() {}

    /** 422: the export would have more than {@code maxRows} rows; {@code maxRows} is a property of the answer. */
    static ErrorResponseException tooManyRows(int maxRows) {
        ProblemDetail problem =
                ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, TOO_MANY_ROWS_DETAIL);
        problem.setTitle(TOO_MANY_ROWS_TITLE);
        problem.setInstance(INSTANCE);
        problem.setProperty("maxRows", maxRows);
        return new ErrorResponseException(HttpStatus.UNPROCESSABLE_CONTENT, problem, null);
    }

    /** 503: every export slot is taken ({@link ExportSlots}); nothing was read, written or audited. */
    static ErrorResponseException busy() {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, BUSY_DETAIL);
        problem.setTitle(BUSY_TITLE);
        problem.setInstance(INSTANCE);
        ErrorResponseException busy = new ErrorResponseException(HttpStatus.SERVICE_UNAVAILABLE, problem, null);
        busy.getHeaders().set(HttpHeaders.RETRY_AFTER, Long.toString(BUSY_RETRY_AFTER_SECONDS));
        return busy;
    }

    /** 500: the file could not be generated; nothing was handed out or audited. */
    static ErrorResponseException failed() {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, FAILED_DETAIL);
        problem.setTitle(FAILED_TITLE);
        problem.setInstance(INSTANCE);
        return new ErrorResponseException(HttpStatus.INTERNAL_SERVER_ERROR, problem, null);
    }
}
