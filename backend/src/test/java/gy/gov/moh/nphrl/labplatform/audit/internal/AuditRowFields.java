package gy.gov.moh.nphrl.labplatform.audit.internal;

import java.util.Set;

/**
 * The exact fields of one row of the audit log page (schema {@code AuditEvent}), in one place for every test that pins
 * them: {@code AuditEventsApiIT} (each row of a live answer) and {@code OpenApiSpecIT} (the schema's properties and its
 * required list). A step that adds a field to the row changes this constant, and the pins stay exact.
 *
 * <p>Main-application plan M3.7a (erratum F3) added {@code actorKind}. Metadata only, never the {@code diff} or an
 * id that links a row to its record (register item 118).
 */
public final class AuditRowFields {

    public static final Set<String> FIELDS =
            Set.of("occurredAt", "actor", "actorKind", "action", "entityType", "department");

    private AuditRowFields() {}
}
