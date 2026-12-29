package gy.gov.moh.nphrl.labplatform.config;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * The reference and critical ranges of a test's value field, parsed from {@code x-reference-range} and
 * {@code x-critical-range} of one form schema version (department-config skill). The flags themselves are computed
 * by result entry (S1.8); this is only the parsed configuration.
 *
 * <p>The reference range is either one range for everyone ({@code {"low", "high"}}) or one per sex
 * ({@code {"bySex": {"F": {...}, "M": {...}}}}). A patient of unknown sex ({@code U}) has no reference range when it
 * depends on sex (no LOW/HIGH flag), while the critical limits still apply (review stage1-s1.7c).
 *
 * @param common the range for everyone; null when there is none or it depends on sex
 * @param female the range for sex {@code F}; null unless by sex
 * @param male the range for sex {@code M}; null unless by sex
 * @param criticalLow below this the value is critical; null if none
 * @param criticalHigh above this the value is critical; null if none
 */
public record NumericRanges(Range common, Range female, Range male, BigDecimal criticalLow, BigDecimal criticalHigh) {

    /** No ranges at all (e.g. qualitative tests, or the Dengue NS1 index value). */
    public static final NumericRanges NONE = new NumericRanges(null, null, null, null, null);

    public NumericRanges {
        if (common != null && (female != null || male != null)) {
            throw new IllegalArgumentException("a reference range is either common or by sex");
        }
        if ((female == null) != (male == null)) {
            throw new IllegalArgumentException("a reference range by sex needs both F and M");
        }
    }

    /** True if the reference range depends on the patient's sex. */
    public boolean bySex() {
        return female != null;
    }

    /**
     * The reference range for a patient of {@code sex} ({@code F}, {@code M} or {@code U}): the common range for
     * everyone, otherwise the range of that sex; empty for {@code U} (or anything else) when it depends on sex, and
     * when the test has no reference range.
     */
    public Optional<Range> referenceRangeFor(String sex) {
        if (common != null) {
            return Optional.of(common);
        }
        if ("F".equals(sex)) {
            return Optional.ofNullable(female);
        }
        if ("M".equals(sex)) {
            return Optional.ofNullable(male);
        }
        return Optional.empty();
    }

    /** An inclusive range {@code low}–{@code high}, {@code low <= high}. */
    public record Range(BigDecimal low, BigDecimal high) {
        public Range {
            if (low == null || high == null || low.compareTo(high) > 0) {
                throw new IllegalArgumentException("a range needs low <= high");
            }
        }

        /** True if {@code low <= value <= high} (both bounds included), compared exactly. */
        public boolean contains(BigDecimal value) {
            return value.compareTo(low) >= 0 && value.compareTo(high) <= 0;
        }
    }
}
