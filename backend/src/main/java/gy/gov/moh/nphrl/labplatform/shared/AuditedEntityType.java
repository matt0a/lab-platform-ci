package gy.gov.moh.nphrl.labplatform.shared;

/**
 * The kind of record an audited answer shows (main-application plan, section 5d, part (c); step M4.5a): what
 * {@link AuditedRecord#auditedEntityType()} and {@link AuditedPage#auditedParentType()} return, and what
 * {@code identity.ReadKind} expects for each kind of read. Stage 5 adds {@code IMPORT_BATCH} and {@code IMPORT_ROW}.
 */
public enum AuditedEntityType {
    /** A sample. */
    SAMPLE,
    /** A result. */
    RESULT
}
