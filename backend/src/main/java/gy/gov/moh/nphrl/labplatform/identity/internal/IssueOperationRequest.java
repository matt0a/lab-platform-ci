package gy.gov.moh.nphrl.labplatform.identity.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Body of {@code POST /api/v1/operations}. Messages are fixed texts (never the submitted value). */
@Schema(
        name = "IssueOperationRequest",
        description = "What the next save will create, and in which department",
        requiredProperties = {"kind", "department"})
record IssueOperationRequest(
        @Schema(allowableValues = {"sample", "result", "qc_run", "qc_corrective_action"})
        @NotNull(message = "is required")
        @Pattern(
                regexp = "sample|result|qc_run|qc_corrective_action",
                message = "must be sample, result, qc_corrective_action or qc_run")
        String kind,

        @Schema(description = "Department code, e.g. serology", maxLength = 64)
        @NotBlank(message = "is required")
        @Size(max = 64, message = "is too long")
        String department) {}
