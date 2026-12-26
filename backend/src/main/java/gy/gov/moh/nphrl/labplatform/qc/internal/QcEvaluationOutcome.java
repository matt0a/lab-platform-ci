package gy.gov.moh.nphrl.labplatform.qc.internal;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The result of evaluating one department and test's complete QC history (plan S2.3a): how many readings were
 * evaluated, which readings' evaluations changed (and were written), and every run whose status, review or reject
 * rules changed. An evaluation that changes nothing has empty lists and wrote nothing.
 *
 * @param changedReadingIds readings whose z-score or violations changed (or that were evaluated for the first time),
 *     in {@code (measured_at, id)} order
 * @param runChanges runs whose derived status or review state changed or that gained reject rules, in the order of
 *     each run's first reading
 */
public record QcEvaluationOutcome(
        UUID departmentId,
        UUID testDefinitionId,
        int readingsEvaluated,
        List<UUID> changedReadingIds,
        List<QcRunChange> runChanges) {

    public QcEvaluationOutcome {
        Objects.requireNonNull(departmentId, "departmentId");
        Objects.requireNonNull(testDefinitionId, "testDefinitionId");
        changedReadingIds = List.copyOf(changedReadingIds);
        runChanges = List.copyOf(runChanges);
    }

    /** The change of one run, if it changed. */
    public Optional<QcRunChange> run(UUID runId) {
        return runChanges.stream()
                .filter(change -> change.runId().equals(runId))
                .findFirst();
    }

    /** Runs reopened by this evaluation (S2.3b: one {@code QcRunReopened} each). */
    public List<UUID> reopenedRunIds() {
        return runChanges.stream()
                .filter(change -> change.transition() == QcReviewTransition.REOPENED)
                .map(QcRunChange::runId)
                .toList();
    }
}
