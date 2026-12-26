package gy.gov.moh.nphrl.labplatform.results.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.JsonNode;

/**
 * Body of {@code POST /api/v1/results}. The client sends codes and the form version it rendered, never internal
 * ids (plan §2.3). {@link #toString()} leaves out the accession number and the attributes.
 */
@Schema(
        name = "EnterResultRequest",
        description = "A result for one test of a registered sample",
        requiredProperties = {"department", "accessionNo", "test", "formSchemaVersion", "attributes"})
record EnterResultRequest(
        @Schema(description = "Department code, e.g. serology", maxLength = 64)
        @NotBlank(message = "is required")
        @Size(max = 64, message = "is too long")
        String department,

        @Schema(
                description = "Accession number of the sample, NPHRL-YYMMDD-NNNN",
                pattern = "^NPHRL-[0-9]{6}-[0-9]{4}$")
        @NotNull(message = "is required")
        @Pattern(regexp = "NPHRL-[0-9]{6}-[0-9]{4}", message = "must look like NPHRL-YYMMDD-NNNN")
        String accessionNo,

        @Schema(description = "Test code, e.g. dengue_igm", maxLength = 64)
        @NotBlank(message = "is required")
        @Size(max = 64, message = "is too long")
        String test,

        @Schema(description = "The form version the result was entered on (from GET form-schema)", minimum = "1")
        @NotNull(message = "is required")
        @Min(value = 1, message = "must be 1 or more")
        Integer formSchemaVersion,

        @Schema(
                implementation = Object.class,
                types = {"object"},
                additionalProperties = Schema.AdditionalPropertiesValue.TRUE,
                description = "The form fields, validated against the form version's JSON Schema")
        @NotNull(message = "is required")
        JsonNode attributes) {

    @Override
    public String toString() {
        return "EnterResultRequest[department=" + department + ", test=" + test + ", formSchemaVersion="
                + formSchemaVersion + ", accessionNo=******, attributes=******]";
    }
}
