package gy.gov.moh.nphrl.labplatform.qc.internal;

/**
 * The side of a {@link ControlType#LIMIT} control's fixed kit limit ({@code qc_lot.limit_side}, V31; plan S3.13 U4a,
 * D107). The kit's words are "below" and "above", so a reading exactly on the limit is outside it.
 */
public enum LimitSide {
    /** The reading must be strictly below the limit ({@code value < limit}), e.g. a negative control. */
    BELOW,
    /** The reading must be strictly above the limit ({@code value > limit}), e.g. a positive control. */
    ABOVE
}
