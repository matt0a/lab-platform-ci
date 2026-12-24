package gy.gov.moh.nphrl.labplatform.results;

import gy.gov.moh.nphrl.labplatform.config.NumericRanges;
import java.math.BigDecimal;
import java.util.Optional;

/**
 * An abnormal flag on a result ({@code result.flags}, {@code text[]}), computed from the form schema's reference and
 * critical ranges. The allowed values are enforced by {@code result_flags_check}. Public so the seed generator flags
 * synthetic results exactly as result entry does.
 */
public enum ResultFlag {
    LOW,
    HIGH,
    CRITICAL_LOW,
    CRITICAL_HIGH;

    /**
     * The flag of a numeric value (plan §2.7; decisions of S1.7 and S1.8):
     *
     * <ul>
     *   <li>below the critical low limit: {@link #CRITICAL_LOW}; above the critical high limit:
     *       {@link #CRITICAL_HIGH}. A critical value carries only its critical flag (the most severe one);
     *   <li>otherwise below the reference range: {@link #LOW}; above it: {@link #HIGH};
     *   <li>limits are strict: a value equal to a limit is not beyond it (the reference range is inclusive, like
     *       the Westgard limits of D11);
     *   <li>the reference range depends on the patient's sex when it is given by sex; for sex {@code U} it is then
     *       unknown, so there is no LOW/HIGH flag, while the critical limits still apply.
     * </ul>
     *
     * @param sex {@code F}, {@code M} or {@code U}
     * @return empty when within range or when the test has no ranges
     */
    public static Optional<ResultFlag> of(BigDecimal value, NumericRanges ranges, String sex) {
        if (value == null || ranges == null) {
            return Optional.empty();
        }
        if (ranges.criticalLow() != null && value.compareTo(ranges.criticalLow()) < 0) {
            return Optional.of(CRITICAL_LOW);
        }
        if (ranges.criticalHigh() != null && value.compareTo(ranges.criticalHigh()) > 0) {
            return Optional.of(CRITICAL_HIGH);
        }
        return ranges.referenceRangeFor(sex).flatMap(range -> {
            if (value.compareTo(range.low()) < 0) {
                return Optional.of(LOW);
            }
            if (value.compareTo(range.high()) > 0) {
                return Optional.of(HIGH);
            }
            return Optional.empty();
        });
    }
}
