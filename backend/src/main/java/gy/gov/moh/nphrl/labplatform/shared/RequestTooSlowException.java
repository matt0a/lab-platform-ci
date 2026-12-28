package gy.gov.moh.nphrl.labplatform.shared;

import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * 503 {@code request-too-slow} (main-application plan M3.11a, section 5a (c), "Requests already admitted"): a write of a
 * session-admitted request reached its commit after the request budget ({@code labplatform.session.request-budget})
 * with the session still live, or the session could not be checked (the session-check pool gave no connection or no
 * answer within its limits, or the check failed: fail closed). The transaction was rolled back; the person is still
 * signed in. The frontend treats it as M1 treats {@code record-busy}: the save is checked before anything is entered
 * again (M3.21). <b>No {@code Retry-After}</b> (Errata G4 item 3): the write did not happen and the client does not
 * retry it; the person decides.
 *
 * <p>A {@link RuntimeException} (through {@link ErrorResponseException}), never a {@code TransactionException}, for the
 * reason {@link SessionEndedAtCommitException} gives. Fixed texts, no cause, no identifier.
 */
public final class RequestTooSlowException extends ErrorResponseException {

    /** The problem type (relative URI, never resolved by clients). */
    public static final URI TYPE = URI.create("/problems/request-too-slow");

    public static final String TITLE = "The request took too long";

    public static final String DETAIL = "This request took too long, so nothing was saved. Check whether the save went"
            + " through before entering it again.";

    public RequestTooSlowException() {
        super(HttpStatus.SERVICE_UNAVAILABLE, problem(), null);
    }

    private static ProblemDetail problem() {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, DETAIL);
        problem.setType(TYPE);
        problem.setTitle(TITLE);
        problem.setInstance(URI.create("/"));
        return problem;
    }
}
