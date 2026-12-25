package gy.gov.moh.nphrl.labplatform.results.internal;

import gy.gov.moh.nphrl.labplatform.shared.AuditedEntityType;
import gy.gov.moh.nphrl.labplatform.shared.AuditedRecord;
import gy.gov.moh.nphrl.labplatform.shared.PatientIdentifier;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * One result as the API returns it. {@link #toString()} leaves out the accession number and values.
 *
 * <p>An identified record (main-application plan, section 5d, step M4.6): its accession number carries
 * {@link PatientIdentifier}, so the detail and the list answer it only inside an audited answer, and it states its own
 * audit facts ({@link AuditedRecord}: its id, {@code RESULT}, its department's code). The create answers it to its own
 * caller without a read audit ({@code @ReadAuditExempt} on {@code createResult}).
 */
@Schema(
        name = "Result",
        description = "One test result",
        requiredProperties = {
            "id",
            "department",
            "accessionNo",
            "test",
            "testName",
            "resultType",
            "unit",
            "formSchemaVersion",
            "valueNumeric",
            "valueText",
            "interpretation",
            "flags",
            "attributes",
            "status",
            "receivedAt",
            "enteredAt",
            "releasedAt"
        })
record ResultResponse(
        UUID id,
        @Schema(description = "Department code") String department,

        @Schema(description = "Accession number of the sample") @PatientIdentifier
        String accessionNo,

        @Schema(description = "Test code, e.g. glucose") String test,
        @Schema(description = "Test display name") String testName,

        @Schema(allowableValues = {"numeric", "qualitative"})
        String resultType,

        @Schema(
                types = {"string", "null"},
                description = "Unit of valueNumeric for numeric tests")
        String unit,

        @Schema(minimum = "1", description = "Form version the result was entered on")
        int formSchemaVersion,

        @Schema(
                types = {"number", "null"},
                description = "Measured value (numeric tests), index value or titre denominator (qualitative tests)")
        BigDecimal valueNumeric,

        @Schema(types = {"string", "null"}) String valueText,

        @Schema(
                types = {"string", "null"},
                description = "Coded interpretation, e.g. POS")
        String interpretation,

        @Schema(
                description = "Abnormal flags from the reference and critical ranges: LOW, HIGH, CRITICAL_LOW or"
                        + " CRITICAL_HIGH; empty when within range")
        List<String> flags,

        @Schema(
                implementation = Object.class,
                types = {"object"},
                additionalProperties = Schema.AdditionalPropertiesValue.TRUE,
                description = "The form fields as entered")
        JsonNode attributes,

        @Schema(allowableValues = {"ENTERED", "VERIFIED"}) String status,

        @Schema(description = "When the sample was received")
        Instant receivedAt,

        Instant enteredAt,

        @Schema(
                types = {"string", "null"},
                format = "date-time")
        Instant releasedAt,

        @Schema(
                types = {"string", "null"},
                format = "uuid",
                description = "The event that recorded this entry: ask GET /api/v1/projections/{eventId} whether the"
                        + " figures include it yet. Null for a result loaded without an event")
        UUID eventId)
        implements AuditedRecord {

    @Override
    public UUID auditedEntityId() {
        return id;
    }

    @Override
    public AuditedEntityType auditedEntityType() {
        return AuditedEntityType.RESULT;
    }

    @Override
    public String auditedDepartmentCode() {
        return department;
    }

    @Override
    public String toString() {
        return "ResultResponse[id=" + id + ", department=" + department + ", test=" + test + "]";
    }
}
