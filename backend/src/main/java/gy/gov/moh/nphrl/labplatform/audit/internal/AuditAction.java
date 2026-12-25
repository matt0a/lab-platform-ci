package gy.gov.moh.nphrl.labplatform.audit.internal;

/**
 * Every action the audit log records ({@code audit_event.action}). {@link AuditLog} writes only these (its insert
 * methods take this type, so a new audited event cannot be added without listing its action here), and the audit log
 * page filters by them (plan S3.5): the {@code action} query parameter accepts exactly these names.
 */
enum AuditAction {
    /** A sample was registered (accessioning, S1.8). */
    SAMPLE_REGISTERED,
    /** A result was entered (results, S1.8). */
    RESULT_RECORDED,
    /** A QC reading was saved (qc, S2.3b). */
    QC_MEASUREMENT_RECORDED,
    /** A QC run gained reject rules (qc, S2.3b). */
    QC_RUN_REJECT_RULES_ADDED,
    /** A closed QC run was reopened (qc, S2.3b). */
    QC_RUN_REOPENED,
    /** A QC run stopped being rejected (qc, S2.6a). */
    QC_RUN_REJECTION_CLEARED,
    /** A corrective action closed a rejected QC run (qc, S2.6b). */
    QC_CORRECTIVE_ACTION_RECORDED,
    /** A recipient acknowledged a notification (alerts, S3.3). */
    NOTIFICATION_ACKNOWLEDGED,
    /** An export file was generated (exports, S3.1). */
    EXPORT_CREATED,
    /** A session lifetime started (identity, main-application plan M3.10). */
    SIGNED_IN,
    /**
     * A session lifetime ended, with its reason (identity, main-application plan M3.10): by the session's user, or by
     * the reaper as a system event with the source {@code session-reaper}.
     */
    SIGNED_OUT,
    /** One sample was shown (identity's {@code ReadAudit}, main-application plan M4.5). */
    SAMPLE_VIEWED,
    /** A sample was looked up by accession number, found or not (M4.5); the number is never recorded. */
    SAMPLE_LOOKED_UP,
    /** One page of a department's results was listed (M4.5). */
    RESULTS_LISTED,
    /** One result was shown (M4.5). */
    RESULT_VIEWED,
    /**
     * Old audit rows were purged (main-application plan M4.2). Written only by the database function
     * {@code labplatform_audit_purge}, never by {@link AuditLog}: entity type {@code AUDIT_LOG}, no actor, no
     * department, {@code diff} {@code {"category", "cutoff", "rows", "source": "audit-purge"}}.
     */
    AUDIT_PURGED
}
