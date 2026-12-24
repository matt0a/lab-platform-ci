package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.qc.QcPreparingException;
import gy.gov.moh.nphrl.labplatform.qc.QcReadiness;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The snapshot half of the QC readiness contract (Codex review of S2.6a, round 2), shared by every QC read (S2.6a's
 * runs and lots, S2.6b's Levey-Jennings data and corrective actions) and by the corrective-action write. A read's
 * REPEATABLE READ snapshot is taken at its first query, before {@link QcReadiness#requireReady()}; if the backfill
 * commits and QC becomes READY in between, the flag passes while the snapshot still holds work the backfill had not
 * done. So the read also asks its own snapshot, for the test (or, for {@code testId == null}, every test of the
 * department with readings), and answers the same 503 "QC results are being prepared" unless:
 *
 * <ul>
 *   <li>every stored reading is evaluated (a run stored as ACCEPTED could otherwise hide a broken rule); and
 *   <li>when post-evaluation hooks are installed (dev, demo and ci: the synthetic seed's corrective actions), the test's
 *       backfill checkpoint is at the current post-evaluation version (S2.6b, Codex review round 3). Only the backfill
 *       unit records that version, in the transaction of the hooks' writes, so an evaluation committed by an entry
 *       through the API before the hooks ran (for example during a failed unit's retry delay) never makes a snapshot
 *       look complete with a planted run still OPEN.
 * </ul>
 *
 * The whole test, never one run or lot: an unevaluated reading of another run or level can change this one's verdict.
 * Outside a data load every stored reading is evaluated (entries evaluate in their own transaction), and with no hook
 * (production) the second condition is absent, so this refuses only reads that raced the backfill.
 *
 * <p>Call it inside the read's transaction, after the read's first query.
 */
@Component
class QcSnapshotGuard {

    private final QcMeasurementRepository measurements;
    private final QcBackfillProgressRepository progress;
    private final QcPostEvaluationPhase postEvaluation;

    QcSnapshotGuard(
            QcMeasurementRepository measurements,
            QcBackfillProgressRepository progress,
            QcPostEvaluationPhase postEvaluation) {
        this.measurements = measurements;
        this.progress = progress;
        this.postEvaluation = postEvaluation;
    }

    /**
     * @throws QcPreparingException (503, {@code Retry-After}) if the snapshot holds an unevaluated reading, or, with
     *     hooks installed, a test with readings whose checkpoint is not at the current post-evaluation version
     */
    void requireEvaluated(UUID departmentId, UUID testId) {
        boolean unevaluated = testId == null
                ? measurements.existsByDepartmentIdAndEvaluatedAtIsNull(departmentId)
                : measurements.existsByDepartmentIdAndTestDefinitionIdAndEvaluatedAtIsNull(departmentId, testId);
        if (unevaluated || !postEvaluationDone(departmentId, testId)) {
            throw new QcPreparingException(QcReadiness.RETRY_AFTER);
        }
    }

    private boolean postEvaluationDone(UUID departmentId, UUID testId) {
        int version = postEvaluation.currentVersion();
        if (version == 0) {
            return true;
        }
        if (testId == null) {
            return !progress.existsTestWithoutPostEvaluation(departmentId, version);
        }
        // A test without readings has nothing to evaluate and never gets a checkpoint.
        return !measurements.existsByDepartmentIdAndTestDefinitionId(departmentId, testId)
                || progress.existsByTestDefinitionIdAndPostEvaluationVersionGreaterThanEqual(testId, version);
    }
}
