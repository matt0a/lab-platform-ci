package gy.gov.moh.nphrl.labplatform.alerts.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.qc.QcEventOrigin;
import gy.gov.moh.nphrl.labplatform.qc.QcRunRejectRulesAdded;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Raises QC alerts after a run gained reject rules (plan S3.3, D52; the §2.2 pattern of the rollup listener).
 * Asynchronous and after commit, tracked by the event publication registry: a delivery that fails or is interrupted
 * stays incomplete and is delivered again (the registry recovery job, and at restart). Deliberately without a
 * transaction: the order is async dispatch, department task scope, then the {@code REQUIRES_NEW}
 * {@link QcAlertHandler}.
 *
 * <ul>
 *   <li>{@code origin = BACKFILL} (stored history, e.g. the first start on seeded data) raises nothing;
 *       {@code ENTRY} always raises, also on a test whose history was backfilled.
 *   <li><b>No email is sent here (plan M2.10).</b> The handler enqueues one {@code alert-email} job per notification
 *       it creates, in the notifications' own transaction; the worker sends them ({@link AlertEmailJobHandler}), each
 *       as a job of its own, so a failing send is retried by the queue and never stops the others. The emails the
 *       handler returns are not used here.
 *   <li>{@code QcRunRejectionCleared} has no listener here: a cleared rejection raises and resolves nothing.
 * </ul>
 *
 * <p>The task holds {@code ALERT_READ} and {@code QC_READ} in the event's department only. Nothing here logs an
 * identifier.
 */
@Component
class QcAlertListener {

    static final String SCOPE_REASON = "qc-alert";

    private final QcAlertHandler handler;

    QcAlertListener(QcAlertHandler handler) {
        this.handler = handler;
    }

    @Async
    @TransactionalEventListener
    public void on(QcRunRejectRulesAdded event) {
        if (event.origin() != QcEventOrigin.ENTRY) {
            return;
        }
        AccessContextHolder.callInDepartmentTask(
                event.departmentId(), SCOPE_REASON, QcAlertHandler.TASK_PERMISSIONS, () -> handler.raise(event));
    }
}
