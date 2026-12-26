package gy.gov.moh.nphrl.labplatform.qc.internal;

/**
 * Kind of QC control ({@code qc_lot.control_type}, copied to {@code qc_measurement.control_type}). Code that branches
 * on it uses an exhaustive {@code switch}, so a new type cannot fall silently into another type's branch.
 */
public enum ControlType {
    /** A control level with target mean and SD: z-scores and Westgard rules (Haem/Chem). */
    NUMERIC,
    /** A kit control that must give its expected coded reading, e.g. POS (Serology). */
    CATEGORICAL,
    /**
     * A control level whose value must lie strictly below or strictly above one fixed kit limit, with no mean, SD or
     * z-score (Serology HIV Ag/Ab ELISA, V31, D107).
     */
    LIMIT
}
