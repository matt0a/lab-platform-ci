package gy.gov.moh.nphrl.labplatform.identity;

/**
 * What kind of patient-level read an audit row records (main-application plan, section 5d, part (a); step M4.5). A read
 * is patient-level when its answer shows a patient identifier (today a patient code or an accession number). Each kind
 * is one {@code audit_event.action} of the same name, listed in the table {@code audit_read_action}, and has its row in
 * {@link ReadAudited}'s per-kind table (which components it requires and which must be null).
 *
 * <p>A later stage adds its own kind here together with its row in that table, its audit action, its category and its
 * {@code INSERT} into {@code audit_read_action} (stage 5's {@code IMPORT_ROWS_VIEWED}).
 */
public enum ReadKind {
    /** One sample was shown ({@code GET /api/v1/samples/{id}}). */
    SAMPLE_VIEWED,
    /** A sample was looked up by its accession number ({@code POST /api/v1/samples/lookup}), found or not. */
    SAMPLE_LOOKED_UP,
    /** One page of a department's results was listed ({@code GET /api/v1/results}). */
    RESULTS_LISTED,
    /** One result was shown ({@code GET /api/v1/results/{id}}). */
    RESULT_VIEWED
}
