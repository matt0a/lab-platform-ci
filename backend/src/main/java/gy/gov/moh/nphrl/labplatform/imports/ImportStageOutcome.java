package gy.gov.moh.nphrl.labplatform.imports;

/**
 * How an upload ended when it was recorded (main-application plan 5c (j), {@link ImportBatchStaged}): the state the
 * load was created in.
 */
public enum ImportStageOutcome {
    /** Staged with at least one {@code NEW} row: it may be accepted. */
    STAGED,
    /** Staged with no {@code NEW} row: final, nothing to accept (plan 5c (g)). */
    NOTHING_TO_LOAD,
    /** The file was refused (by the reader, or as {@code SAME_FILE}): final, no rows (plan 5c (c), (e); S5.10a). */
    REFUSED
}
