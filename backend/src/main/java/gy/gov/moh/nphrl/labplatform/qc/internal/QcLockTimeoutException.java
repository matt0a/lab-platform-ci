package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.qc.QcReadiness;
import java.net.URI;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * A per-test QC lock was not granted within {@code labplatform.qc.lock-timeout}. The surrounding transaction is
 * aborted and rolls back: the backfill counts the test as failed and carries on with the next one, a seed that was
 * invalidating checkpoints rolls back completely, and a request is answered 503 with {@code Retry-After}. Fixed texts
 * and no cause, so it can carry no identifier.
 */
final class QcLockTimeoutException extends ErrorResponseException {

    static final String TITLE = "QC data is busy";

    static final String DETAIL =
            "Another QC task is taking longer than expected. Nothing was saved. Try again shortly.";

    QcLockTimeoutException() {
        super(HttpStatus.SERVICE_UNAVAILABLE, problem(), null);
        getHeaders().set(HttpHeaders.RETRY_AFTER, Long.toString(QcReadiness.RETRY_AFTER.toSeconds()));
    }

    private static ProblemDetail problem() {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, DETAIL);
        problem.setTitle(TITLE);
        problem.setInstance(URI.create("/"));
        return problem;
    }
}
