package gy.gov.moh.nphrl.labplatform.shared;

import java.net.URI;
import java.time.Duration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * 503 {@code record-busy} (plan S2.13, D49): a sample registration or result entry waited longer than
 * {@code labplatform.entry.lock-timeout} for a database lock, and its transaction was rolled back completely.
 *
 * <p>The answer does not prove that nothing was saved under the key: an earlier attempt with the same key may have
 * committed, or may still be committing. Clients treat it like any other unknown outcome and recover the save from
 * its operation (S1.13b). A distinct problem {@code type} tells it apart from other 503s; the texts are fixed and there
 * is no cause, so it can carry no identifier.
 */
public final class RecordBusyException extends ErrorResponseException {

    /** The problem type (relative URI: stable, and never resolved by clients). */
    public static final URI TYPE = URI.create("/problems/record-busy");

    public static final String TITLE = "This record is busy";

    public static final String DETAIL = "Another task is using this record, so this request could not finish in time."
            + " Check whether the save went through before entering it again.";

    /** The wait suggested in {@code Retry-After}. */
    public static final Duration RETRY_AFTER = Duration.ofSeconds(5);

    public RecordBusyException() {
        super(HttpStatus.SERVICE_UNAVAILABLE, problem(), null);
        getHeaders().set(HttpHeaders.RETRY_AFTER, Long.toString(RETRY_AFTER.toSeconds()));
    }

    private static ProblemDetail problem() {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, DETAIL);
        problem.setType(TYPE);
        problem.setTitle(TITLE);
        problem.setInstance(URI.create("/"));
        return problem;
    }
}
