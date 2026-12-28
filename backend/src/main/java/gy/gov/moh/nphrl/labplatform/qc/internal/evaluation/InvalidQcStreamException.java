package gy.gov.moh.nphrl.labplatform.qc.internal.evaluation;

/**
 * The QC stream can't be evaluated: a lot is misconfigured (e.g. a target SD of 0 or less, lab-qc-statistics W15) or
 * a reading is incomplete. Nothing is evaluated when this is thrown. Messages name lots and readings by id only; QC
 * data carries no patient identifiers.
 */
public class InvalidQcStreamException extends IllegalArgumentException {

    public InvalidQcStreamException(String message) {
        super(message);
    }
}
