package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.qc.QcPostEvaluationHook;
import gy.gov.moh.nphrl.labplatform.qc.QcSyntheticCorrectiveActions;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * The post-evaluation phase of the QC backfill (plan S2.6b, Codex review round 3): the installed
 * {@link QcPostEvaluationHook}s and their current version, the highest of their versions (0 with none, as in
 * production, so nothing changes there). The backfill unit runs the hooks and records that version on the test's
 * checkpoint in the same transaction; a checkpoint below it makes the test pending; and QC reads refuse a snapshot that
 * does not show the test's checkpoint at it ({@link QcSnapshotGuard}). Entries through the API never record it.
 */
@Component
class QcPostEvaluationPhase {

    private final ObjectProvider<QcPostEvaluationHook> hooks;

    QcPostEvaluationPhase(ObjectProvider<QcPostEvaluationHook> hooks) {
        this.hooks = hooks;
    }

    /** The current post-evaluation version: the highest version of the installed hooks, 0 with none. */
    int currentVersion() {
        return hooks.orderedStream()
                .mapToInt(QcPostEvaluationHook::version)
                .max()
                .orElse(0);
    }

    /** Runs every hook for one test, inside the caller's backfill unit (transaction, per-test lock, system scope). */
    void run(UUID departmentId, UUID testDefinitionId, QcSyntheticCorrectiveActions actions) {
        hooks.orderedStream().forEach(hook -> hook.afterEvaluated(departmentId, testDefinitionId, actions));
    }
}
