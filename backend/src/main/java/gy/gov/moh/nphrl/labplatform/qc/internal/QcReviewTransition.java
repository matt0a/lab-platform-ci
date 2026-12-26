package gy.gov.moh.nphrl.labplatform.qc.internal;

/** How one evaluation or review step moved a run's {@link QcReviewState} (plan S2.3a). */
public enum QcReviewTransition {
    /** The review state did not change. */
    UNCHANGED,
    /** NONE to OPEN: the run became rejected. */
    OPENED,
    /**
     * CLOSED to OPEN: the evaluation found a reject rule the run did not have after it was closed. The hook for
     * S2.3b's {@code QcRunReopened} event; the earlier review history is kept.
     */
    REOPENED,
    /** OPEN to NONE: a later reading changed the pattern and the run is no longer rejected. */
    CLEARED,
    /** OPEN to CLOSED: a corrective action closed the review. */
    CLOSED
}
