package gy.gov.moh.nphrl.labplatform.qc.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A QC run as the API returns it (plan S2.6a): its derived status and review state, and every control reading with
 * its z-score and the rules it broke, all as of the run's latest evaluation. QC data carries no patient data.
 */
@Schema(
        name = "QcRun",
        description = "A QC run with its control readings, their evaluation and the run's verdict",
        requiredProperties = {"id", "department", "test", "runAt", "status", "reviewState", "readings"})
record QcRunResponse(
        @Schema(format = "uuid") UUID id,
        @Schema(description = "Department code") String department,
        @Schema(description = "Test code, e.g. glucose") String test,
        @Schema(description = "When the run was performed") Instant runAt,

        @Schema(
                allowableValues = {"ACCEPTED", "WARNING", "REJECTED"},
                description = "Derived from the readings: REJECTED if a reject rule, a kit control mismatch or a"
                        + " reading outside its kit limit (KIT_LIMIT) was found, WARNING if only 1-2s, otherwise"
                        + " ACCEPTED")
        String status,

        @Schema(
                allowableValues = {"NONE", "OPEN", "CLOSED"},
                description = "NONE (no review needed), OPEN (rejected, needs a corrective action) or CLOSED (closed"
                        + " by a corrective action)")
        String reviewState,

        @Schema(description = "The control readings, by level (numeric and limit controls) then kit control")
        List<Reading> readings) {

    /** One control reading of the run. */
    @Schema(
            name = "QcReading",
            description = "One control reading and its evaluation",
            requiredProperties = {
                "id",
                "lotId",
                "lotNo",
                "controlType",
                "level",
                "controlName",
                "expectedValue",
                "valueNumeric",
                "valueText",
                "measuredAt",
                "zScore",
                "violations",
                "evaluatedAt"
            })
    record Reading(
            @Schema(format = "uuid") UUID id,
            @Schema(format = "uuid") UUID lotId,

            @Schema(description = "Manufacturer lot number of the control material")
            String lotNo,

            @Schema(
                    allowableValues = {"numeric", "categorical", "limit"},
                    description = "numeric: a control level judged by its z-score; categorical: a kit control with"
                            + " an expected coded reading; limit: a control level judged against a fixed kit limit")
            String controlType,

            @Schema(
                    types = {"integer", "null"},
                    description = "Control level of a numeric or limit control; null for a kit control")
            Integer level,

            @Schema(
                    types = {"string", "null"},
                    description = "Name of a kit or limit control, e.g. Positive control or Antigen positive control;"
                            + " null for a numeric control")
            String controlName,

            @Schema(
                    types = {"string", "null"},
                    description = "The coded reading a kit control must give, e.g. POS; null for a numeric or limit"
                            + " control")
            String expectedValue,

            @Schema(
                    types = {"number", "null"},
                    description = "Value of a numeric control (in the test's unit) or of a limit control (in its lot's"
                            + " unit, e.g. OD); null for a kit control")
            BigDecimal valueNumeric,

            @Schema(
                    types = {"string", "null"},
                    description = "Coded reading of a kit control; null for a numeric or limit control")
            String valueText,

            @Schema(description = "When the control was measured")
            Instant measuredAt,

            @Schema(
                    types = {"number", "null"},
                    description = "(value - target mean) / target SD of a numeric control, at full precision; null"
                            + " for a kit or limit control (a limit control has no target mean or SD) and while not"
                            + " yet evaluated")
            BigDecimal zScore,

            @Schema(
                    description = "Rules this reading broke: 1-2s (warning), 1-3s, 2-2s, R-4s, 4-1s, 10x,"
                            + " KIT_CONTROL_MISMATCH or KIT_LIMIT (a limit control on or beyond its kit limit); empty"
                            + " when none")
            List<String> violations,

            @Schema(
                    types = {"string", "null"},
                    format = "date-time",
                    description = "When the reading was last evaluated; null while not yet evaluated")
            Instant evaluatedAt) {}
}
