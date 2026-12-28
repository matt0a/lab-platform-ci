package gy.gov.moh.nphrl.labplatform.qc.internal;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * A run or reading recorded by the QC evaluation service, and the evaluation of the test's complete history that
 * followed in the same transaction.
 *
 * @param readingIds the readings this write created, in request order
 */
public record QcWriteResult(UUID runId, List<UUID> readingIds, QcEvaluationOutcome evaluation) {

    public QcWriteResult {
        Objects.requireNonNull(runId, "runId");
        readingIds = List.copyOf(readingIds);
        Objects.requireNonNull(evaluation, "evaluation");
    }
}
