package gy.gov.moh.nphrl.labplatform.qc.internal;

import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;

/**
 * Body of {@code POST /api/v1/qc/runs} (plan S2.6a): one analytical run of a test with its control readings (every
 * control level, or every kit control). Every reading is measured at {@code runAt}. QC data carries no patient data.
 */
@Schema(
        name = "CreateQcRunRequest",
        description = "A QC run of one test with its control readings",
        requiredProperties = {"department", "testCode", "runAt", "readings"})
record CreateQcRunRequest(
        @Schema(description = "Department code, e.g. haem-chem", maxLength = 64)
        @NotBlank(message = "is required")
        @Size(max = 64, message = "is too long")
        String department,

        @Schema(description = "Test code, e.g. glucose", maxLength = 64)
        @NotBlank(message = "is required")
        @Size(max = 64, message = "is too long")
        String testCode,

        @Schema(
                description = "When the run was performed (ISO-8601 with offset); every lot must be in use then",
                format = "date-time")
        @NotNull(message = "is required")
        Instant runAt,

        @ArraySchema(
                arraySchema =
                        @Schema(
                                description =
                                        "One reading per control level (numeric or limit control) or kit" + " control"),
                minItems = 1,
                maxItems = CreateQcRunRequest.MAX_READINGS)
        @NotNull(message = "is required")
        @Size(min = 1, max = CreateQcRunRequest.MAX_READINGS, message = "must contain 1 to 9 control readings")
        List<@Valid @NotNull(message = "is required") QcReadingRequest> readings) {

    /** Most control readings in one run (a lot's level is 1 to 9). */
    static final int MAX_READINGS = 9;
}
