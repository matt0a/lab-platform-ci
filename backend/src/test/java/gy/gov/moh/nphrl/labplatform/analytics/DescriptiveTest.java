package gy.gov.moh.nphrl.labplatform.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.random.RandomGenerator;
import java.util.random.RandomGeneratorFactory;
import java.util.stream.Stream;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Mean, sample SD and CV% against vectors D1–D7 of {@code lab-qc-statistics/test-vectors.md}. */
class DescriptiveTest {

    private static final Offset<Double> VECTOR = within(1e-6);

    static Stream<Arguments> definedVectors() {
        return Stream.of(
                Arguments.of("D1", new double[] {2, 4, 4, 4, 5, 5, 7, 9}, 5.0, 2.138089935, 42.76179871),
                Arguments.of("D2", new double[] {5.1, 5.3, 4.9, 5.0, 5.2}, 5.1, 0.158113883, 3.100272216),
                Arguments.of("D3", new double[] {98, 102, 100, 101, 99, 100, 97, 103}, 100.0, 2.0, 2.0),
                Arguments.of("D5", new double[] {3.0, 3.0, 3.0, 3.0}, 3.0, 0.0, 0.0));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("definedVectors")
    void matchesTheVector(String id, double[] values, double mean, double sd, double cv) {
        Descriptive stats = Descriptive.of(values);

        assertThat(stats.n()).isEqualTo(values.length);
        assertThat(stats.mean()).isCloseTo(mean, VECTOR);
        assertThat(stats.sd()).isCloseTo(sd, VECTOR);
        assertThat(stats.cvPercent()).isCloseTo(cv, VECTOR);
    }

    @ParameterizedTest(name = "{0} from BigDecimal values")
    @MethodSource("definedVectors")
    void matchesTheVectorFromDecimals(String id, double[] values, double mean, double sd, double cv) {
        List<BigDecimal> decimals =
                Arrays.stream(values).mapToObj(BigDecimal::valueOf).toList();

        Descriptive stats = Descriptive.of(decimals);

        assertThat(stats.n()).isEqualTo(values.length);
        assertThat(stats.mean()).isCloseTo(mean, VECTOR);
        assertThat(stats.sd()).isCloseTo(sd, VECTOR);
        assertThat(stats.cvPercent()).isCloseTo(cv, VECTOR);
    }

    @ParameterizedTest(name = "{0}: rollup SD equals two-pass SD")
    @MethodSource("definedVectors")
    void rollupEqualsTwoPass(String id, double[] values, double mean, double sd, double cv) {
        Descriptive rollup = Descriptive.fromRollup(values.length, TwoPass.sum(values), TwoPass.sumOfSquares(values));

        assertThat(rollup.n()).isEqualTo(values.length);
        assertThat(rollup.mean()).isCloseTo(TwoPass.mean(values), VECTOR).isCloseTo(mean, VECTOR);
        assertThat(rollup.sd()).isCloseTo(TwoPass.sd(values), VECTOR).isCloseTo(sd, VECTOR);
        assertThat(rollup.cvPercent()).isCloseTo(cv, VECTOR);
    }

    @Test
    void d1RollupFromTheHandCheckedSums() {
        Descriptive rollup = Descriptive.fromRollup(8, new BigDecimal("40"), new BigDecimal("232"));

        assertThat(rollup.sd()).isCloseTo(Math.sqrt(32.0 / 7.0), VECTOR);
    }

    @Test
    void d4SingleValueHasAMeanButNoSdOrCv() {
        Descriptive stats = Descriptive.of(10.0);
        Descriptive rollup = Descriptive.fromRollup(1, new BigDecimal("10.0"), new BigDecimal("100.00"));

        for (Descriptive result : List.of(stats, rollup)) {
            assertThat(result.n()).isEqualTo(1);
            assertThat(result.mean()).isCloseTo(10.0, VECTOR);
            assertThat(result.sd()).isNull();
            assertThat(result.cvPercent()).isNull();
        }
    }

    @Test
    void d5IdenticalValuesHaveExactlyZeroSdAndCv() {
        assertThat(Descriptive.of(3.0, 3.0, 3.0, 3.0).sd()).isEqualTo(0.0);
        assertThat(Descriptive.of(0.1, 0.1, 0.1).sd()).isEqualTo(0.0);
        assertThat(Descriptive.of(0.1, 0.1, 0.1).cvPercent()).isEqualTo(0.0);
    }

    @Test
    void d6NoValuesIsEmpty() {
        Descriptive stats = Descriptive.of();
        Descriptive fromList = Descriptive.of(List.of());
        Descriptive rollup = Descriptive.fromRollup(0, BigDecimal.ZERO, BigDecimal.ZERO);

        for (Descriptive result : List.of(stats, fromList, rollup)) {
            assertThat(result.n()).isZero();
            assertThat(result.mean()).isNull();
            assertThat(result.sd()).isNull();
            assertThat(result.cvPercent()).isNull();
        }
    }

    @Test
    void d7ZeroMeanHasAnSdButNoCv() {
        Descriptive stats = Descriptive.of(-1, 1);
        Descriptive rollup = Descriptive.fromRollup(2, BigDecimal.ZERO, new BigDecimal("2"));

        for (Descriptive result : List.of(stats, rollup)) {
            assertThat(result.mean()).isEqualTo(0.0);
            assertThat(result.sd()).isCloseTo(1.414213562, VECTOR);
            assertThat(result.cvPercent()).isNull();
        }
    }

    @Test
    void decimalValuesThatSumToZeroGiveAnExactZeroMean() {
        // 0.1 + 0.2 - 0.3 is not 0 in binary floating point; the mean comes from the exact decimal sum.
        assertThat(Descriptive.of(0.1, 0.2, -0.3).mean()).isEqualTo(0.0);
        assertThat(Descriptive.of(0.1, 0.2, -0.3).cvPercent()).isNull();
        assertThat(Descriptive.of(List.of(new BigDecimal("0.1"), new BigDecimal("0.2"), new BigDecimal("-0.3")))
                        .cvPercent())
                .isNull();
    }

    @Test
    void nullsAreExcludedFromN() {
        List<BigDecimal> values = new ArrayList<>();
        values.add(new BigDecimal("2"));
        values.add(null);
        values.add(new BigDecimal("4"));

        Descriptive stats = Descriptive.of(values);

        assertThat(stats.n()).isEqualTo(2);
        assertThat(stats.mean()).isEqualTo(3.0);
        assertThat(stats.sd()).isCloseTo(Math.sqrt(2), VECTOR);
    }

    @Test
    void acceptsOtherNumberTypes() {
        Descriptive stats = Descriptive.of(List.of(2, 4L, 4.0f, 4.0, 5, 5, 7, 9));

        assertThat(stats.mean()).isCloseTo(5.0, VECTOR);
        assertThat(stats.sd()).isCloseTo(2.138089935, VECTOR);
    }

    /** Property: Welford (the library) equals the textbook two-pass SD within 1e-9 on random lab-like data. */
    @Test
    void welfordEqualsTwoPassOnRandomData() {
        RandomGenerator random = RandomGeneratorFactory.of("L64X128MixRandom").create(20261116L);

        for (int trial = 0; trial < 2_000; trial++) {
            int n = 2 + random.nextInt(500);
            double centre = random.nextDouble(-1_000, 1_000);
            double spread = Math.pow(10, random.nextDouble(-3, 2));
            double[] values = new double[n];
            for (int i = 0; i < n; i++) {
                values[i] = centre + spread * random.nextGaussian();
            }

            Descriptive stats = Descriptive.of(values);

            assertThat(stats.n()).isEqualTo(n);
            assertThat(stats.mean()).as("trial %d mean", trial).isCloseTo(TwoPass.mean(values), within(1e-9));
            assertThat(stats.sd()).as("trial %d sd", trial).isCloseTo(TwoPass.sd(values), within(1e-9));
        }
    }

    /** Large offsets with a small spread: where the naive sum-of-squares formula would fail, Welford must not. */
    @Test
    void welfordIsStableWithALargeOffset() {
        double[] values = {1e9 + 4, 1e9 + 7, 1e9 + 13, 1e9 + 16};

        assertThat(Descriptive.of(values).sd()).isCloseTo(Math.sqrt(30), within(1e-9));
        assertThat(Descriptive.fromRollup(4, TwoPass.sum(values), TwoPass.sumOfSquares(values))
                        .sd())
                .isCloseTo(Math.sqrt(30), within(1e-9));
    }

    @Test
    void rollupClampsATinyNegativeVarianceToZero() {
        // Three identical values whose sums were rounded so that n·Σx² is a hair below (Σx)².
        BigDecimal sum = new BigDecimal("0.3");
        BigDecimal sumOfSquares = new BigDecimal("0.0299999999999999");

        Descriptive rollup = Descriptive.fromRollup(3, sum, sumOfSquares);

        assertThat(rollup.sd()).isEqualTo(0.0);
        assertThat(rollup.cvPercent()).isEqualTo(0.0);
    }

    @Test
    void rollupRejectsSumsThatCannotComeFromRealValues() {
        assertThatThrownBy(() -> Descriptive.fromRollup(2, new BigDecimal("10"), new BigDecimal("1")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Descriptive.fromRollup(1, new BigDecimal("10"), new BigDecimal("1")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Descriptive.fromRollup(2, BigDecimal.ONE, new BigDecimal("-1")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Descriptive.fromRollup(-1, BigDecimal.ZERO, BigDecimal.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Descriptive.fromRollup(0, BigDecimal.ONE, BigDecimal.ONE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Descriptive.fromRollup(1, null, BigDecimal.ONE))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsNonFiniteInput() {
        assertThatThrownBy(() -> Descriptive.of(1.0, Double.NaN)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Descriptive.of(Double.POSITIVE_INFINITY)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Descriptive.of(List.of(new BigDecimal("1e400"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Descriptive.of((double[]) null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void recordRefusesNonFiniteComponents() {
        assertThatThrownBy(() -> new Descriptive(2, Double.NaN, 1.0, 1.0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Descriptive(2, 1.0, Double.POSITIVE_INFINITY, 1.0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Descriptive(-1, null, null, null)).isInstanceOf(IllegalArgumentException.class);
    }
}
