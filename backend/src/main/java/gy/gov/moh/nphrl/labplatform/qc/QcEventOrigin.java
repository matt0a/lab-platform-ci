package gy.gov.moh.nphrl.labplatform.qc;

/**
 * How a QC finding came to light (plan S2.3b, Stage 3 alerts). Stage 3 raises notifications only for {@link #ENTRY}:
 * findings in stored history are audited but never announced as new problems.
 */
public enum QcEventOrigin {

    /** A reading was entered just now, and the evaluation that followed found this. */
    ENTRY,

    /** Stored readings were evaluated (the startup backfill or a re-evaluation); no new reading was entered. */
    BACKFILL
}
