package gy.gov.moh.nphrl.labplatform.qc;

/** Whether the stored QC readings have been evaluated (plan S2.3b). Only {@link #READY} may be read as complete. */
public enum QcPreparationState {

    /** The backfill has not finished yet: at startup, during a data load, or while it retries. */
    PREPARING,

    /** Every stored reading has been evaluated. */
    READY,

    /** The backfill ran out of quick retries. It keeps trying less often, and stays unavailable until a pass succeeds. */
    FAILED,

    /** The backfill is switched off (test databases only), so stored readings may never be evaluated. */
    DISABLED
}
