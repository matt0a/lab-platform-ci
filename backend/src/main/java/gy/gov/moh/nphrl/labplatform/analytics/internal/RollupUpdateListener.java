package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.results.ResultRecorded;
import java.util.Set;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Updates the daily rollups after a result was saved (plan §2.2, step S2.4b). Asynchronous and after commit, tracked by
 * the event publication registry: a delivery that fails or is interrupted stays incomplete and is delivered again
 * ({@link EventRegistryMaintenance}, and at restart). Deliberately without a transaction: the order is async dispatch,
 * department task scope, then the {@code REQUIRES_NEW} {@link RollupUpdateHandler}.
 *
 * <p>The task holds only {@code RESULT_READ} in the event's department. The event carries ids and times, no patient
 * identifier, and nothing of it is logged here.
 */
@Component
class RollupUpdateListener {

    /** Logged when the scope opens; "rollups-", because "p-update" has the patient-code shape (plan D204). */
    static final String SCOPE_REASON = "rollups-update";

    private final RollupUpdateHandler handler;

    RollupUpdateListener(RollupUpdateHandler handler) {
        this.handler = handler;
    }

    @Async
    @TransactionalEventListener
    public void on(ResultRecorded event) {
        AccessContextHolder.runInDepartmentTask(
                event.departmentId(), SCOPE_REASON, Set.of(Permission.RESULT_READ), () -> handler.apply(event));
    }
}
