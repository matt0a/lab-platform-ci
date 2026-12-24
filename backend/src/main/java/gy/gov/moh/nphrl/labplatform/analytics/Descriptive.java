package gy.gov.moh.nphrl.labplatform.analytics;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.Arrays;
import java.util.Collection;

/**
 * Descriptive statistics of numeric values ({@code lab-qc-statistics}: "Descriptive statistics").
 *
 * <ul>
 *   <li>{@code n}: number of values, nulls excluded.
 *   <li>{@code mean}: {@code Σx / n}; null when n = 0 (or, from rollup sums only, when it is beyond the double
 *       range).
 *   <li>{@code sd}: sample standard deviation {@code √(Σ(x − x̄)² / (n − 1))}; null when n &lt; 2, never 0 for
 *       "unknown". Identical values give exactly 0.
 *   <li>{@code cvPercent}: {@code sd / mean × 100}; null when sd is null or the mean is exactly 0. Identical
 *       values give exactly 0.
 * </ul>
 *
 * <p>Values are full precision; the frontend rounds for display. See the package documentation for why these are
 * doubles and when decimals are used internally.
 *
 * @param n number of values (nulls excluded)
 * @param mean arithmetic mean, or null
 * @param sd sample standard deviation (n − 1 denominator), or null
 * @param cvPercent coefficient of variation in percent, or null
 */
public record Descriptive(long n, Double mean, Double sd, Double cvPercent) {

    /**
     * A negative rollup variance numerator {@code n·Σx² − (Σx)²} is clamped to 0 when its magnitude is at most this
     * fraction of {@code n·Σx²} (rounding in sums that were computed in floating point); beyond it the sums cannot
     * come from real values and are rejected.
     */
    static final BigDecimal ROLLUP_NEGATIVE_TOLERANCE = new BigDecimal("1e-6");

    private static final MathContext PRECISION = MathContext.DECIMAL128;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final Descriptive EMPTY = new Descriptive(0, null, null, null);

    /** Validates the contract: n ≥ 0, every value finite or null, nothing defined for n = 0. */
    public Descriptive {
        if (n < 0) {
            throw new IllegalArgumentException("n must not be negative");
        }
        Finite.requireFiniteOrNull(mean, "mean");
        Finite.requireFiniteOrNull(sd, "sd");
        Finite.requireFiniteOrNull(cvPercent, "cvPercent");
        if (n == 0 && (mean != null || sd != null || cvPercent != null)) {
            throw new IllegalArgumentException("no statistics are defined for n = 0");
        }
        if (sd != null && sd < 0) {
            throw new IllegalArgumentException("sd must not be negative");
        }
    }

    /**
     * Statistics of {@code values}. Mean from the exact decimal sum; SD from Welford's single-pass algorithm on the
     * values scaled by a power of two (exact) so that no intermediate overflows.
     *
     * @throws IllegalArgumentException if {@code values} is null or contains NaN or an infinity
     */
    public static Descriptive of(double... values) {
        if (values == null) {
            throw new IllegalArgumentException("values must not be null");
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (double value : values) {
            sum = sum.add(BigDecimal.valueOf(Finite.require(value, "value")));
        }
        return compute(values, sum);
    }

    /**
     * Statistics of {@code values} (for example {@code value_numeric} read as {@link BigDecimal}); nulls are
     * excluded.
     *
     * @throws IllegalArgumentException if {@code values} is null or a value is not finite or is outside the double
     *     range
     */
    public static Descriptive of(Collection<? extends Number> values) {
        if (values == null) {
            throw new IllegalArgumentException("values must not be null");
        }
        double[] doubles = new double[values.size()];
        int count = 0;
        BigDecimal sum = BigDecimal.ZERO;
        for (Number value : values) {
            if (value == null) {
                continue;
            }
            BigDecimal decimal = Finite.decimal(value, "value");
            doubles[count++] = Finite.toDouble(decimal, "value");
            sum = sum.add(decimal);
        }
        return compute(Arrays.copyOf(doubles, count), sum);
    }

    /**
     * Statistics from rollup sums (for example {@code daily_result_stats}): {@code s² = (n·Σx² − (Σx)²) / (n(n − 1))},
     * evaluated exactly in decimal, with a slightly negative numerator (floating-point rounding upstream) clamped to
     * 0.
     *
     * @param count number of values
     * @param sum Σx
     * @param sumOfSquares Σx²
     * @throws IllegalArgumentException if a sum is null, the count or Σx² is negative, or the sums are inconsistent
     *     (non-zero sums for n = 0, or a variance numerator negative beyond {@link #ROLLUP_NEGATIVE_TOLERANCE})
     */
    public static Descriptive fromRollup(long count, BigDecimal sum, BigDecimal sumOfSquares) {
        if (count < 0) {
            throw new IllegalArgumentException("count must not be negative");
        }
        if (sum == null || sumOfSquares == null) {
            throw new IllegalArgumentException("sum and sumOfSquares must not be null");
        }
        if (sumOfSquares.signum() < 0) {
            throw new IllegalArgumentException("sumOfSquares must not be negative");
        }
        if (count == 0) {
            if (sum.signum() != 0 || sumOfSquares.signum() != 0) {
                throw new IllegalArgumentException("sums must be 0 when count is 0");
            }
            return EMPTY;
        }
        BigDecimal n = BigDecimal.valueOf(count);
        BigDecimal exactMean = sum.divide(n, PRECISION);
        Double mean = Finite.orNull(exactMean.doubleValue());
        BigDecimal scaledSquares = n.multiply(sumOfSquares);
        BigDecimal numerator = scaledSquares.subtract(sum.multiply(sum));
        if (numerator.signum() < 0) {
            if (numerator.negate().compareTo(scaledSquares.multiply(ROLLUP_NEGATIVE_TOLERANCE)) > 0) {
                throw new IllegalArgumentException("rollup sums are inconsistent (negative variance)");
            }
            numerator = BigDecimal.ZERO;
        }
        if (count == 1) {
            return new Descriptive(1, mean, null, null);
        }
        BigDecimal variance = numerator.divide(n.multiply(BigDecimal.valueOf(count - 1)), PRECISION);
        BigDecimal exactSd = variance.sqrt(PRECISION);
        Double sd = Finite.orNull(exactSd.doubleValue());
        Double cv = sd == null || exactMean.signum() == 0
                ? null
                : Finite.orNull(
                        exactSd.multiply(HUNDRED).divide(exactMean, PRECISION).doubleValue());
        return new Descriptive(count, mean, sd, cv);
    }

    private static Descriptive compute(double[] values, BigDecimal exactSum) {
        int n = values.length;
        if (n == 0) {
            return EMPTY;
        }
        // |mean| <= max |x|, so the correctly rounded mean of finite values is always finite.
        double mean = exactSum.divide(BigDecimal.valueOf(n), PRECISION).doubleValue();
        if (n == 1) {
            return new Descriptive(1, mean, null, null);
        }

        // Scale by 2^-exponent (exact: only the exponent changes) so every scaled |x| < 2 and Welford's
        // differences and running sum of squares cannot overflow, whatever the magnitude of the input.
        double maxAbs = 0;
        for (double value : values) {
            maxAbs = Math.max(maxAbs, Math.abs(value));
        }
        int exponent = maxAbs == 0 ? 0 : Math.getExponent(maxAbs);

        // Welford: running mean and running sum of squared deviations (M2).
        double runningMean = 0;
        double m2 = 0;
        int k = 0;
        for (double value : values) {
            double x = Math.scalb(value, -exponent);
            k++;
            double delta = x - runningMean;
            runningMean += delta / k;
            m2 += delta * (x - runningMean);
        }
        double scaledSd = Math.sqrt(Math.max(0, m2) / (n - 1));
        Double sd = Finite.orNull(Math.scalb(scaledSd, exponent));
        Double cv = sd == null || mean == 0 ? null : Finite.orNull(scaledSd / Math.scalb(mean, -exponent) * 100);
        return new Descriptive(n, mean, sd, cv);
    }
}
