package gy.gov.moh.nphrl.labplatform.qc.internal;

/**
 * QC verdict of a run ({@code qc_run.status}), always derived by the QC evaluation (V12, plan S2.3a). Whether a
 * rejected run was dealt with is its {@link QcReviewState}, not its status.
 */
public enum QcRunStatus {
    /** No rule broken. */
    ACCEPTED,
    /** Only 1-2s (warning rule). */
    WARNING,
    /** A reject rule or a kit control mismatch; its review is OPEN until a corrective action closes it. */
    REJECTED
}
