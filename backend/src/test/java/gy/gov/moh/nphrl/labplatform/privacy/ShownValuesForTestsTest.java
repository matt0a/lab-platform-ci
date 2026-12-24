package gy.gov.moh.nphrl.labplatform.privacy;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The test-only factory (plan M4.8) makes what its names say, as the engine would. */
class ShownValuesForTestsTest {

    @Test
    void shownValuesAreShownAndHiddenValuesHidden() {
        assertThat(ShownValuesForTests.count(3).value()).isEqualTo(3L);
        assertThat(ShownValuesForTests.hiddenCount(10)).hasToString("Fewer than 10");
        assertThat(ShownValuesForTests.rate(38, 40).rate()).isEqualTo(0.95);
        assertThat(ShownValuesForTests.rate(20, 29, 30).isTooFew()).isTrue();
        assertThat(ShownValuesForTests.rateWithHiddenNumerator(40).isHidden()).isTrue();
        assertThat(ShownValuesForTests.rateWithHiddenNumerator(40).denominator().value())
                .isEqualTo(40L);
        assertThat(ShownValuesForTests.rateWithHiddenDenominator().isHidden()).isTrue();
        assertThat(ShownValuesForTests.measure(252.0, 12).value()).isEqualTo(252.0);
        assertThat(ShownValuesForTests.hiddenMeasure().isHidden()).isTrue();
        assertThat(ShownValuesForTests.change(40, 12)).hasToString("up from 12");
        assertThat(ShownValuesForTests.hiddenChange().isHidden()).isTrue();
    }
}
