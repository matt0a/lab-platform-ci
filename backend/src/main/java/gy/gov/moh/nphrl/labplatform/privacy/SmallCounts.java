package gy.gov.moh.nphrl.labplatform.privacy;

import java.util.Objects;

/**
 * The privacy engine (plan stage 4, (e) and (f); D140, D239, D240, D244, D246): the only maker of the shown types.
 * Pure: no database and no request scope; it takes raw values, the department's effective threshold {@code k} and the
 * {@link Audience}, and returns shown values. Each value is decided on its own (D244): nothing is hidden to protect
 * another value, and a hidden value changes no other.
 *
 * <p><b>The one condition (R0, D240).</b> Small counts are hidden when the audience is {@link Audience#FIGURES_ONLY} or
 * {@code labplatform.privacy.hide-for-record-readers} is on; otherwise the exact values are wrapped in the same types.
 *
 * <ul>
 *   <li><b>R1, R2.</b> A count from 1 to {@code k - 1} is hidden with "Fewer than {@code k}"; 0 and every count from
 *       {@code k} are shown.
 *   <li><b>R5 (D246).</b> A rate, its Wilson interval and its flags are hidden when its numerator or its denominator is
 *       hidden, and not otherwise. With a reliability minimum (the AMR fewer-than-30 rule, D140), a shown rate with
 *       fewer tests is "too few": decided after privacy.
 *   <li><b>R6.</b> A measure is hidden with its {@code n}; a change between two periods when either side is hidden.
 * </ul>
 *
 * <p>{@code k} is the caller's: the department's effective threshold from the configuration, never below
 * {@code labplatform.privacy.minimum-count} and never above {@value PrivacyProperties#HIGHEST_MINIMUM_COUNT}; anything
 * else is refused.
 *
 * <p><b>Not final, and no method is final:</b> the application's one instance is a bean
 * ({@code privacy.internal.PrivacyConfiguration}), and Spring Modulith's observability wraps every bean of a module's
 * API in a CGLIB subclass, which a final class refuses (the application does not start) and through which a final
 * method would run on the proxy's empty fields. A subclass elsewhere cannot make shown values: their constructors are
 * package-private ({@code PrivacyArchitectureTest}).
 */
public class SmallCounts {

    /** Rates and measures from fewer values than this are low confidence ({@code WilsonInterval}, D140). */
    public static final int LOW_CONFIDENCE_BELOW = 30;

    /** A count compared with a previous count below this changes "from N", not in percent (today's rule). */
    public static final int SMALL_PREVIOUS_COUNT = 30;

    /** The normal quantile of a two-sided 95% interval. */
    private static final double Z = 1.96;

    private final PrivacyProperties properties;

    public SmallCounts(PrivacyProperties properties) {
        this.properties = Objects.requireNonNull(properties, "properties");
    }

    /** A count as {@code audience} may see it under the threshold {@code k} (R1, R2). */
    public ShownCount count(long raw, int k, Audience audience) {
        if (raw < 0) {
            throw new IllegalArgumentException("A count is never negative");
        }
        requireThreshold(k);
        if (hides(audience) && raw >= 1 && raw <= k - 1) {
            return new ShownCount(null, k);
        }
        return new ShownCount(raw, null);
    }

    /** A rate of {@code numerator} out of {@code denominator}, with its Wilson 95% interval (R5, D246). */
    public ShownRate rate(long numerator, long denominator, int k, Audience audience) {
        return makeRate(numerator, denominator, k, audience, 0);
    }

    /**
     * A rate as {@link #rate(long, long, int, Audience)}, then the reliability rule: when the shown denominator is above
     * 0 and below {@code reliabilityMinimum}, the rate is "too few" ({@link ShownRate#isTooFew()}) and carries no share.
     *
     * @param reliabilityMinimum the fewest tests a share needs (the AMR {@code minimumTested}, 30); at least 1
     */
    public ShownRate rate(long numerator, long denominator, int k, Audience audience, int reliabilityMinimum) {
        if (reliabilityMinimum < 1) {
            throw new IllegalArgumentException("A reliability minimum is at least 1");
        }
        return makeRate(numerator, denominator, k, audience, reliabilityMinimum);
    }

    /** R5 (D246), then the reliability rule when {@code reliabilityMinimum} is above 0. */
    private ShownRate makeRate(long numerator, long denominator, int k, Audience audience, int reliabilityMinimum) {
        if (denominator < 0 || numerator < 0 || numerator > denominator) {
            throw new IllegalArgumentException("A numerator is between 0 and its denominator");
        }
        ShownCount shownNumerator = count(numerator, k, audience);
        ShownCount shownDenominator = count(denominator, k, audience);
        if (shownNumerator.isHidden() || shownDenominator.isHidden() || denominator == 0) {
            return new ShownRate(shownNumerator, shownDenominator, null, null, null, false, false);
        }
        boolean lowConfidence = denominator < LOW_CONFIDENCE_BELOW;
        if (denominator < reliabilityMinimum) {
            return new ShownRate(shownNumerator, shownDenominator, null, null, null, lowConfidence, true);
        }
        double tests = denominator;
        double rate = numerator / tests;
        double zSquared = Z * Z;
        double scale = 1 + zSquared / tests;
        double centre = (rate + zSquared / (2 * tests)) / scale;
        double halfWidth = Z * Math.sqrt(rate * (1 - rate) / tests + zSquared / (4 * tests * tests)) / scale;
        double lower = numerator == 0 ? 0.0 : Math.max(0.0, centre - halfWidth);
        double upper = numerator == denominator ? 1.0 : Math.min(1.0, centre + halfWidth);
        return new ShownRate(shownNumerator, shownDenominator, rate, lower, upper, lowConfidence, false);
    }

    /**
     * A value derived from {@code n} values (R6): hidden with {@code n}.
     *
     * @param value the measure (a turnaround in minutes, for example); null exactly when {@code n} is 0
     */
    public ShownMeasure measure(Double value, long n, int k, Audience audience) {
        if (n < 0) {
            throw new IllegalArgumentException("A measure is derived from a count that is not negative");
        }
        if ((n == 0) != (value == null)) {
            throw new IllegalArgumentException("A measure has a value exactly when n is above 0");
        }
        if (value != null && !Double.isFinite(value)) {
            throw new IllegalArgumentException("A measure is a finite number");
        }
        ShownCount shownN = count(n, k, audience);
        if (shownN.isHidden() || n == 0) {
            return new ShownMeasure(shownN, null, false);
        }
        return new ShownMeasure(shownN, value, n < LOW_CONFIDENCE_BELOW);
    }

    /**
     * The change of a count from {@code previous} to {@code current} (R6): hidden when either is hidden; against a
     * previous count below {@value #SMALL_PREVIOUS_COUNT}, "from N" ({@link ChangeBasis#FROM_COUNT}); otherwise in
     * percent.
     */
    public ShownChange change(ShownCount current, ShownCount previous) {
        Objects.requireNonNull(current, "current");
        Objects.requireNonNull(previous, "previous");
        if (current.isHidden() || previous.isHidden()) {
            return hiddenChange();
        }
        double now = current.value();
        double before = previous.value();
        if (before < SMALL_PREVIOUS_COUNT) {
            ChangeDirection direction =
                    now == before ? ChangeDirection.NONE : now > before ? ChangeDirection.UP : ChangeDirection.DOWN;
            return new ShownChange(false, direction, ChangeBasis.FROM_COUNT, before);
        }
        return shownChange(((now - before) / before) * 100, ChangeBasis.PERCENT);
    }

    /**
     * The change of a rate in percentage points (R6): hidden when either rate is hidden; absent when either has no share
     * (no tests, or too few).
     */
    public ShownChange change(ShownRate current, ShownRate previous) {
        Objects.requireNonNull(current, "current");
        Objects.requireNonNull(previous, "previous");
        if (current.isHidden() || previous.isHidden()) {
            return hiddenChange();
        }
        if (current.rate() == null || previous.rate() == null) {
            return absentChange();
        }
        return shownChange((current.rate() - previous.rate()) * 100, ChangeBasis.POINTS);
    }

    /**
     * The change of a turnaround in hours (R6), from two measures in minutes: hidden when either is hidden; absent when
     * either has no data. Each side is turned into hours first, as the dashboard does.
     */
    public ShownChange change(ShownMeasure currentMinutes, ShownMeasure previousMinutes) {
        Objects.requireNonNull(currentMinutes, "currentMinutes");
        Objects.requireNonNull(previousMinutes, "previousMinutes");
        if (currentMinutes.isHidden() || previousMinutes.isHidden()) {
            return hiddenChange();
        }
        if (currentMinutes.value() == null || previousMinutes.value() == null) {
            return absentChange();
        }
        double change = Numbers.toHours(currentMinutes.value()) - Numbers.toHours(previousMinutes.value());
        return shownChange(change, ChangeBasis.HOURS);
    }

    /** Whether small counts are hidden for this audience: the one condition of R0. */
    private boolean hides(Audience audience) {
        Objects.requireNonNull(audience, "audience");
        return audience == Audience.FIGURES_ONLY || properties.hideForRecordReaders();
    }

    private void requireThreshold(int k) {
        if (k < properties.minimumCount() || k > PrivacyProperties.HIGHEST_MINIMUM_COUNT) {
            throw new IllegalArgumentException("A threshold is from labplatform.privacy.minimum-count to "
                    + PrivacyProperties.HIGHEST_MINIMUM_COUNT);
        }
    }

    /** A change that rounds to 0.0 at one decimal is "no change", as {@code describeChange} decides it. */
    private static ShownChange shownChange(double change, ChangeBasis basis) {
        if (!Double.isFinite(change)) {
            throw new IllegalArgumentException("A change is a finite number");
        }
        double size = Math.abs(change);
        ChangeDirection direction;
        if (Numbers.number(size, 1).equals("0.0")) {
            direction = ChangeDirection.NONE;
        } else {
            direction = change > 0 ? ChangeDirection.UP : ChangeDirection.DOWN;
        }
        return new ShownChange(false, direction, basis, size);
    }

    private static ShownChange hiddenChange() {
        return new ShownChange(true, null, null, null);
    }

    private static ShownChange absentChange() {
        return new ShownChange(false, null, null, null);
    }
}
