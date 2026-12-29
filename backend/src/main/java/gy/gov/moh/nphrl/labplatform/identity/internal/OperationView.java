package gy.gov.moh.nphrl.labplatform.identity.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

/**
 * An operation as the API shows it to its own user (plan step S1.13b): metadata only, never a payload, an accession
 * number or a patient code.
 *
 * @param key the operation key (send it as the create's {@code Idempotency-Key})
 * @param kind {@code sample} or {@code result}
 * @param department department code
 * @param status {@code ISSUED}, {@code COMPLETED} or {@code ABANDONED}
 * @param active true while the save is ISSUED and its lease has not lapsed (main-application plan M1.5a): the window
 *     holding it is still trying it, on the database's clock
 * @param statusCode the stored HTTP status of the completed create; null unless COMPLETED
 * @param resource the created record; null unless COMPLETED and the caller may read it there
 */
@Schema(
        name = "Operation",
        description = "A save operation of the signed-in user: its key, what it creates, where, and its outcome."
                + " Metadata only (no payloads or identifiers).",
        requiredProperties = {
            "key",
            "kind",
            "department",
            "status",
            "active",
            "issuedAt",
            "resolvedAt",
            "acknowledgedAt",
            "statusCode",
            "resource"
        })
record OperationView(
        @Schema(description = "The operation key; send it as the Idempotency-Key of the create", format = "uuid")
        UUID key,

        @Schema(allowableValues = {"sample", "result", "qc_run", "qc_corrective_action"})
        String kind,

        @Schema(description = "Department code") String department,

        @Schema(
                allowableValues = {"ISSUED", "COMPLETED", "ABANDONED"},
                description = "ISSUED: no create has committed yet. COMPLETED: a create committed (see statusCode and"
                        + " resource). ABANDONED: cancelled before any create committed; final.")
        String status,

        @Schema(
                description = "True while the save is ISSUED and the window holding it is still trying it (on the"
                        + " server's clock)")
        boolean active,

        @Schema(description = "When the key was issued") Instant issuedAt,

        @Schema(
                types = {"string", "null"},
                format = "date-time",
                description = "When it became COMPLETED or ABANDONED")
        Instant resolvedAt,

        @Schema(
                types = {"string", "null"},
                format = "date-time",
                description = "When its outcome was acknowledged")
        Instant acknowledgedAt,

        @Schema(
                types = {"integer", "null"},
                description = "HTTP status of the completed create (what a retry with this key answers)")
        Integer statusCode,

        @Schema(
                types = {"object", "null"},
                description = "The created record, when COMPLETED and you may read it")
        Resource resource) {

    /**
     * The record a completed operation created.
     *
     * @param kind {@code sample} or {@code result}
     * @param id its internal id (never an accession number)
     * @param href {@code /api/v1/samples/{id}} or {@code /api/v1/results/{id}}
     */
    @Schema(
            name = "OperationResource",
            description = "The record a completed operation created",
            requiredProperties = {"kind", "id", "href"})
    record Resource(
            @Schema(allowableValues = {"sample", "result", "qc_run", "qc_corrective_action"})
            String kind,

            @Schema(format = "uuid") UUID id,

            @Schema(
                    description = "Path of the record, e.g. /api/v1/samples/{id}, /api/v1/qc/runs/{id} or"
                            + " /api/v1/qc/corrective-actions/{id}")
            String href) {}

    @Override
    public String toString() {
        return "OperationView[key=******, kind=" + kind + ", status=" + status + "]";
    }
}
