package gy.gov.moh.nphrl.labplatform.imports.internal;

import gy.gov.moh.nphrl.labplatform.identity.RequestAdmission;
import java.time.Duration;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

/**
 * The start rule that keeps the upload's deadline inside the session's budget (main-application plan 5c, step S5.10s,
 * Erratum 6's E177a): the start fails unless {@code labplatform.imports.request-deadline} is below
 * {@code labplatform.session.request-budget}. Both count from the request's admission (S5.10p), and the session's check
 * runs before the upload's own check of its deadline, so with this rule an upload still inside its deadline is never
 * refused for the session's budget (unless the session's clock steps in between; the refusal then writes nothing).
 *
 * <p>The budget is read as bound, through {@link RequestAdmission#requestBudget()}, never as a copy of its default. One
 * fixed message naming the settings, never a value.
 *
 * <p><b>Never postponed</b> (Amendment 21's rule for start refusals), as the identity module's
 * {@code RequestBudgetCheck}: nothing depends on this bean, so under {@code spring.main.lazy-initialization=true} it
 * would never be created. {@code @Lazy(false)} and {@link SmartInitializingSingleton} each keep it eager; the check runs
 * in the constructor, before the web server starts.
 */
@Component
@Lazy(false)
class ImportBudgetCheck implements SmartInitializingSingleton {

    static final String DEADLINE_NOT_BELOW_BUDGET =
            "labplatform.imports.request-deadline must be below labplatform.session.request-budget.";

    ImportBudgetCheck(ImportsProperties properties, RequestAdmission admission) {
        check(properties.requestDeadline(), admission.requestBudget());
    }

    /** Nothing more: the check ran in the constructor; this type keeps the bean eager under lazy initialisation. */
    @Override
    public void afterSingletonsInstantiated() {}

    /** Refuses a deadline equal to the budget or above it. */
    private static void check(Duration requestDeadline, Duration requestBudget) {
        if (requestDeadline.compareTo(requestBudget) >= 0) {
            throw new IllegalStateException(DEADLINE_NOT_BELOW_BUDGET);
        }
    }
}
