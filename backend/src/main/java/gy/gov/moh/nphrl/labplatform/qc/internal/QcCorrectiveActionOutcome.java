package gy.gov.moh.nphrl.labplatform.qc.internal;

import java.util.Objects;
import java.util.UUID;

/**
 * A corrective action recorded by {@link QcEvaluationService#recordCorrectiveAction} (plan S2.6b) and what it did to
 * its run (review OPEN to CLOSED).
 */
public record QcCorrectiveActionOutcome(UUID correctiveActionId, QcRunChange change) {

    public QcCorrectiveActionOutcome {
        Objects.requireNonNull(correctiveActionId, "correctiveActionId");
        Objects.requireNonNull(change, "change");
    }
}
