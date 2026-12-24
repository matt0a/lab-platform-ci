package gy.gov.moh.nphrl.labplatform.qc.internal;

/** Review life cycle of a QC run ({@code qc_run.review_state}, V11, plan S2.3a), separate from its derived status. */
public enum QcReviewState {
    /** No review needed: the run is not rejected and has never been closed. */
    NONE,
    /** The run is {@link QcRunStatus#REJECTED} and needs a corrective action. */
    OPEN,
    /**
     * A corrective action closed the review. It stays closed if the run later stops being rejected, and reopens if
     * the evaluation finds a reject rule the run did not have.
     */
    CLOSED
}
