package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.KitQc;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.LimitQc;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.NumericQc;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.QcTest;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * A QC lot as the QC lots lookup returns it (plan S2.6a): what a QC entry form needs to offer and check it. From S3.13
 * U4a5 (D107) a lot may also be a limit control: a control level with a name, read as a number in the unit of the
 * test's value field and judged against one fixed, one-sided kit limit (the HIV Ag/Ab ELISA's optical densities).
 */
@Schema(
        name = "QcLot",
        description = "A control lot of a test: a numeric control level with its targets, a kit control with its"
                + " expected reading, or a limit control (a level with a name) with its kit limit, unit and decimals",
        requiredProperties = {
            "id",
            "department",
            "test",
            "controlType",
            "level",
            "controlName",
            "lotNo",
            "targetMean",
            "targetSd",
            "expectedValue",
            "limitSide",
            "limitValue",
            "unit",
            "displayDecimals",
            "validFrom",
            "validTo"
        })
record QcLotResponse(
        @Schema(format = "uuid") UUID id,
        @Schema(description = "Department code") String department,
        @Schema(description = "Test code, e.g. glucose") String test,

        @Schema(
                allowableValues = {"numeric", "categorical", "limit"},
                description = "numeric: a control level judged by its z-score; categorical: a kit control with an"
                        + " expected coded reading; limit: a control level judged against a fixed kit limit")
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

        @Schema(description = "Manufacturer lot number of the control material")
        String lotNo,

        @Schema(
                types = {"number", "null"},
                description = "Target mean of a numeric control; null for a kit or limit control")
        BigDecimal targetMean,

        @Schema(
                types = {"number", "null"},
                description = "Target SD of a numeric control; null for a kit or limit control")
        BigDecimal targetSd,

        @Schema(
                types = {"string", "null"},
                description =
                        "The coded reading a kit control must give, e.g. POS; null for a numeric or limit" + " control")
        String expectedValue,

        @Schema(
                types = {"string", "null"},
                description = "Side of a limit control's kit limit a valid reading lies on: below or above, strictly"
                        + " (a reading on the limit is outside it); null for a numeric or kit control")
        ApiLimitSide limitSide,

        @Schema(
                types = {"number", "null"},
                description = "The kit limit of a limit control, in its unit, e.g. 0.900; null for a numeric or kit"
                        + " control")
        BigDecimal limitValue,

        @Schema(
                types = {"string", "null"},
                description = "Unit of a limit control's readings, e.g. OD (from the test's value field); null for a"
                        + " numeric control (its test's unit applies) and a kit control")
        String unit,

        @Schema(
                types = {"integer", "null"},
                description = "Decimals a limit control's readings are shown with, e.g. 3; null for a numeric or kit"
                        + " control")
        Integer displayDecimals,

        @Schema(description = "Start of the period the lot is in use")
        Instant validFrom,

        @Schema(
                types = {"string", "null"},
                format = "date-time",
                description = "End of the period the lot is in use (exclusive); null while still in use")
        Instant validTo) {

    /**
     * @param qcConfig the QC configuration of the lot's test ({@code QcConfigDirectory.find}); a limit lot takes its
     *     unit and decimals from it (null when the test has no limit-control configuration)
     */
    static QcLotResponse of(QcLot lot, String departmentCode, String testCode, Optional<QcTest> qcConfig) {
        return switch (lot.getControlType()) {
            case NUMERIC, CATEGORICAL ->
                new QcLotResponse(
                        lot.getId(),
                        departmentCode,
                        testCode,
                        controlType(lot.getControlType()),
                        lot.getLevel(),
                        lot.getControlName(),
                        lot.getLotNo(),
                        lot.getTargetMean(),
                        lot.getTargetSd(),
                        lot.getExpectedValue(),
                        null,
                        null,
                        null,
                        null,
                        lot.getValidFrom(),
                        lot.getValidTo());
            case LIMIT -> {
                Optional<LimitQc> limits = qcConfig.flatMap(test -> switch (test) {
                    case LimitQc limit -> Optional.of(limit);
                    case NumericQc numeric -> Optional.<LimitQc>empty();
                    case KitQc kit -> Optional.<LimitQc>empty();
                });
                yield new QcLotResponse(
                        lot.getId(),
                        departmentCode,
                        testCode,
                        controlType(lot.getControlType()),
                        lot.getLevel(),
                        lot.getControlName(),
                        lot.getLotNo(),
                        null,
                        null,
                        null,
                        ApiLimitSide.of(lot.getLimitSide()),
                        lot.getLimitValue(),
                        limits.map(LimitQc::unit).orElse(null),
                        limits.map(LimitQc::displayDecimals).orElse(null),
                        lot.getValidFrom(),
                        lot.getValidTo());
            }
        };
    }

    /** The API's name of a control type: {@code numeric}, {@code categorical} or {@code limit}. */
    static String controlType(ControlType type) {
        return switch (type) {
            case NUMERIC -> "numeric";
            case CATEGORICAL -> "categorical";
            case LIMIT -> "limit";
        };
    }
}
