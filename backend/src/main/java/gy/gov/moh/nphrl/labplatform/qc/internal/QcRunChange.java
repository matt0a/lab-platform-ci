package gy.gov.moh.nphrl.labplatform.qc.internal;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * What one QC write did to one run: its derived status and review state before and after, the review transition,
 * and the reject rules the run gained (rules none of its stored readings carried before). S2.3b turns these into
 * events: {@code QcRunRejectRulesAdded} when {@link #rejectRulesAdded()} is not empty, {@code QcRunReopened} on
 * {@link QcReviewTransition#REOPENED}. No patient data: QC carries none.
 */
public record QcRunChange(
        UUID runId,
        QcRunStatus previousStatus,
        QcRunStatus status,
        QcReviewState previousReview,
        QcReviewState review,
        QcReviewTransition transition,
        Set<QcViolation> rejectRulesAdded) {

    public QcRunChange {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(previousStatus, "previousStatus");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(previousReview, "previousReview");
        Objects.requireNonNull(review, "review");
        Objects.requireNonNull(transition, "transition");
        EnumSet<QcViolation> copy = EnumSet.noneOf(QcViolation.class);
        copy.addAll(Objects.requireNonNull(rejectRulesAdded, "rejectRulesAdded"));
        rejectRulesAdded = Collections.unmodifiableSet(copy);
    }
}
