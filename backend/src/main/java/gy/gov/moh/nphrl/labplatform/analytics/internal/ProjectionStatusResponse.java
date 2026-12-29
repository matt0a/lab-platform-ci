package gy.gov.moh.nphrl.labplatform.analytics.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

/**
 * Whether one saved result has reached the department's figures.
 *
 * @param eventId the {@code eventId} returned when the result was saved
 * @param status {@code PENDING} until the figures include the result, then {@code DONE}
 */
@Schema(
        name = "ProjectionStatus",
        description = "Whether one saved result has reached the department's figures",
        requiredProperties = {"eventId", "status"})
record ProjectionStatusResponse(
        UUID eventId,
        @Schema(allowableValues = {"PENDING", "DONE"}) String status) {

    static final String PENDING = "PENDING";
    static final String DONE = "DONE";
}
