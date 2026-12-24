package gy.gov.moh.nphrl.labplatform.accessioning.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;

/**
 * Body of {@code POST /api/v1/samples}. Messages are fixed texts (never the submitted value), and
 * {@link #toString()} leaves out the patient code and the accession number.
 */
@Schema(
        name = "RegisterSampleRequest",
        description = "A sample to register, with its coded patient: an existing patient's code (reused), or no code"
                + " for a new patient (a code is generated)",
        requiredProperties = {"department", "sex", "ageBand", "region", "receivedAt"})
record RegisterSampleRequest(
        @Schema(description = "Department code, e.g. serology", maxLength = 64)
        @NotBlank(message = "is required")
        @Size(max = 64, message = "is too long")
        String department,

        @Schema(
                description = "Accession number NPHRL-YYMMDD-NNNN; leave out to have one generated for the day the"
                        + " sample was received (Guyana time)",
                pattern = "^NPHRL-[0-9]{6}-[0-9]{4}$",
                types = {"string", "null"})
        @Pattern(regexp = "NPHRL-[0-9]{6}-[0-9]{4}", message = "must look like NPHRL-YYMMDD-NNNN")
        String accessionNo,

        @Schema(
                description = "Coded patient, e.g. P-7F3K9Q (never a name). Leave empty to create a new patient; a code"
                        + " will be generated and returned. A supplied code must belong to a registered patient with"
                        + " the same sex, age band and region, or be new.",
                pattern = "^(P-[2-9A-HJKMNP-Z]{6})?$",
                types = {"string", "null"})
        @Pattern(
                regexp = "(P-[2-9A-HJKMNP-Z]{6})?",
                message = "must look like P-XXXXXX (capital letters and digits, without 0, 1, I, L and O), or be"
                        + " left empty for a new patient")
        String patientCode,

        @Schema(
                description = "F, M or U (unknown)",
                allowableValues = {"F", "M", "U"})
        @NotNull(message = "is required")
        @Pattern(regexp = "[FMU]", message = "must be F, M or U")
        String sex,

        @Schema(
                description = "Age band in years",
                allowableValues = {"0-4", "5-14", "15-24", "25-34", "35-44", "45-54", "55-64", "65+"})
        @NotNull(message = "is required")
        @Pattern(
                regexp = "0-4|5-14|15-24|25-34|35-44|45-54|55-64|65\\+",
                message = "must be one of 0-4, 5-14, 15-24, 25-34, 35-44, 45-54, 55-64, 65+")
        String ageBand,

        @Schema(description = "Guyana administrative region, 1-10", minimum = "1", maximum = "10")
        @NotNull(message = "is required")
        @Min(value = 1, message = "must be a region from 1 to 10")
        @Max(value = 10, message = "must be a region from 1 to 10")
        Integer region,

        @Schema(
                description = "When the sample was collected (ISO-8601 with offset); not after receivedAt",
                types = {"string", "null"},
                format = "date-time")
        Instant collectedAt,

        @Schema(description = "When the laboratory received the sample (ISO-8601 with offset)", format = "date-time")
        @NotNull(message = "is required")
        Instant receivedAt,

        @Schema(
                description = "ROUTINE (default) or URGENT",
                allowableValues = {"ROUTINE", "URGENT"},
                types = {"string", "null"})
        @Pattern(regexp = "ROUTINE|URGENT", message = "must be ROUTINE or URGENT")
        String priority,

        @Schema(
                description = "Code of the facility that sent the sample (GET /api/v1/facilities), e.g. NARH. Required"
                        + " in departments with facilityRequired (Microbiology), optional elsewhere; must be an active"
                        + " facility.",
                maxLength = 32,
                types = {"string", "null"})
        @Size(max = 32, message = SampleService.FACILITY_NOT_LISTED)
        String facilityCode) {

    @Override
    public String toString() {
        return "RegisterSampleRequest[department=" + department + ", patientCode=******, accessionNo=******]";
    }
}
