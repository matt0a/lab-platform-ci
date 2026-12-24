package gy.gov.moh.nphrl.labplatform.privacy;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import java.util.Objects;

/**
 * A rate (a fraction in [0, 1]) with its Wilson score 95% interval, as a reader may see it (plan R5, D246). Made only by
 * {@link SmallCounts}.
 *
 * <ul>
 *   <li><b>Hidden</b> exactly when its numerator count or its denominator count is hidden; then the rate, both bounds
 *       and every flag are null or false, whatever the raw values were. A rate whose numerator is shown is shown, also
 *       when the remainder (denominator minus numerator) is a small count (D246).
 *   <li><b>No tests</b> when its denominator is a shown 0: rate and bounds null ({@link #hasNoTests()}).
 *   <li><b>Too few</b> when the engine was given a reliability minimum (the AMR fewer-than-30 rule, D140, R5) and the
 *       shown denominator is above 0 and below it: decided after privacy, so never for a hidden rate. The share and its
 *       bounds are then null; the counts stay as privacy decides them ({@link #isTooFew()}).
 *   <li><b>Low confidence</b> when the shown denominator is above 0 and below {@value SmallCounts#LOW_CONFIDENCE_BELOW};
 *       false when hidden.
 * </ul>
 *
 * <p>JSON: {@code numerator} and {@code denominator} (each a {@link ShownCount}), {@code rate}, {@code lower},
 * {@code upper}, {@code lowConfidence}, {@code tooFew}, {@code hidden} and {@code fewerThan} (always null: R3 puts a
 * threshold on hidden counts only). The number accessors {@link #rate()}, {@link #lower()} and {@link #upper()} are read
 * inside {@code privacy} only ({@code PrivacyArchitectureTest}). No ordering is offered.
 */
@JsonAutoDetect(
        fieldVisibility = JsonAutoDetect.Visibility.NONE,
        getterVisibility = JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = JsonAutoDetect.Visibility.NONE,
        setterVisibility = JsonAutoDetect.Visibility.NONE,
        creatorVisibility = JsonAutoDetect.Visibility.NONE)
@JsonInclude(JsonInclude.Include.ALWAYS)
@JsonPropertyOrder({
    "numerator",
    "denominator",
    "rate",
    "lower",
    "upper",
    "lowConfidence",
    "tooFew",
    "hidden",
    "fewerThan"
})
public final class ShownRate {

    private final ShownCount numerator;
    private final ShownCount denominator;
    private final Double rate;
    private final Double lower;
    private final Double upper;
    private final boolean lowConfidence;
    private final boolean tooFew;

    /**
     * @param numerator the numerator as shown
     * @param denominator the denominator as shown
     * @param rate the rate, null when hidden, with no tests or too few
     * @param lower the lower bound, null exactly when {@code rate} is
     * @param upper the upper bound, null exactly when {@code rate} is
     * @param lowConfidence false when hidden
     * @param tooFew false when hidden
     */
    ShownRate(
            ShownCount numerator,
            ShownCount denominator,
            Double rate,
            Double lower,
            Double upper,
            boolean lowConfidence,
            boolean tooFew) {
        this.numerator = Objects.requireNonNull(numerator, "numerator");
        this.denominator = Objects.requireNonNull(denominator, "denominator");
        boolean hidden = numerator.isHidden() || denominator.isHidden();
        if ((rate == null) != (lower == null) || (rate == null) != (upper == null)) {
            throw new IllegalArgumentException("A rate and its bounds are shown together or not at all");
        }
        if (hidden && (rate != null || lowConfidence || tooFew)) {
            throw new IllegalArgumentException("A hidden rate carries no value and no flag");
        }
        if (tooFew && rate != null) {
            throw new IllegalArgumentException("A rate with too few tests carries no share");
        }
        if (denominator.isZero() && (rate != null || lowConfidence || tooFew)) {
            throw new IllegalArgumentException("A rate with no tests carries no value and no flag");
        }
        this.rate = rate;
        this.lower = lower;
        this.upper = upper;
        this.lowConfidence = lowConfidence;
        this.tooFew = tooFew;
    }

    /** The numerator count as shown (it answers for itself). */
    @JsonProperty("numerator")
    public ShownCount numerator() {
        return numerator;
    }

    /** The denominator count as shown (it answers for itself). */
    @JsonProperty("denominator")
    public ShownCount denominator() {
        return denominator;
    }

    /** The rate, a fraction in [0, 1]; null when hidden, with no tests or too few. A number accessor. */
    @JsonProperty("rate")
    public Double rate() {
        return rate;
    }

    /** The interval's lower bound, a fraction; null exactly when {@link #rate()} is. A number accessor. */
    @JsonProperty("lower")
    public Double lower() {
        return lower;
    }

    /** The interval's upper bound, a fraction; null exactly when {@link #rate()} is. A number accessor. */
    @JsonProperty("upper")
    public Double upper() {
        return upper;
    }

    /** Hidden with its numerator or its denominator (R5, D246), and not otherwise. */
    @JsonProperty("hidden")
    public boolean isHidden() {
        return numerator.isHidden() || denominator.isHidden();
    }

    /** Always null in the JSON: a threshold is carried by hidden counts only (R3). */
    @JsonProperty("fewerThan")
    private Integer fewerThan() {
        return null;
    }

    /** True only when the denominator is a shown 0 ("No tests"). */
    public boolean hasNoTests() {
        return denominator.isZero();
    }

    /** True when the shown denominator is above 0 and below 30; false when hidden. */
    @JsonProperty("lowConfidence")
    public boolean isLowConfidence() {
        return lowConfidence;
    }

    /** True when both bounds are shown. */
    public boolean hasBand() {
        return lower != null && upper != null;
    }

    /** The AMR reliability rule, computed after privacy: true when shown and too few were tested; false when hidden. */
    @JsonProperty("tooFew")
    public boolean isTooFew() {
        return tooFew;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof ShownRate shown
                && numerator.equals(shown.numerator)
                && denominator.equals(shown.denominator)
                && Objects.equals(rate, shown.rate)
                && Objects.equals(lower, shown.lower)
                && Objects.equals(upper, shown.upper)
                && lowConfidence == shown.lowConfidence
                && tooFew == shown.tooFew;
    }

    @Override
    public int hashCode() {
        return Objects.hash(numerator, denominator, rate, lower, upper, lowConfidence, tooFew);
    }

    /** The shown text: "41.5%", "Hidden", or the en dash with no tests or too few. */
    @Override
    public String toString() {
        if (isHidden()) {
            return Labels.HIDDEN;
        }
        return rate == null ? Labels.NO_VALUE : Numbers.percentDigits(rate) + "%";
    }
}
