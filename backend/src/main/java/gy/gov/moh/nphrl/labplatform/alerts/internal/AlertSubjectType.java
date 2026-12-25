package gy.gov.moh.nphrl.labplatform.alerts.internal;

/** What an alert is about ({@code alert_event.subject_type}, V25, plan S3.3). */
public enum AlertSubjectType {

    /** A QC run (S3.3): {@code qc_run_id} is set. */
    QC_RUN,

    /** A result (S3b.11): {@code result_id} is set. Raised for a culture with a CRE isolate (rule {@code CRE}). */
    RESULT
}
