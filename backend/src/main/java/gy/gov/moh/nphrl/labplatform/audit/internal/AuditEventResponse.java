package gy.gov.moh.nphrl.labplatform.audit.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/**
 * One row of the audit log page (plan S3.5, D55): metadata only. Deliberately no {@code diff}, no values, no entity id
 * and no event id: nothing that could lead to a patient, a patient code or an accession number. The page's cursors carry
 * the audit row's own id: a key generated for the audit row (a UUIDv7, random apart from its time), not the entity id
 * or the event id, and accepted by no endpoint (M1-U5 privacy review, note 1).
 *
 * @param actor the actor's role login; null for system actions (seed, jobs)
 * @param department the department the action concerned; null for actions outside a department
 */
@Schema(
        name = "AuditEvent",
        description = "One audited action: when, who (role login), what and where. Metadata only, never the changed"
                + " values",
        requiredProperties = {"occurredAt", "actor", "action", "entityType", "department"})
record AuditEventResponse(
        @Schema(description = "When the action happened (UTC)")
        Instant occurredAt,

        @Schema(
                types = {"string", "null"},
                description = "Role login of the user who acted, e.g. haemchem.entry; null for system actions")
        String actor,

        @Schema(description = "What happened, e.g. RESULT_RECORDED", example = "RESULT_RECORDED")
        String action,

        @Schema(description = "Kind of record affected, e.g. RESULT or SAMPLE", example = "RESULT")
        String entityType,

        @Schema(
                types = {"object", "null"},
                description = "The department the action concerned; null for actions outside a department")
        Department department) {

    /** A department by code and display name. */
    @Schema(
            name = "AuditEventDepartment",
            requiredProperties = {"code", "name"})
    record Department(
            @Schema(description = "Department code, e.g. haem-chem")
            String code,

            @Schema(description = "Display name") String name) {}
}
