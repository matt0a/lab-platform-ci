package gy.gov.moh.nphrl.labplatform.privacy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.analytics.WilsonInterval;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Rates (plan M4.8; R5 as D246 decides it): hidden with their numerator or their denominator and not otherwise, no
 * complement rule, "No tests" with a shown 0 denominator, the AMR reliability rule after privacy, low confidence below
 * 30, and the Wilson interval exactly as {@code analytics.WilsonInterval} computes it today.
 */
class ShownRateTest {

    private static final Audience FIGURES_ONLY = Audience.FIGURES_ONLY;

    private final SmallCounts engine = new SmallCounts(new PrivacyProperties(5, false));

    @Test
    void aNumeratorOfZeroShowsZeroPercent() {
        ShownRate rate = engine.rate(0, 40, 5, FIGURES_ONLY);

        assertThat(rate.isHidden()).isFalse();
        assertThat(rate.rate()).isZero();
        assertThat(rate.lower()).isZero();
        assertThat(rate.upper()).isPositive();
        assertThat(rate.hasBand()).isTrue();
        assertThat(rate.numerator().isZero()).isTrue();
        assertThat(rate).hasToString("0.0%");
    }

    @Test
    void aNumeratorOfThreeHidesTheRateAndItsInterval() {
        ShownRate rate = engine.rate(3, 40, 5, FIGURES_ONLY);

        assertThat(rate.isHidden()).isTrue();
        assertThat(rate.rate()).isNull();
        assertThat(rate.lower()).isNull();
        assertThat(rate.upper()).isNull();
        assertThat(rate.hasBand()).isFalse();
        assertThat(rate.isLowConfidence()).isFalse();
        assertThat(rate.numerator().isHidden()).isTrue();
        assertThat(rate.denominator().value())
                .as("the denominator answers for itself")
                .isEqualTo(40L);
        assertThat(rate).hasToString("Hidden");
    }

    /** D246: 38 of 40 is shown, with both counts, although the 2 not susceptible are a small count. */
    @Test
    void thirtyEightOfFortyIsShownWithBothCounts() {
        ShownRate rate = engine.rate(38, 40, 5, FIGURES_ONLY);

        assertThat(rate.isHidden()).isFalse();
        assertThat(rate.rate()).isEqualTo(0.95);
        assertThat(rate.numerator().value()).isEqualTo(38L);
        assertThat(rate.denominator().value()).isEqualTo(40L);
        assertThat(rate.hasBand()).isTrue();
        assertThat(rate).hasToString("95.0%");
    }

    @Test
    void aHiddenDenominatorHidesTheRate() {
        ShownRate rate = engine.rate(0, 3, 5, FIGURES_ONLY);

        assertThat(rate.isHidden()).isTrue();
        assertThat(rate.numerator().isZero())
                .as("a shown 0 beside a hidden denominator (D244)")
                .isTrue();
        assertThat(rate.denominator().isHidden()).isTrue();
        assertThat(rate.hasNoTests()).isFalse();
    }

    @Test
    void aDenominatorOfZeroIsNoTests() {
        ShownRate rate = engine.rate(0, 0, 5, FIGURES_ONLY);

        assertThat(rate.isHidden()).isFalse();
        assertThat(rate.hasNoTests()).isTrue();
        assertThat(rate.rate()).isNull();
        assertThat(rate.hasBand()).isFalse();
        assertThat(rate.isLowConfidence()).isFalse();
        assertThat(rate.isTooFew()).isFalse();
        assertThat(rate).hasToString("\u2013");
    }

    /** R5: the AMR rule comes second: a share privacy allows but under 30 tested is "too few", its counts shown. */
    @Test
    void aRatePrivacyAllowsButBelowThirtyIsTooFewWithItsCountsShown() {
        ShownRate rate = engine.rate(20, 29, 5, FIGURES_ONLY, 30);

        assertThat(rate.isHidden()).isFalse();
        assertThat(rate.isTooFew()).isTrue();
        assertThat(rate.rate()).as("no share under the minimum").isNull();
        assertThat(rate.hasBand()).isFalse();
        assertThat(rate.numerator().value()).isEqualTo(20L);
        assertThat(rate.denominator().value()).isEqualTo(29L);
        assertThat(rate.isLowConfidence()).isTrue();
    }

    @Test
    void thirtyTestedIsEnoughForTheReliabilityRule() {
        ShownRate rate = engine.rate(20, 30, 5, FIGURES_ONLY, 30);

        assertThat(rate.isTooFew()).isFalse();
        assertThat(rate.rate()).isNotNull();
        assertThat(rate.isLowConfidence()).isFalse();
    }

    @Test
    void aHiddenRateIsNeverTooFew() {
        ShownRate rate = engine.rate(3, 20, 5, FIGURES_ONLY, 30);

        assertThat(rate.isHidden()).isTrue();
        assertThat(rate.isTooFew()).isFalse();
    }

    @Test
    void noTestsIsNotTooFew() {
        assertThat(engine.rate(0, 0, 5, FIGURES_ONLY, 30).isTooFew()).isFalse();
    }

    @Test
    void withoutAReliabilityMinimumNothingIsTooFew() {
        assertThat(engine.rate(6, 7, 5, FIGURES_ONLY).isTooFew()).isFalse();
    }

    @Test
    void lowConfidenceIsBelowThirtyTests() {
        assertThat(engine.rate(10, 29, 5, FIGURES_ONLY).isLowConfidence()).isTrue();
        assertThat(engine.rate(10, 30, 5, FIGURES_ONLY).isLowConfidence()).isFalse();
    }

    @Test
    void aReliabilityMinimumBelowOneIsRefused() {
        assertThatThrownBy(() -> engine.rate(1, 2, 5, FIGURES_ONLY, 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aNumeratorAboveItsDenominatorIsRefused() {
        assertThatThrownBy(() -> engine.rate(7, 6, 5, FIGURES_ONLY)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> engine.rate(-1, 6, 5, FIGURES_ONLY)).isInstanceOf(IllegalArgumentException.class);
    }

    /** The interval is today's, to the bit: the engine replaces {@code WilsonInterval} without changing a figure. */
    @ParameterizedTest(name = "{0} of {1}")
    @CsvSource({"0,5", "5,5", "5,167", "38,40", "12,29", "1,1000", "999,1000", "41,99", "7,30", "123456,654321"})
    void theIntervalIsTodaysWilsonInterval(long positives, long tests) {
        ShownRate rate = engine.rate(positives, tests, 5, Audience.RECORD_READER);
        WilsonInterval today = WilsonInterval.of(positives, tests);

        assertThat(rate.rate()).isEqualTo(today.rate());
        assertThat(rate.lower()).isEqualTo(today.lower());
        assertThat(rate.upper()).isEqualTo(today.upper());
        assertThat(rate.isLowConfidence()).isEqualTo(today.lowConfidence());
    }
}
