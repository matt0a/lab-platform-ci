package gy.gov.moh.nphrl.labplatform.qc.internal;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * The side of a limit control's kit limit as the API writes it (S3.13 U4a5, D107): {@code below} or {@code above}. A
 * schema of its own ({@code QcLimitSide}), so a nullable property can refer to it ({@code anyOf} with {@code null}) and
 * the generated client types it as {@code "below" | "above"}.
 */
@Schema(
        name = "QcLimitSide",
        enumAsRef = true,
        description = "The side of a kit limit a valid reading lies on: strictly below or strictly above it (a reading"
                + " on the limit is outside it)")
enum ApiLimitSide {
    @JsonProperty("below")
    BELOW,

    @JsonProperty("above")
    ABOVE;

    static ApiLimitSide of(LimitSide side) {
        return switch (side) {
            case BELOW -> BELOW;
            case ABOVE -> ABOVE;
        };
    }
}
