package gy.gov.moh.nphrl.labplatform.privacy;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import java.util.Objects;

/**
 * A value derived from {@code n} values (a mean, an SD, a percentile such as the turnaround median or 90th percentile,
 * a CV), as a reader may see it (plan R6). Hidden exactly when {@code n} is hidden; with {@code n} a shown 0 it has no
 * data. Made only by {@link SmallCounts}. A turnaround's value is in minutes; {@code ShownText.hours} and
 * {@code PlotValues.hours} turn it into hours, so no consumer converts it itself.
 *
 * <p>JSON: {@code n} (a {@link ShownCount}), {@code value}, {@code lowConfidence}, {@code hidden} and {@code fewerThan}
 * (always null). {@link #value()} is the number accessor, read inside {@code privacy} only. No ordering is offered.
 */
@JsonAutoDetect(
        fieldVisibility = JsonAutoDetect.Visibility.NONE,
        getterVisibility = JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = JsonAutoDetect.Visibility.NONE,
        setterVisibility = JsonAutoDetect.Visibility.NONE,
        creatorVisibility = JsonAutoDetect.Visibility.NONE)
@JsonInclude(JsonInclude.Include.ALWAYS)
@JsonPropertyOrder({"n", "value", "lowConfidence", "hidden", "fewerThan"})
public final class ShownMeasure {

    private final ShownCount n;
    private final Double value;
    private final boolean lowConfidence;

    /**
     * @param n the number of values as shown
     * @param value the measure, null exactly when {@code n} is hidden or a shown 0
     * @param lowConfidence false when hidden or without data
     */
    ShownMeasure(ShownCount n, Double value, boolean lowConfidence) {
        this.n = Objects.requireNonNull(n, "n");
        boolean withoutValue = n.isHidden() || n.isZero();
        if (withoutValue != (value == null)) {
            throw new IllegalArgumentException("A measure has a value exactly when its n is shown and above 0");
        }
        if (value != null && !Double.isFinite(value)) {
            throw new IllegalArgumentException("A measure is a finite number");
        }
        if (withoutValue && lowConfidence) {
            throw new IllegalArgumentException("A measure without a value carries no flag");
        }
        this.value = value;
        this.lowConfidence = lowConfidence;
    }

    /** How many values it is derived from, as shown. */
    @JsonProperty("n")
    public ShownCount n() {
        return n;
    }

    /** The measure, or null when hidden or without data. A number accessor. */
    @JsonProperty("value")
    public Double value() {
        return value;
    }

    /** Hidden with its {@code n} (R6). */
    @JsonProperty("hidden")
    public boolean isHidden() {
        return n.isHidden();
    }

    /** Always null in the JSON: a threshold is carried by hidden counts only (R3). */
    @JsonProperty("fewerThan")
    private Integer fewerThan() {
        return null;
    }

    /** False only when {@code n} is a shown 0; true for a hidden {@code n}, whose value is then hidden. */
    public boolean hasData() {
        return !n.isZero();
    }

    /** True when the shown {@code n} is above 0 and below 30; false when hidden. */
    @JsonProperty("lowConfidence")
    public boolean isLowConfidence() {
        return lowConfidence;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof ShownMeasure shown
                && n.equals(shown.n)
                && Objects.equals(value, shown.value)
                && lowConfidence == shown.lowConfidence;
    }

    @Override
    public int hashCode() {
        return Objects.hash(n, value, lowConfidence);
    }

    /** The shown text: the value at one decimal in its own unit, "Hidden", or the en dash without data. */
    @Override
    public String toString() {
        if (isHidden()) {
            return Labels.HIDDEN;
        }
        return value == null ? Labels.NO_VALUE : Numbers.number(value, 1);
    }
}
