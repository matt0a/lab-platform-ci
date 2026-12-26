package gy.gov.moh.nphrl.labplatform.analytics;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Collection;

/**
 * Continuous percentiles, identical to PostgreSQL {@code percentile_cont} ({@code lab-qc-statistics}: "Turnaround
 * time"), used for the TAT median and P90.
 *
 * <p>The values are sorted; with {@code h = (n − 1) · p} (0-based), the result is
 * {@code x[⌊h⌋] + (h − ⌊h⌋) · (x[⌈h⌉] − x[⌊h⌋])}, and exactly {@code x[h]} when h is a whole number. This is the
 * formula and the {@code double precision} arithmetic of PostgreSQL's {@code percentile_cont(float8)}, so the Java
 * and SQL results agree. No values gives null. Excluding unreleased results and negative durations is the caller's
 * job (the metric), not this function's.
 */
public final class Percentiles {

    private Percentiles() {}

    /**
     * The {@code fraction} percentile of {@code values} by linear interpolation; the caller's array is not modified.
     *
     * @param values the values, in any order
     * @param fraction the percentile as a fraction in [0, 1] (0.5 = median, 0.9 = P90)
     * @return the percentile, or null when there are no values
     * @throws IllegalArgumentException if {@code values} is null, a value is not finite, or {@code fraction} is not
     *     in [0, 1]
     */
    public static Double cont(double[] values, double fraction) {
        if (values == null) {
            throw new IllegalArgumentException("values must not be null");
        }
        for (double value : values) {
            Finite.require(value, "value");
        }
        return interpolate(values.clone(), fraction);
    }

    /**
     * As {@link #cont(double[], double)} for boxed or decimal values (for example durations read from SQL); nulls are
     * ignored, as {@code percentile_cont} ignores NULL.
     *
     * @throws IllegalArgumentException if {@code values} is null, a value is not finite or outside the double range,
     *     or {@code fraction} is not in [0, 1]
     */
    public static Double cont(Collection<? extends Number> values, double fraction) {
        if (values == null) {
            throw new IllegalArgumentException("values must not be null");
        }
        double[] doubles = new double[values.size()];
        int count = 0;
        for (Number value : values) {
            if (value == null) {
                continue;
            }
            doubles[count++] = value instanceof BigDecimal decimal
                    ? Finite.toDouble(decimal, "value")
                    : Finite.require(value.doubleValue(), "value");
        }
        return interpolate(Arrays.copyOf(doubles, count), fraction);
    }

    private static Double interpolate(double[] values, double fraction) {
        if (!(fraction >= 0 && fraction <= 1)) {
            throw new IllegalArgumentException("fraction must be within [0, 1]");
        }
        if (values.length == 0) {
            return null;
        }
        Arrays.sort(values);
        double position = fraction * (values.length - 1);
        int lowerRow = (int) Math.floor(position);
        int upperRow = (int) Math.ceil(position);
        double first = values[lowerRow];
        if (lowerRow == upperRow) {
            return first;
        }
        double second = values[upperRow];
        double proportion = position - lowerRow;
        double difference = second - first;
        // PostgreSQL's form; the weighted form gives the same value when the difference itself overflows.
        double result = Double.isFinite(difference)
                ? first + difference * proportion
                : (1 - proportion) * first + proportion * second;
        return Finite.orNull(result);
    }
}
