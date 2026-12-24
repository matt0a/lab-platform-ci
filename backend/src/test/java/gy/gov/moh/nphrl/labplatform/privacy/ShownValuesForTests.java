package gy.gov.moh.nphrl.labplatform.privacy;

/**
 * The test-only factory of shown values (plan (f), M4.8): tests of any package (the fixtures of {@code exports} and
 * {@code analytics} tests among them) make shown values here, since the shown types' constructors are package-private.
 * It lives in the test sources, so {@code PrivacyArchitectureTest}'s constructor rule, which reads main classes only,
 * does not see it.
 *
 * <p>Shown values are made exactly as the engine makes them for a record reader (every value exact); hidden values as
 * it makes them for a figures-only reader. So a fixture never holds a combination the engine could not produce.
 */
public final class ShownValuesForTests {

    /** The default threshold. */
    public static final int K = PrivacyProperties.DEFAULT_MINIMUM_COUNT;

    private static final SmallCounts ENGINE = new SmallCounts(new PrivacyProperties(K, false));

    private ShownValuesForTests() {}

    /** A shown count. */
    public static ShownCount count(long value) {
        return ENGINE.count(value, K, Audience.RECORD_READER);
    }

    /** A hidden count under the threshold {@code k} ("Fewer than {@code k}"). */
    public static ShownCount hiddenCount(int k) {
        return ENGINE.count(1, k, Audience.FIGURES_ONLY);
    }

    /** A shown rate of {@code numerator} out of {@code denominator}, with its Wilson interval. */
    public static ShownRate rate(long numerator, long denominator) {
        return ENGINE.rate(numerator, denominator, K, Audience.RECORD_READER);
    }

    /** A shown rate under a reliability minimum (too few when {@code 0 < denominator < reliabilityMinimum}). */
    public static ShownRate rate(long numerator, long denominator, int reliabilityMinimum) {
        return ENGINE.rate(numerator, denominator, K, Audience.RECORD_READER, reliabilityMinimum);
    }

    /** A rate hidden by its numerator: a hidden numerator over a shown {@code denominator} (at least {@code K}). */
    public static ShownRate rateWithHiddenNumerator(long denominator) {
        return ENGINE.rate(1, denominator, K, Audience.FIGURES_ONLY);
    }

    /** A rate hidden by its denominator: a shown 0 over a hidden denominator. */
    public static ShownRate rateWithHiddenDenominator() {
        return ENGINE.rate(0, 1, K, Audience.FIGURES_ONLY);
    }

    /** A shown measure of {@code n} values ({@code value} null exactly when {@code n} is 0). */
    public static ShownMeasure measure(Double value, long n) {
        return ENGINE.measure(value, n, K, Audience.RECORD_READER);
    }

    /** A measure hidden with its {@code n}. */
    public static ShownMeasure hiddenMeasure() {
        return ENGINE.measure(1.0, 1, K, Audience.FIGURES_ONLY);
    }

    /** The shown change of a count from {@code previous} to {@code current}. */
    public static ShownChange change(long current, long previous) {
        return ENGINE.change(count(current), count(previous));
    }

    /** A hidden change. */
    public static ShownChange hiddenChange() {
        return ENGINE.change(hiddenCount(K), count(40));
    }

    /** The engine itself, with the default threshold and the D240 setting off. */
    public static SmallCounts engine() {
        return ENGINE;
    }
}
