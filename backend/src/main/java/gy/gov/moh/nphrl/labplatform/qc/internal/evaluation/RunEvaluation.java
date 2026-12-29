package gy.gov.moh.nphrl.labplatform.qc.internal.evaluation;

import gy.gov.moh.nphrl.labplatform.qc.internal.QcRunStatus;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcViolation;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The derived QC status of one run (lab-qc-statistics): {@link QcRunStatus#REJECTED} if any of its readings broke a
 * reject rule (1-3s, 2-2s, R-4s, 4-1s, 10x, kit control mismatch, kit limit), {@link QcRunStatus#WARNING} if the only rule
 * broken is 1-2s, otherwise {@link QcRunStatus#ACCEPTED}. Closing a run is a review step
 * ({@code QcReviewState}), not an evaluation.
 *
 * @param violations every rule broken by the run's readings
 */
public record RunEvaluation(UUID runId, QcRunStatus status, Set<QcViolation> violations) {

    public RunEvaluation {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(status, "status");
        violations = ReadingEvaluation.immutableCopy(violations);
    }
}
