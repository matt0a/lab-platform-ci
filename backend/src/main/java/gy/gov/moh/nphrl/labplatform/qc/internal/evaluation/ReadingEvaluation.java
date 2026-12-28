package gy.gov.moh.nphrl.labplatform.qc.internal.evaluation;

import gy.gov.moh.nphrl.labplatform.qc.internal.QcMeasurement;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcViolation;
import java.math.BigDecimal;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The evaluation of one reading, in the shape {@link QcMeasurement#recordEvaluation} takes.
 *
 * @param zScore {@code (value - target mean) / target SD} at full precision for numeric readings; null for kit
 *     controls
 * @param violations every rule this reading broke, including rules it completes with earlier readings of its lot
 *     or with the other levels of its run (empty if none)
 */
public record ReadingEvaluation(UUID readingId, UUID runId, BigDecimal zScore, Set<QcViolation> violations) {

    public ReadingEvaluation {
        Objects.requireNonNull(readingId, "readingId");
        Objects.requireNonNull(runId, "runId");
        violations = immutableCopy(violations);
    }

    static Set<QcViolation> immutableCopy(Set<QcViolation> violations) {
        EnumSet<QcViolation> copy = EnumSet.noneOf(QcViolation.class);
        copy.addAll(Objects.requireNonNull(violations, "violations"));
        return Collections.unmodifiableSet(copy);
    }
}
