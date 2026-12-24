package gy.gov.moh.nphrl.labplatform.analytics;

import java.math.BigDecimal;
import java.util.Arrays;

/**
 * Independent test oracle: the textbook two-pass sample SD in {@code double} (mean first, then the sum of squared
 * deviations), plus the rollup sums of a vector as exact decimals.
 */
final class TwoPass {

    private TwoPass() {}

    static double mean(double[] values) {
        double sum = 0;
        for (double value : values) {
            sum += value;
        }
        return sum / values.length;
    }

    static double sd(double[] values) {
        double mean = mean(values);
        double squares = 0;
        for (double value : values) {
            double deviation = value - mean;
            squares += deviation * deviation;
        }
        return Math.sqrt(squares / (values.length - 1));
    }

    static BigDecimal sum(double[] values) {
        return Arrays.stream(values).mapToObj(BigDecimal::valueOf).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    static BigDecimal sumOfSquares(double[] values) {
        return Arrays.stream(values)
                .mapToObj(BigDecimal::valueOf)
                .map(value -> value.multiply(value))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
