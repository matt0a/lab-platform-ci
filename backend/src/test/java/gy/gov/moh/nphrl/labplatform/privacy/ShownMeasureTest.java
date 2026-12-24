package gy.gov.moh.nphrl.labplatform.privacy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** Measures (plan M4.8; R6): a value derived from {@code n} values is hidden with {@code n}; {@code n} = 0 has no data. */
class ShownMeasureTest {

    private static final Audience FIGURES_ONLY = Audience.FIGURES_ONLY;

    private final SmallCounts engine = new SmallCounts(new PrivacyProperties(5, false));

    @Test
    void nOfFourHidesAMedian() {
        ShownMeasure median = engine.measure(252.0, 4, 5, FIGURES_ONLY);

        assertThat(median.isHidden()).isTrue();
        assertThat(median.value()).isNull();
        assertThat(median.n().isHidden()).isTrue();
        assertThat(median.hasData())
                .as("a hidden n may hold data; its value is hidden")
                .isTrue();
        assertThat(median.isLowConfidence()).isFalse();
        assertThat(median).hasToString("Hidden");
    }

    @Test
    void nOfZeroHasNoData() {
        ShownMeasure median = engine.measure(null, 0, 5, FIGURES_ONLY);

        assertThat(median.isHidden()).isFalse();
        assertThat(median.hasData()).isFalse();
        assertThat(median.value()).isNull();
        assertThat(median.n().isZero()).isTrue();
        assertThat(median).hasToString("\u2013");
    }

    @Test
    void nOfTwelveShowsTheMedianWithLowConfidence() {
        ShownMeasure median = engine.measure(120.0, 12, 5, FIGURES_ONLY);

        assertThat(median.isHidden()).isFalse();
        assertThat(median.hasData()).isTrue();
        assertThat(median.value()).isEqualTo(120.0);
        assertThat(median.n().value()).isEqualTo(12L);
        assertThat(median.isLowConfidence()).isTrue();
        assertThat(engine.measure(120.0, 30, 5, FIGURES_ONLY).isLowConfidence()).isFalse();
    }

    @Test
    void aValueWithoutNOrNWithoutAValueIsRefused() {
        assertThatThrownBy(() -> engine.measure(1.0, 0, 5, FIGURES_ONLY)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> engine.measure(null, 3, 5, FIGURES_ONLY)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> engine.measure(Double.NaN, 3, 5, FIGURES_ONLY))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
