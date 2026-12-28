package gy.gov.moh.nphrl.labplatform.analytics;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * The daily rollups are being built (at startup, after seeding, or on a requested full rebuild), so statistics read
 * from them would be incomplete (plan S2.4a). Answered as 503 Problem Details "Statistics are being prepared" with a
 * {@code Retry-After} header by the application's Problem Details handler (an {@link ErrorResponseException}: status,
 * body and headers are taken from it). Fixed texts only, no cause.
 */
public final class StatisticsPreparingException extends ErrorResponseException {

    public static final String TITLE = "Statistics are being prepared";

    public static final String DETAIL =
            "The figures are being brought up to date after a restart or a data load. Try again in a few seconds.";

    /** Path-free {@code instance} (never the request path, which could contain an identifier). */
    static final URI INSTANCE = URI.create("/");

    private final Duration retryAfter;

    /**
     * @param retryAfter how long clients should wait before asking again; whole seconds, at least 1
     */
    public StatisticsPreparingException(Duration retryAfter) {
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
