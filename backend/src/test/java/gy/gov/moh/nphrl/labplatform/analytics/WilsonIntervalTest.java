package gy.gov.moh.nphrl.labplatform.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.util.stream.Stream;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Wilson score 95% interval against vectors P1–P9 of {@code lab-qc-statistics/test-vectors.md}. */
class WilsonIntervalTest {

    private static final Offset<Double> VECTOR = within(1e-6);

    static Stream<Arguments> vectors() {
        return Stream.of(
                Arguments.of("P1", 5, 10, 0.500000, 0.236590, 0.763410, true),
                Arguments.of("P2", 0, 10, 0.000000, 0.000000, 0.277540, true),
                Arguments.of("P3", 10, 10, 1.000000, 0.722460, 1.000000, true),
                Arguments.of("P4", 1, 1, 1.000000, 0.206543, 1.000000, true),
                Arguments.of("P5", 0, 1, 0.000000, 0.000000, 0.793457, true),
                Arguments.of("P6", 30, 100, 0.300000, 0.218948, 0.395850, false),
                Arguments.of("P7", 81, 263, 0.307985, 0.255288, 0.366211, false),
                Arguments.of("P8", 12, 40, 0.300000, 0.180747, 0.454303, false));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("vectors")
    void matchesTheVector(
            String id, long positives, long n, double rate, double lower, double upper, boolean lowConfidence) {
        WilsonInterval interval = WilsonInterval.of(positives, n);

        assertThat(interval.positives()).isEqualTo(positives);
        assertThat(interval.n()).isEqualTo(n);
        assertThat(interval.suppressed()).isFalse();
        // The vector table gives the rate to 6 decimals (P7 = 81/263 = 0.30798479...).
        assertThat(interval.rate()).isCloseTo(rate, within(5e-7)).isEqualTo((double) positives / n);
        assertThat(interval.lower()).isCloseTo(lower, VECTOR);
        assertThat(interval.upper()).isCloseTo(upper, VECTOR);
        assertThat(interval.lowConfidence()).isEqualTo(lowConfidence);
    }

    @Test
    void p1HandCheckCentreIsExactlyOneHalf() {
        WilsonInterval interval = WilsonInterval.of(5, 10);

        assertThat((interval.lower() + interval.upper()) / 2).isCloseTo(0.5, within(1e-12));
        assertThat(interval.upper() - interval.lower()).isCloseTo(2 * 0.263410, within(2e-6));
    }

    @Test
    void p9NoTestsIsSuppressed() {
        WilsonInterval interval = WilsonInterval.of(0, 0);

        assertThat(interval.n()).isZero();
        assertThat(interval.suppressed()).isTrue();
        assertThat(interval.rate()).isNull();
        assertThat(interval.lower()).isNull();
        assertThat(interval.upper()).isNull();
        assertThat(interval.lowConfidence()).isFalse();
    }

    @Test
    void boundsAreExactlyZeroAndOneAtTheExtremes() {
        for (long n : new long[] {1, 2, 29, 30, 31, 1_000, 1_000_000_000L}) {
            assertThat(WilsonInterval.of(0, n).lower()).as("n=%d", n).isEqualTo(0.0);
            assertThat(WilsonInterval.of(n, n).upper()).as("n=%d", n).isEqualTo(1.0);
        }
    }

    @Test
    void lowConfidenceBelowThirtyTests() {
        assertThat(WilsonInterval.of(3, 29).lowConfidence()).isTrue();
        assertThat(WilsonInterval.of(3, 30).lowConfidence()).isFalse();
    }

    @Test
    void intervalStaysInsideZeroToOneAndContainsTheRate() {
        for (long n = 1; n <= 300; n++) {
            for (long x = 0; x <= n; x++) {
                WilsonInterval interval = WilsonInterval.of(x, n);
                assertThat(interval.lower()).isBetween(0.0, interval.rate());
                assertThat(interval.upper()).isBetween(interval.rate(), 1.0);
            }
        }
    }

    @Test
    void rejectsImpossibleCounts() {
        assertThatThrownBy(() -> WilsonInterval.of(-1, 10)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> WilsonInterval.of(11, 10)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> WilsonInterval.of(0, -1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void recordRefusesNonFiniteOrOutOfRangeComponents() {
        assertThatThrownBy(() -> new WilsonInterval(1, 2, Double.NaN, 0.1, 0.9, true))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new WilsonInterval(1, 2, 0.5, -0.1, 0.9, true))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new WilsonInterval(1, 2, 0.5, 0.1, 1.1, true))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
