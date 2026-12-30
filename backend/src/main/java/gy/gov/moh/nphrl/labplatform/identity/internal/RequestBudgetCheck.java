package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.shared.BoundedLockWaits;
import gy.gov.moh.nphrl.labplatform.shared.EntryProperties;
import java.time.Duration;
import java.util.Objects;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

/**
 * The start rule of the request budget (main-application plan M3.11a, section 5a (c), "The budget"): the start fails
 * unless {@code labplatform.session.request-budget} is at least the longest configured database lock wait of a request
 * ({@code labplatform.entry.lock-timeout} and {@code labplatform.qc.lock-timeout}, both 30 seconds by default) plus 15
 * seconds, so a save that waited its full lock wait is not refused for time alone.
 *
 * <p>The QC limit is read through its placeholder, because {@code QcProperties} is internal to the {@code qc} module.
 * The placeholder's default is {@code shared.BoundedLockWaits.QC_LOCK_TIMEOUT_DEFAULT}, the constant
 * {@code QcProperties} takes its own default from, so the two cannot drift (Errata G4 item 4). One fixed message
 * naming the settings, never a value.
 *
 * <p><b>Never postponed</b> (Amendment 21's rule for start refusals): nothing depends on this bean, so under
 * {@code spring.main.lazy-initialization=true} it would never be created. {@code @Lazy(false)} and
 * {@link SmartInitializingSingleton} each keep it eager; the check runs in the constructor, before the web server
 * starts.
 */
@Component
@Lazy(false)
class RequestBudgetCheck implements SmartInitializingSingleton {

    static final Duration MARGIN = Duration.ofSeconds(15);

    /** The QC setting with the shared default (a constant expression, as an annotation value must be). */
    static final String QC_LOCK_TIMEOUT_PLACEHOLDER =
            "${labplatform.qc.lock-timeout:" + BoundedLockWaits.QC_LOCK_TIMEOUT_DEFAULT + "}";

    static final String TOO_SHORT = "labplatform.session.request-budget must be at least the longest lock wait"
            + " (labplatform.entry.lock-timeout, labplatform.qc.lock-timeout) plus 15 seconds.";

    RequestBudgetCheck(
            RequestBudgetProperties budget,
            EntryProperties entry,
            @Value(QC_LOCK_TIMEOUT_PLACEHOLDER) String qcLockTimeout) {
        // Parsed as Spring Boot binds durations (ISO-8601 or a simple form such as 30s), whether or not a conversion
        // service is registered with the bean factory.
        check(budget.requestBudget(), entry.lockTimeout(), DurationStyle.detectAndParse(qcLockTimeout));
    }

    /** Nothing more: the check ran in the constructor; this type keeps the bean eager under lazy initialisation. */
    @Override
    public void afterSingletonsInstantiated() {}

    /** Refuses a budget below the longer of the two lock waits plus {@link #MARGIN}. */
    static void check(Duration budget, Duration entryLockTimeout, Duration qcLockTimeout) {
        Objects.requireNonNull(budget, "budget");
        Duration longest = entryLockTimeout.compareTo(qcLockTimeout) >= 0 ? entryLockTimeout : qcLockTimeout;
        if (budget.compareTo(longest.plus(MARGIN)) < 0) {
            throw new IllegalStateException(TOO_SHORT);
        }
    }
}
