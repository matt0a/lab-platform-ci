package gy.gov.moh.nphrl.labplatform.qc.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The data of one control chart (plan S2.6b): the readings of <b>one</b> numeric control lot (one level of one test,
 * never pooled with another lot or level), the lot's target mean and SD lines, and the lot's boundaries. Every value
 * is at full precision; the frontend rounds for display. QC data carries no patient data.
 *
 * <p>From S3.13 U4a5 (D107) the same data serves a limit control lot (the HIV Ag/Ab ELISA's controls): its readings
 * against the lot's one fixed kit limit ({@code kitLimit}), with no target mean or SD lines ({@code limits} null) and
 * no z-scores. A kit control lot still has no chart (400).
 */
@Schema(
        name = "QcLeveyJennings",
        description = "The readings of one control lot with their evaluation and where the lot starts and ends: for a"
                + " numeric lot (a Levey-Jennings chart) the lot's target mean and SD lines; for a limit lot (a kit"
                + " limit chart) the lot's kit limit, with no SD lines and no z-scores",
        requiredProperties = {"department", "test", "lot", "from", "to", "limits", "kitLimit", "boundaries", "points"})
record QcLeveyJenningsResponse(
        @Schema(description = "Department code") String department,
        @Schema(description = "Test code, e.g. glucose") String test,
        @Schema(description = "The control lot charted") QcLotResponse lot,

        @Schema(
                types = {"string", "null"},
                format = "date-time",
                description = "Start of the range asked for (inclusive); null for the start of the lot's readings")
        Instant from,

        @Schema(
                types = {"string", "null"},
                format = "date-time",
                description = "End of the range asked for (exclusive); null for the end of the lot's readings")
        Instant to,

        @Schema(
                types = {"object", "null"},
                description = "A numeric lot's target mean and the lines at 1, 2 and 3 target SD from it; null for a"
                        + " limit lot")
        Limits limits,

        @Schema(
                types = {"object", "null"},
                description = "A limit lot's kit limit, the one line of its chart; null for a numeric lot")
        KitLimit kitLimit,

        @Schema(
                description = "Where the lot's period of use starts and ends, with the lot of the same level in use on"
                        + " the other side, whatever the range asked for")
        List<Boundary> boundaries,

        @Schema(description = "The lot's readings in the range, in time order (measuredAt, then id)")
        List<Point> points) {

    /** The lab-set target lines of the lot (never statistics of the readings shown). */
    @Schema(
            name = "QcLeveyJenningsLimits",
            description = "Target mean and SD of the lot, and mean ± 1, 2 and 3 SD",
            requiredProperties = {"mean", "sd", "plus1Sd", "minus1Sd", "plus2Sd", "minus2Sd", "plus3Sd", "minus3Sd"})
    record Limits(
            @Schema(description = "Target mean") BigDecimal mean,
            @Schema(description = "Target SD") BigDecimal sd,
            @Schema(description = "mean + 1 SD") BigDecimal plus1Sd,
            @Schema(description = "mean - 1 SD") BigDecimal minus1Sd,
            @Schema(description = "mean + 2 SD") BigDecimal plus2Sd,
            @Schema(description = "mean - 2 SD") BigDecimal minus2Sd,
            @Schema(description = "mean + 3 SD") BigDecimal plus3Sd,
            @Schema(description = "mean - 3 SD") BigDecimal minus3Sd) {

        static Limits of(BigDecimal mean, BigDecimal sd) {
            return new Limits(
                    mean,
                    sd,
                    mean.add(sd),
                    mean.subtract(sd),
                    mean.add(sd.multiply(BigDecimal.TWO)),
                    mean.subtract(sd.multiply(BigDecimal.TWO)),
                    mean.add(sd.multiply(BigDecimal.valueOf(3))),
                    mean.subtract(sd.multiply(BigDecimal.valueOf(3))));
        }
    }

    /** The fixed, one-sided kit limit of a limit control lot (S3.13 U4a5, D107). */
    @Schema(
            name = "QcKitLimit",
            description = "A limit control's kit limit: a valid reading lies strictly below or strictly above the"
                    + " value (a reading on the limit is outside it)",
            requiredProperties = {"side", "value"})
    record KitLimit(
            @Schema(description = "The side of the limit a valid reading lies on")
            ApiLimitSide side,

            @Schema(description = "The limit, in the lot's unit, e.g. 0.900 OD")
            BigDecimal value) {}

    /** One end of the lot's period of use. */
    @Schema(
            name = "QcLotBoundary",
            description = "Where the charted lot starts (STARTED) or stops (ENDED) being used, and the lot of the same"
                    + " level on the other side of that boundary, if any",
            requiredProperties = {"at", "kind", "otherLotId", "otherLotNo"})
    record Boundary(
            @Schema(description = "When the lot starts or stops being used")
            Instant at,

            @Schema(allowableValues = {"STARTED", "ENDED"}) String kind,

            @Schema(
                    types = {"string", "null"},
                    format = "uuid",
                    description = "The lot of the same level used before (STARTED) or after (ENDED) this one; null if"
                            + " none")
            UUID otherLotId,

            @Schema(
                    types = {"string", "null"},
                    description = "Its manufacturer lot number; null if none")
            String otherLotNo) {}

    /** One reading of the lot with its evaluation and its run's verdict and review. */
    @Schema(
            name = "QcLeveyJenningsPoint",
            description = "One control reading: its value, its z-score against a numeric lot's targets (null for a"
                    + " limit lot), the rules it broke, and its run's verdict, review and corrective actions",
            requiredProperties = {
                "readingId",
                "runId",
                "measuredAt",
                "value",
                "zScore",
                "violations",
                "runStatus",
                "reviewState",
                "reopened",
                "correctiveActions"
            })
    record Point(
            @Schema(format = "uuid") UUID readingId,
            @Schema(format = "uuid") UUID runId,

            @Schema(description = "When the control was measured (the x-axis)")
            Instant measuredAt,

            @Schema(description = "The value read, in the test's unit (a numeric lot) or the lot's unit (a limit lot)")
            BigDecimal value,

            @Schema(
                    types = {"number", "null"},
                    description = "(value - target mean) / target SD of a numeric lot's reading, at full precision;"
                            + " null for a limit lot's reading (no target mean or SD)")
            BigDecimal zScore,

            @Schema(
                    description = "Rules this reading broke: 1-2s (warning), 1-3s, 2-2s, R-4s, 4-1s or 10x for a"
                            + " numeric control, KIT_LIMIT for a limit control on or beyond its kit limit; empty when"
                            + " none. A reading that completes a pattern carries it")
            List<String> violations,

            @Schema(
                    allowableValues = {"ACCEPTED", "WARNING", "REJECTED"},
                    description = "The run's derived status (all of its levels)")
            String runStatus,

            @Schema(
                    allowableValues = {"NONE", "OPEN", "CLOSED"},
                    description = "The run's review: NONE, OPEN (rejected, needs a corrective action) or CLOSED")
            String reviewState,

            @Schema(
                    description =
                            "True when the run's review is OPEN again after a corrective action closed it (a later"
                                    + " reading added a reject rule); its earlier actions are in correctiveActions")
            boolean reopened,

            @Schema(description = "The run's corrective actions, oldest first; empty when none")
            List<QcCorrectiveActionResponse> correctiveActions) {}
}
