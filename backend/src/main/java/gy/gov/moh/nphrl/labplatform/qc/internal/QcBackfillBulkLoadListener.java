package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.shared.BulkDataLoaded;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Seed ordering of the QC backfill (plan S2.3b). Runs synchronously inside the writer's transaction and system scope
 * (the synthetic seed's):
 *
 * <ol>
 *   <li>QC results stop being ready at once, before the writer commits ({@link QcBackfill#bulkLoadStarted});
 *   <li>every backfill checkpoint is deleted in the writer's transaction, so the invalidation commits or rolls back
 *       with the data (the per-test lock waits are bounded; a timeout rolls the writer back);
 *   <li>when that transaction ends, committed or rolled back, a pass evaluates what is there now.
 * </ol>
 *
 * If the application stops before that pass, the missing checkpoints make the next start evaluate the readings. Not
 * transactional itself (scoped-module listener rule): the deletion joins the writer's transaction.
 */
@Component
class QcBackfillBulkLoadListener {

    private final QcEvaluationService service;
    private final QcBackfill backfill;

    QcBackfillBulkLoadListener(QcEvaluationService service, QcBackfill backfill) {
        this.service = service;
        this.backfill = backfill;
    }

    @EventListener
    void onBulkDataLoaded(BulkDataLoaded event) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            backfill.requestPass();
            return;
        }
        backfill.bulkLoadStarted();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                backfill.bulkLoadFinished();
            }
        });
        service.invalidateBackfillInCurrentTransaction();
    }
}
