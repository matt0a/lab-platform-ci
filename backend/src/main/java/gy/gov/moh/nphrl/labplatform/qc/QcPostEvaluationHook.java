package gy.gov.moh.nphrl.labplatform.qc;

import java.util.UUID;

/**
 * Work done inside one unit of the QC backfill (plan S2.3b, S2.6b review round 2): called after the complete history
 * of one department's test has been evaluated and before that test's {@code qc_backfill_progress} checkpoint is
 * written, in the same transaction, under the same per-test QC lock and in the backfill's system scope. The
 * evaluation, whatever the hooks write and the checkpoint therefore commit together: a read whose snapshot shows the
 * test evaluated also shows what the hooks wrote, and a hook that throws rolls the whole unit back, so the test stays
 * pending and goes through the backfill's bounded retry (QC is not READY until it succeeds).
 *
 * <p>Hooks run for every backfill unit, not for entries through the API. They must be idempotent (a unit is repeated
 * after a failure, a reset or a lost checkpoint) and quick, and must not open scopes or transactions of their own.
 * First implementation: the synthetic seed's corrective actions on its planted runs (dev, demo and ci only).
 */
public interface QcPostEvaluationHook {

    /**
     * The version of this hook's work (S2.6b review, round 3). The highest version among the installed hooks is the
     * current post-evaluation version: a test whose checkpoint records a lower one is walked by the backfill again, and
     * QC reads refuse a snapshot without the test's checkpoint at the current version. Raise it when the hook starts
     * doing something that tests already checkpointed still need; 0 for a hook whose work never needs a re-walk.
     */
    int version();

    /**
     * @param departmentId the department of the test just evaluated
     * @param testDefinitionId the test just evaluated (every stored reading of it is evaluated now)
     * @param correctiveActions records the synthetic corrective actions of this unit, in its transaction
     */
    void afterEvaluated(UUID departmentId, UUID testDefinitionId, QcSyntheticCorrectiveActions correctiveActions);
}
