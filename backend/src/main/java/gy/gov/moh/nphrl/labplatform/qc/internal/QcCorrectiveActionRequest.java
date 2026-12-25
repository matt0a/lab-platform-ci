package gy.gov.moh.nphrl.labplatform.qc.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Body of {@code POST /api/v1/qc/runs/{id}/corrective-actions} (plan S2.6b). Messages are fixed texts (never the
 * submitted value).
 *
 * @param action what was done about the rejected run, in plain text
 */
@Schema(
        name = "QcCorrectiveActionRequest",
        description = "What was done about a rejected QC run",
        requiredProperties = {"action"})
record QcCorrectiveActionRequest(
        @Schema(
                description = "What was done, in plain text, e.g. Recalibrated the analyser and re-ran the controls;"
                        + " within limits. QC information only. Do not enter patient names, contact details, patient"
                        + " codes or accession numbers. Tabs and line breaks are allowed; other control characters,"
                        + " invisible formatting characters and Unicode line or paragraph separators are not.",
                minLength = 1,
                maxLength = QcCorrectiveAction.MAX_LENGTH)
        @NotBlank(message = "is required")
        @Size(max = QcCorrectiveAction.MAX_LENGTH, message = "must be at most 1000 characters")
        String action) {

    /** Leaves out the text. */
    @Override
    public String toString() {
        return "QcCorrectiveActionRequest[action=******]";
    }
}
