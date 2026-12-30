package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The request budget (main-application plan M3.11a, section 5a (c), "The budget"): how long after its admission a
 * session-admitted request may still commit a write. A write that reaches its commit later, with its session still
 * live, is rolled back and answered 503 {@code request-too-slow}. The start checks it against the lock waits
 * ({@link RequestBudgetCheck}).
 *
 * <p>Its own record under the session's prefix, beside {@link SessionProperties} (the lifetime) and
 * {@link SessionCheckPoolProperties} (the check pool), so the commit guard's one setting can change without touching
 * the lifetime's rules.
 *
 * @param requestBudget {@code labplatform.session.request-budget}, default 60 seconds; a positive duration
 */
@ConfigurationProperties("labplatform.session")
public record RequestBudgetProperties(@DefaultValue("PT60S") Duration requestBudget) {

    /** A constant, so that {@code RefusedSettingFailureAnalyzer} recognises it as this record's own text. */
    static final String NOT_POSITIVE = "labplatform.session.request-budget must be a positive duration.";

    public RequestBudgetProperties {
        Objects.requireNonNull(requestBudget, "requestBudget");
        if (requestBudget.isNegative() || requestBudget.isZero()) {
            throw new IllegalStateException(NOT_POSITIVE);
        }
    }
}
