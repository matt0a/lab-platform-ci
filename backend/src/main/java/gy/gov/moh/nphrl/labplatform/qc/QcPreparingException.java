package gy.gov.moh.nphrl.labplatform.qc;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * Stored QC readings are still being evaluated, so QC results read now could show an unevaluated run as a pass (plan
 * S2.3b). Answered as 503 Problem Details "QC results are being prepared" with a {@code Retry-After} header by the
 * application's Problem Details handler. Fixed texts only, no cause.
 */
public final class QcPreparingException extends ErrorResponseException {

    public static final String TITLE = "QC results are being prepared";

    public static final String DETAIL =
            "QC readings are being checked after a restart or a data load. Try again in a few seconds.";

    /** Path-free {@code instance} (never the request path). */
    static final URI INSTANCE = URI.create("/");

    private final Duration retryAfter;

    /**
     * @param retryAfter how long clients should wait before asking again; whole seconds, at least 1
     */
    public QcPreparingException(Duration retryAfter) {
        super(HttpStatus.SERVICE_UNAVAILABLE, problem(), null);
        Objects.requireNonNull(retryAfter, "retryAfter");
        long seconds = Math.max(1, retryAfter.toSeconds());
        this.retryAfter = Duration.ofSeconds(seconds);
        getHeaders().set(HttpHeaders.RETRY_AFTER, Long.toString(seconds));
    }

    /** The {@code Retry-After} delay, in whole seconds. */
    public Duration retryAfter() {
        return retryAfter;
    }

    private static ProblemDetail problem() {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, DETAIL);
        problem.setTitle(TITLE);
        problem.setInstance(INSTANCE);
        return problem;
    }
}
