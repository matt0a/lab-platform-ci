package gy.gov.moh.nphrl.labplatform.privacy;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * The narrow reader (plan M4.8b): a shown count, rate, bound and measure give their numbers (a measure in hours); each
 * hidden or absent one gives null, so nothing drawn or written from it can carry a hidden number.
 */
class PlotValuesTest {

    private static final Audience FIGURES_ONLY = Audience.FIGURES_ONLY;

    private final SmallCounts engine = new SmallCounts(new PrivacyProperties(5, false));

    @Test
    void shownValuesGiveTheirNumbers() {
        ShownRate rate = engine.rate(12, 100, 5, FIGURES_ONLY);

        assertThat(PlotValues.count(engine.count(1284, 5, FIGURES_ONLY))).isEqualTo(1284L);
        assertThat(PlotValues.count(engine.count(0, 5, FIGURES_ONLY))).isZero();
        assertThat(PlotValues.rate(rate)).isEqualTo(0.12);
        // Worked out independently (the skill's Wilson formula in a scratch script): 0.069993..., 0.198122...
        assertThat(PlotValues.lower(rate)).isBetween(0.069993, 0.069994);
        assertThat(PlotValues.upper(rate)).isBetween(0.198122, 0.198123);
        assertThat(PlotValues.hours(engine.measure(252.0, 40, 5, FIGURES_ONLY))).isEqualTo(4.2);
    }

    @Test
    void hiddenValuesGiveNull() {
        ShownRate byNumerator = engine.rate(3, 100, 5, FIGURES_ONLY);
        ShownRate byDenominator = engine.rate(0, 3, 5, FIGURES_ONLY);

        assertThat(PlotValues.count(engine.count(3, 5, FIGURES_ONLY))).isNull();
        for (ShownRate rate : new ShownRate[] {byNumerator, byDenominator}) {
            assertThat(PlotValues.rate(rate)).isNull();
            assertThat(PlotValues.lower(rate)).isNull();
            assertThat(PlotValues.upper(rate)).isNull();
        }
        assertThat(PlotValues.hours(engine.measure(252.0, 4, 5, FIGURES_ONLY))).isNull();
    }

    @Test
    void absentValuesGiveNull() {
        ShownRate noTests = engine.rate(0, 0, 5, FIGURES_ONLY);
        ShownRate tooFew = engine.rate(20, 29, 5, FIGURES_ONLY, 30);

        for (ShownRate rate : new ShownRate[] {noTests, tooFew}) {
            assertThat(PlotValues.rate(rate)).isNull();
            assertThat(PlotValues.lower(rate)).isNull();
            assertThat(PlotValues.upper(rate)).isNull();
        }
        assertThat(PlotValues.hours(engine.measure(null, 0, 5, FIGURES_ONLY))).isNull();
    }

    @Test
    void aRecordReaderGetsSmallNumbersWithTheSettingOff() {
        assertThat(PlotValues.count(engine.count(3, 5, Audience.RECORD_READER))).isEqualTo(3L);
    }
}
