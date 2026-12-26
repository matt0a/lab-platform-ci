package gy.gov.moh.nphrl.labplatform.shared;

import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * 401 {@code session-ended} at commit (main-application plan M3.11a, section 5a (c), "Requests already admitted"): a
 * write of a session-admitted request reached its commit after its session ended (signed out, replaced, past a
 * deadline) or its user stopped being active, or its binding no longer matched (Errata G4 item 2). The transaction was
 * rolled back. The same body as the session filter's 401 (the identity module's {@code SessionProblems}): type, title,
 * status, detail and {@code instance} {@code /} (never the request's path), so the browser treats both alike.
 *
 * <p>A {@link RuntimeException} (through {@link ErrorResponseException}), never a {@code TransactionException}
 * (Amendment 23 (h)): the transaction manager rolls back on it and hands it to the caller unchanged, and
 * {@code shared.internal.ApiExceptionHandler} writes it through its inherited {@code ErrorResponseException} handling.
 * Here in {@code shared}, beside {@link Problems}, so that handler maps it without depending on the identity module.
 * Fixed texts, no cause, no identifier.
 */
public final class SessionEndedAtCommitException extends ErrorResponseException {

    /** The problem type (relative URI, never resolved by clients); the same as the session filter's. */
    public static final URI TYPE = URI.create("/problems/session-ended");

    public static final String TITLE = "Session ended";

    public static final String DETAIL = "Your session has ended. Sign in again to continue.";

    public SessionEndedAtCommitException() {
        super(HttpStatus.UNAUTHORIZED, problem(), null);
    }

    private static ProblemDetail problem() {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, DETAIL);
        problem.setType(TYPE);
        problem.setTitle(TITLE);
        problem.setInstance(URI.create("/"));
        return problem;
    }
}
