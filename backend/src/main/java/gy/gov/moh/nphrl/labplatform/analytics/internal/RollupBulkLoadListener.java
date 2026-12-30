package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.shared.BulkDataLoaded;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Full rollup rebuild after raw data was replaced in bulk (plan S2.4a: "a full rebuild runs after seeding").
 *
 * <p>Runs synchronously inside the writer's transaction and system scope (the synthetic seed's): deletes every
 * progress marker there, so the invalidation commits or rolls back with the data, and requests the full rebuild once
 * that transaction has committed. If the application stops before the rebuild finishes, the missing markers make the
 * next start rebuild the remaining keys; the deletion waits for recomputes already running, so none of them can leave
 * a marker behind for data the writer replaced ({@link RollupJdbc#clearMarkers()}). Not transactional itself (scoped-module listener rule): the marker deletion
 * joins the writer's transaction ({@code MANDATORY}).
 */
@Component
class RollupBulkLoadListener {

    private final RollupService service;
    private final RollupBuilds builds;

    RollupBulkLoadListener(RollupService service, RollupBuilds builds) {
        this.service = service;
        this.builds = builds;
    }

    @EventListener
    void onBulkDataLoaded(BulkDataLoaded event) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            builds.requestFullRebuild();
            return;
        }
        service.invalidateInCurrentTransaction();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                builds.requestFullRebuild();
            }
        });
    }
}
