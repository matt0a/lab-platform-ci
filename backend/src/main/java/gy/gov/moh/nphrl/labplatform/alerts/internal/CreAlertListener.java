package gy.gov.moh.nphrl.labplatform.alerts.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.results.ResistancePhenotypesRecorded;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Raises the CRE alert after a culture with a CRE isolate was entered (plan S3b.11, D73; the S3.3 pattern of
 * {@link QcAlertListener}). Asynchronous and after commit, tracked by the event publication registry: a delivery that
 * fails or is interrupted stays incomplete and is delivered again (the registry recovery job, and at restart).
 * Deliberately without a transaction: the order is async dispatch, department task scope, then the
 * {@code REQUIRES_NEW} {@link CreAlertHandler}.
 *
 * <ul>
 *   <li>An event without {@code CRE} (ESBL, MRSA, MBL, VRE or ICR alone) returns at once, before any scope is opened;
 *       its publication completes.
 *   <li>Only result entry publishes {@link ResistancePhenotypesRecorded} (architecture test), so seeded cultures raise
 *       nothing.
 *   <li><b>No email is sent here (plan M2.10).</b> The handler enqueues one {@code alert-email} job per notification
 *       it creates, in the notifications' own transaction; the worker sends them ({@link AlertEmailJobHandler}).
 * </ul>
 *
 * <p>The task holds {@code ALERT_READ} and {@code RESULT_READ} in the event's department only. Nothing here logs an
 * identifier.
 */
@Component
class CreAlertListener {

    static final String SCOPE_REASON = "cre-alert";

    private final CreAlertHandler handler;

    CreAlertListener(CreAlertHandler handler) {
        this.handler = handler;
    }

    @Async
    @TransactionalEventListener
    public void on(ResistancePhenotypesRecorded event) {
        if (!event.phenotypes().contains(AlertMessages.CRE)) {
            return;
        }
        AccessContextHolder.callInDepartmentTask(
                event.departmentId(), SCOPE_REASON, CreAlertHandler.TASK_PERMISSIONS, () -> handler.raise(event));
    }
}
