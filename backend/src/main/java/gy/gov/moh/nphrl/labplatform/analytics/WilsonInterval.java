package gy.gov.moh.nphrl.labplatform.analytics;

/**
 * A rate (for example positivity) with its Wilson score 95% interval ({@code lab-qc-statistics}: "Proportions").
 *
 * <pre>
 * p̂ = x / n, z = 1.96
 * centre     = (p̂ + z²/(2n)) / (1 + z²/n)
 * half-width = z · √( p̂(1 − p̂)/n + z²/(4n²) ) / (1 + z²/n)
 * lower = max(0, centre − half-width), upper = min(1, centre + half-width)
 * </pre>
 *
 * <p>With no tests (n = 0) the rate and interval are suppressed (null), shown as "No tests". With fewer than
 * {@value #LOW_CONFIDENCE_BELOW} tests the interval is returned with {@code lowConfidence = true}. The bounds are
 * exactly 0 when there are no positives and exactly 1 when every test is positive (the exact values of the formula;
 * clamping removes only floating-point noise). Rate and bounds are fractions in [0, 1], full precision.
 *
 * @param positives number of positive results (x)
 * @param n number of tests
 * @param rate x / n, or null when n = 0
 * @param lower lower bound of the 95% interval, or null when n = 0
 * @param upper upper bound of the 95% interval, or null when n = 0
 * @param lowConfidence true when 0 &lt; n &lt; {@value #LOW_CONFIDENCE_BELOW}
 */
public record WilsonInterval(long positives, long n, Double rate, Double lower, Double upper, boolean lowConfidence) {

    /** The normal quantile for a two-sided 95% interval. */
    public static final double Z = 1.96;

    /** Intervals from fewer tests than this are marked low confidence. */
    public static final int LOW_CONFIDENCE_BELOW = 30;

    /** Validates the contract: 0 ≤ positives ≤ n, values finite and within [0, 1], all null exactly when n = 0. */
    public WilsonInterval {
        if (n < 0 || positives < 0 || positives > n) {
            throw new IllegalArgumentException("positives must be between 0 and n, and n must not be negative");
        }
        requireFraction(rate, "rate");
        requireFraction(lower, "lower");
        requireFraction(upper, "upper");
        boolean anyNull = rate == null || lower == null || upper == null;
        if (anyNull != (n == 0)) {
            throw new IllegalArgumentException("rate and bounds are null exactly when n = 0");
        }
    }

    /**
     * The rate and Wilson 95% interval of {@code positives} out of {@code n}.
     *
     * @throws IllegalArgumentException if n is negative or positives is outside [0, n]
     */
    public static WilsonInterval of(long positives, long n) {
        if (n < 0 || positives < 0 || positives > n) {
            throw new IllegalArgumentException("positives must be between 0 and n, and n must not be negative");
        }
        if (n == 0) {
            return new WilsonInterval(0, 0, null, null, null, false);
        }
        double tests = n;
        double rate = positives / tests;
        double zSquared = Z * Z;
        double denominator = 1 + zSquared / tests;
        double centre = (rate + zSquared / (2 * tests)) / denominator;
        double halfWidth = Z * Math.sqrt(rate * (1 - rate) / tests + zSquared / (4 * tests * tests)) / denominator;
        double lower = positives == 0 ? 0.0 : Math.max(0.0, centre - halfWidth);
        double upper = positives == n ? 1.0 : Math.min(1.0, centre + halfWidth);
        return new WilsonInterval(positives, n, rate, lower, upper, n < LOW_CONFIDENCE_BELOW);
    }

    /** True when there were no tests, so rate and interval are suppressed ("No tests"). */
    public boolean suppressed() {
        return n == 0;
    }

    private static void requireFraction(Double value, String name) {
        Finite.requireFiniteOrNull(value, name);
        if (value != null && (value < 0 || value > 1)) {
            throw new IllegalArgumentException(name + " must be within [0, 1]");
        }
    }
}
