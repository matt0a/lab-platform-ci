package gy.gov.moh.nphrl.labplatform.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** {@code percentile_cont} against vectors T1–T6 of {@code lab-qc-statistics/test-vectors.md}. */
class PercentilesTest {

    private static final Offset<Double> VECTOR = within(1e-6);

    static Stream<Arguments> vectors() {
        return Stream.of(
                Arguments.of("T1", new double[] {30, 45, 60, 75, 90, 120, 150, 180, 240, 600}, 105.0, 276.0),
                Arguments.of("T2", new double[] {42}, 42.0, 42.0),
                Arguments.of("T3", new double[] {10, 20}, 15.0, 19.0),
                Arguments.of("T4", new double[] {5, 5, 5}, 5.0, 5.0),
                Arguments.of("T6", new double[] {600, 30, 240, 45, 180, 60, 150, 75, 120, 90}, 105.0, 276.0));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("vectors")
    void matchesTheVector(String id, double[] values, double median, double p90) {
        assertThat(Percentiles.cont(values, 0.5)).isCloseTo(median, VECTOR);
        assertThat(Percentiles.cont(values, 0.9)).isCloseTo(p90, VECTOR);
    }

    @ParameterizedTest(name = "{0} from a list")
    @MethodSource("vectors")
    void matchesTheVectorFromAList(String id, double[] values, double median, double p90) {
        List<BigDecimal> decimals =
                Arrays.stream(values).mapToObj(BigDecimal::valueOf).toList();

        assertThat(Percentiles.cont(decimals, 0.5)).isCloseTo(median, VECTOR);
        assertThat(Percentiles.cont(decimals, 0.9)).isCloseTo(p90, VECTOR);
    }

    @Test
    void t5NoValuesGivesNull() {
        assertThat(Percentiles.cont(new double[0], 0.5)).isNull();
        assertThat(Percentiles.cont(List.of(), 0.9)).isNull();
        List<Double> onlyNulls = new ArrayList<>();
        onlyNulls.add(null);
        assertThat(Percentiles.cont(onlyNulls, 0.5)).isNull();
    }

    @Test
    void nullsAreIgnoredLikePostgres() {
        List<Double> values = new ArrayList<>(List.of(10.0, 20.0));
        values.add(null);

        assertThat(Percentiles.cont(values, 0.9)).isCloseTo(19.0, VECTOR);
    }

    @Test
    void doesNotReorderTheCallersArray() {
        double[] values = {600, 30, 240};

        Percentiles.cont(values, 0.5);

        assertThat(values).containsExactly(600, 30, 240);
    }

    @Test
    void endpointsAreTheMinimumAndMaximum() {
        double[] values = {7, 3, 9, 1};

        assertThat(Percentiles.cont(values, 0.0)).isEqualTo(1.0);
        assertThat(Percentiles.cont(values, 1.0)).isEqualTo(9.0);
    }

    @Test
    void rejectsAFractionOutsideZeroToOneOrNonFiniteValues() {
        assertThatThrownBy(() -> Percentiles.cont(new double[] {1}, -0.01))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Percentiles.cont(new double[] {1}, 1.01)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Percentiles.cont(new double[] {1}, Double.NaN))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Percentiles.cont(new double[] {1, Double.NaN}, 0.5))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Percentiles.cont((double[]) null, 0.5)).isInstanceOf(IllegalArgumentException.class);
    }
}
