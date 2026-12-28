package gy.gov.moh.nphrl.labplatform.qc.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * One control reading of a QC run (plan S2.6a): the lot read and its value. Also the body of
 * {@code POST /api/v1/qc/runs/{id}/readings}, which adds a missing level to a run.
 *
 * @param value a number for a numeric or limit control level (S3.13 U4a5); a coded reading such as {@code POS} for a
 *     kit control
 */
@Schema(
        name = "QcReadingRequest",
        description = "One control reading: the lot (from GET /api/v1/qc/lots) and the value read",
        requiredProperties = {"lotId", "value"})
record QcReadingRequest(
        @Schema(description = "The control lot read (a level or a kit control of the run's test)", format = "uuid")
        @NotNull(message = "is required")
        UUID lotId,

        @Schema(
                implementation = Object.class,
                types = {"number", "string"},
                description = "A number for a numeric control level (in the test's unit) or a limit control (in its"
                        + " lot's unit, e.g. 0.840 OD for the HIV Ag/Ab ELISA's antigen positive control); a coded"
                        + " reading such as POS or NEG for a kit control")
        @NotNull(message = "is required")
        JsonNode value) {

    /** A JSON {@code null} value is a missing value ("is required"), not a value of the wrong kind. */
    QcReadingRequest {
        value = value == null || value.isNull() ? null : value;
    }
}
