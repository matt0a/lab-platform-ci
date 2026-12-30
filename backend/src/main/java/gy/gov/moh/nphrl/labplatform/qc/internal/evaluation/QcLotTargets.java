package gy.gov.moh.nphrl.labplatform.qc.internal.evaluation;

import gy.gov.moh.nphrl.labplatform.qc.internal.ControlType;
import gy.gov.moh.nphrl.labplatform.qc.internal.LimitSide;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcLot;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/**
 * What the QC evaluator needs to know about a QC lot ({@code qc_lot}): for a {@link ControlType#NUMERIC} control
 * level, its level and the lab-set target mean and SD; for a {@link ControlType#CATEGORICAL} kit control, the
 * reading it must give; for a {@link ControlType#LIMIT} control level, its level and its one kit limit with its side
 * (D107). Plain data: {@link QcEvaluator#evaluateStream} validates it (a target SD of 0 or less is a validation error
 * there, never a division by zero).
 *
 * @param level numeric and limit lots (1-9); null for kit controls
 * @param targetMean numeric lots only
 * @param targetSd numeric lots only; must be &gt; 0
 * @param expectedValue kit controls only, e.g. {@code POS}
 * @param limitSide limit lots only
 * @param limitValue limit lots only, compared exactly
 */
public record QcLotTargets(
        UUID lotId,
        ControlType controlType,
        Integer level,
        BigDecimal targetMean,
        BigDecimal targetSd,
        String expectedValue,
        LimitSide limitSide,
        BigDecimal limitValue) {

    /** A numeric control level, e.g. glucose level 2 with target 15.0 mmol/L and SD 0.4. */
    public static QcLotTargets numeric(UUID lotId, int level, BigDecimal targetMean, BigDecimal targetSd) {
        return new QcLotTargets(lotId, ControlType.NUMERIC, level, targetMean, targetSd, null, null, null);
    }

    /** A kit control expected to read {@code expectedValue}, e.g. {@code POS}. */
    public static QcLotTargets categorical(UUID lotId, String expectedValue) {
        return new QcLotTargets(lotId, ControlType.CATEGORICAL, null, null, null, expectedValue, null, null);
    }

    /** A limit control level, e.g. ELISA level 1 whose value must be below 0.150 OD. */
    public static QcLotTargets limit(UUID lotId, int level, LimitSide side, BigDecimal value) {
        return new QcLotTargets(lotId, ControlType.LIMIT, level, null, null, null, side, value);
    }

    /** The targets of a stored lot. */
    public static QcLotTargets of(QcLot lot) {
        Objects.requireNonNull(lot, "lot");
        return new QcLotTargets(
                lot.getId(),
                lot.getControlType(),
                lot.getLevel(),
                lot.getTargetMean(),
                lot.getTargetSd(),
                lot.getExpectedValue(),
                lot.getLimitSide(),
                lot.getLimitValue());
    }

    /** Same lot definition, comparing numbers by value (so {@code 2.0} and {@code 2.00} agree). */
    boolean sameDefinitionAs(QcLotTargets other) {
        return Objects.equals(lotId, other.lotId)
                && controlType == other.controlType
                && Objects.equals(level, other.level)
                && sameNumber(targetMean, other.targetMean)
                && sameNumber(targetSd, other.targetSd)
                && Objects.equals(expectedValue, other.expectedValue)
                && limitSide == other.limitSide
                && sameNumber(limitValue, other.limitValue);
    }

    private static boolean sameNumber(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }
}
