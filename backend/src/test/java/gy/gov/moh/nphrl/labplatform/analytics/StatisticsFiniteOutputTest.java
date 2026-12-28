package gy.gov.moh.nphrl.labplatform.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.random.RandomGenerator;
import java.util.random.RandomGeneratorFactory;
import org.junit.jupiter.api.Test;

/**
 * No statistics method returns NaN or Infinity for any finite input: empty, single, identical, huge, tiny,
 * opposite-signed extremes and random mixtures. Undefined or unrepresentable results are null.
 */
class StatisticsFiniteOutputTest {

    private static final double MAX = Double.MAX_VALUE;
    private static final double TINY = Double.MIN_VALUE;

    private static final List<double[]> EDGE_SETS = List.of(
            new double[] {},
            new double[] {0},
            new double[] {MAX},
            new double[] {-MAX},
            new double[] {TINY},
            new double[] {0, 0, 0},
            new double[] {MAX, MAX, MAX},
            new double[] {-MAX, -MAX},
            new double[] {MAX, -MAX},
            new double[] {MAX, -MAX, MAX},
            new double[] {MAX, 0},
            new double[] {MAX, TINY},
            new double[] {TINY, -TINY},
            new double[] {TINY, TINY, 2 * TINY},
            new double[] {1e-320, -1e-320, 3e-320},
            new double[] {1e300, -1e300, 1e-300},
            new double[] {1, -1, TINY},
            new double[] {1e308, 1e308, -1e308, -1e308, 1e308},
            new double[] {-0.0, 0.0},
            new double[] {1e15, 1e15 + 2, 1e15 + 4});

    @Test
    void descriptiveIsFiniteOrNullOnEdgeSets() {
        for (double[] values : EDGE_SETS) {
            Descriptive stats = Descriptive.of(values);
            assertFinite(stats);
            if (values.length > 0) {
                assertThat(stats.mean()).as("finite values always have a mean").isNotNull();
            }
            List<BigDecimal> decimals = new ArrayList<>();
            for (double value : values) {
                decimals.add(BigDecimal.valueOf(value));
            }
            assertFinite(Descriptive.of(decimals));
            assertFinite(Descriptive.fromRollup(values.length, TwoPass.sum(values), TwoPass.sumOfSquares(values)));
        }
    }

    @Test
    void hugeValuesStillHaveTheRightMean() {
        assertThat(Descriptive.of(MAX, -MAX).mean()).isEqualTo(0.0);
        assertThat(Descriptive.of(MAX, MAX, MAX).mean()).isEqualTo(MAX);
        assertThat(Descriptive.of(MAX, MAX, MAX).sd()).isEqualTo(0.0);
        assertThat(Descriptive.of(1e308, -1e308).sd()).isCloseTo(Math.sqrt(2) * 1e308, within(1e293));
        // sqrt(2)·MAX is not a double: undefined rather than Infinity.
        assertThat(Descriptive.of(MAX, -MAX).sd()).isNull();
        assertThat(Descriptive.fromRollup(
                                2, TwoPass.sum(new double[] {MAX, -MAX}), TwoPass.sumOfSquares(new double[] {MAX, -MAX
                                }))
                        .sd())
                .isNull();
    }

    @Test
    void rollupWithSumsBeyondDoubleRangeIsFiniteOrNull() {
        BigDecimal huge = new BigDecimal("1e400");

        Descriptive rollup = Descriptive.fromRollup(2, huge, huge.multiply(huge));

        assertFinite(rollup);
        assertThat(rollup.mean()).isNull();
    }

    @Test
    void descriptiveIsFiniteOrNullOnRandomExtremes() {
        RandomGenerator random = RandomGeneratorFactory.of("L64X128MixRandom").create(20261116L);
        for (int trial = 0; trial < 2_000; trial++) {
            int n = random.nextInt(8);
            double[] values = new double[n];
            for (int i = 0; i < n; i++) {
                values[i] = randomExtreme(random);
            }
            assertFinite(Descriptive.of(values));
            assertFinite(Descriptive.fromRollup(n, TwoPass.sum(values), TwoPass.sumOfSquares(values)));
            for (double p : new double[] {0, 0.1, 0.5, 0.9, 1}) {
                assertFinite(Percentiles.cont(values, p));
            }
            assertFinite(PeriodComparison.ofValues(randomExtreme(random), randomExtreme(random)));
        }
    }

    @Test
    void percentilesAreFiniteOrNullOnEdgeSets() {
        for (double[] values : EDGE_SETS) {
            for (double p : new double[] {0, 0.25, 0.5, 0.9, 0.999, 1}) {
                assertFinite(Percentiles.cont(values, p));
            }
        }
        assertThat(Percentiles.cont(new double[] {-MAX, MAX}, 0.5)).isEqualTo(0.0);
        assertThat(Percentiles.cont(new double[] {-MAX, MAX}, 0.9)).isCloseTo(0.8 * MAX, within(1e293));
    }

    @Test
    void wilsonIsFiniteOrNullForAnyCounts() {
        long[] ns = {0, 1, 2, 29, 30, 1_000_000, Long.MAX_VALUE / 2, Long.MAX_VALUE};
        for (long n : ns) {
            for (long x : new long[] {0, 1, n / 2, n - 1, n}) {
                if (x < 0 || x > n) {
                    continue;
                }
                WilsonInterval interval = WilsonInterval.of(x, n);
                assertFinite(interval.rate());
                assertFinite(interval.lower());
                assertFinite(interval.upper());
            }
        }
    }

    @Test
    void periodComparisonIsFiniteOrNullAtTheExtremes() {
        double[] sides = {0, -0.0, TINY, -TINY, 1, MAX, -MAX};
        for (double current : sides) {
            for (double previous : sides) {
                assertFinite(PeriodComparison.ofValues(current, previous));
            }
        }
        assertThat(PeriodComparison.ofValues(MAX, -MAX).absoluteChange()).isNull();
        assertThat(PeriodComparison.ofValues(1.0, TINY).percentChange()).isNull();
        assertFinite(PeriodComparison.ofCounts(Long.MAX_VALUE, 0));
        assertFinite(PeriodComparison.ofCounts(0, Long.MAX_VALUE));
        assertFinite(PeriodComparison.ofRates(1.0, 0.0));
        assertFinite(PeriodComparison.ofRates(TINY, 0.0));
    }

    private static double randomExtreme(RandomGenerator random) {
        return switch (random.nextInt(6)) {
            case 0 -> 0.0;
            case 1 -> (random.nextBoolean() ? 1 : -1) * MAX * random.nextDouble();
            case 2 -> (random.nextBoolean() ? 1 : -1) * TINY * random.nextInt(1, 1_000);
            case 3 -> Math.scalb(random.nextDouble(-1, 1), random.nextInt(-1074, 1024));
            case 4 -> random.nextBoolean() ? MAX : -MAX;
            default -> random.nextGaussian() * 100;
        };
    }

    private static void assertFinite(Descriptive stats) {
        assertFinite(stats.mean());
        assertFinite(stats.sd());
        assertFinite(stats.cvPercent());
    }

    private static void assertFinite(PeriodComparison change) {
        assertFinite(change.current());
        assertFinite(change.previous());
        assertFinite(change.absoluteChange());
        assertFinite(change.percentChange());
        assertFinite(change.percentagePointChange());
    }

    private static void assertFinite(Double value) {
        if (value != null) {
            assertThat(Double.isFinite(value)).as("finite: %s", value).isTrue();
        }
    }
}
