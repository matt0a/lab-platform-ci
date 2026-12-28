package gy.gov.moh.nphrl.labplatform.identity;

import gy.gov.moh.nphrl.labplatform.shared.AuditedEntityType;

/**
 * What kind of patient-level read an audit row records (main-application plan, section 5d, parts (a) and (c); steps
 * M4.5 and M4.5a). A read is patient-level when its answer shows a patient identifier (today a patient code or an
 * accession number). Each kind is one {@code audit_event.action} of the same name, listed in the table
 * {@code audit_read_action}, and has its row in {@link ReadAudited}'s per-kind table (which components it requires and
 * which must be null).
 *
 * <p><b>What each kind expects</b> of the answer it audits (M4.5a): a detail kind, answered by
 * {@link ReadAudit#detail}, expects one record of {@link #entityType()}; a list kind, answered by
 * {@link ReadAudit#list}, expects items of {@link #itemType()} and a parent of {@link #parentType()}, or none.
 *
 * <p>A later stage adds its own kind here together with its row in that table, its audit action, its category and its
 * {@code INSERT} into {@code audit_read_action} (stage 5's {@code IMPORT_ROWS_VIEWED}: items {@code IMPORT_ROW}, parent
 * {@code IMPORT_BATCH}).
 */
public enum ReadKind {
    /** One sample was shown ({@code GET /api/v1/samples/{id}}). */
    SAMPLE_VIEWED(AuditedEntityType.SAMPLE, null, null),
    /** A sample was looked up by its accession number ({@code POST /api/v1/samples/lookup}), found or not. */
    SAMPLE_LOOKED_UP(AuditedEntityType.SAMPLE, null, null),
    /** One page of a department's results was listed ({@code GET /api/v1/results}). */
    RESULTS_LISTED(null, AuditedEntityType.RESULT, null),
    /** One result was shown ({@code GET /api/v1/results/{id}}). */
    RESULT_VIEWED(AuditedEntityType.RESULT, null, null);

    private final AuditedEntityType entityType;
    private final AuditedEntityType itemType;
    private final AuditedEntityType parentType;

    ReadKind(AuditedEntityType entityType, AuditedEntityType itemType, AuditedEntityType parentType) {
        this.entityType = entityType;
        this.itemType = itemType;
        this.parentType = parentType;
    }

    /** For a detail kind, the kind of the one record its answer shows; null for a list kind. */
    public AuditedEntityType entityType() {
        return entityType;
    }

    /** For a list kind, the kind of its items; null for a detail kind. */
    public AuditedEntityType itemType() {
        return itemType;
    }

    /** For a list kind with a parent, the parent's kind; null for a list kind without one and for a detail kind. */
    public AuditedEntityType parentType() {
        return parentType;
    }

    /** Whether this kind audits a page ({@link ReadAudit#list}) rather than one record ({@link ReadAudit#detail}). */
    public boolean isList() {
        return itemType != null;
    }
}
