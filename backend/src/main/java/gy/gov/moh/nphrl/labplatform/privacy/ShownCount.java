package gy.gov.moh.nphrl.labplatform.privacy;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import java.util.Objects;

/**
 * A count of people's samples, results, cultures or isolates as a reader may see it (plan R1, R2, R3): either shown,
 * with its value, or hidden, with the threshold it is under. Made only by {@link SmallCounts}.
 *
 * <p>JSON: {@code {"value": 12, "hidden": false, "fewerThan": null}} for a shown count,
 * {@code {"value": null, "hidden": true, "fewerThan": 5}} for a hidden one, the same object for every hidden raw value
 * under the same threshold.
 *
 * <p>{@link #value()} is the one number accessor: no class outside {@code privacy} may call it
 * ({@code PrivacyArchitectureTest}). The queries {@link #isHidden()} and {@link #isZero()} give the same answer for every
 * hidden raw value. {@code toString()}, {@code equals} and {@code hashCode} use the shown form only; no ordering is
 * offered.
 */
@JsonAutoDetect(
        fieldVisibility = JsonAutoDetect.Visibility.NONE,
        getterVisibility = JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = JsonAutoDetect.Visibility.NONE,
        setterVisibility = JsonAutoDetect.Visibility.NONE,
        creatorVisibility = JsonAutoDetect.Visibility.NONE)
@JsonInclude(JsonInclude.Include.ALWAYS)
@JsonPropertyOrder({"value", "hidden", "fewerThan"})
public final class ShownCount {

    private final Long value;
    private final Integer fewerThan;

    /**
     * @param value the count when shown (not negative), else null
     * @param fewerThan the effective threshold when hidden, else null; exactly one of the two is set
     */
    ShownCount(Long value, Integer fewerThan) {
        if ((value == null) == (fewerThan == null)) {
            throw new IllegalArgumentException("A shown count has a value or a threshold, never both or neither");
        }
        if (value != null && value < 0) {
            throw new IllegalArgumentException("A count is never negative");
        }
        if (fewerThan != null && fewerThan < 2) {
            throw new IllegalArgumentException("A threshold hides at least the count 1");
        }
        this.value = value;
        this.fewerThan = fewerThan;
    }

    /** The count, or null when hidden. The number accessor: read inside {@code privacy} only. */
    @JsonProperty("value")
    public Long value() {
        return value;
    }

    /** Whether the count is hidden (R1). */
    @JsonProperty("hidden")
    public boolean isHidden() {
        return value == null;
    }

    /** The effective threshold {@code k} of a hidden count ("Fewer than {@code k}"), null for a shown one (R3). */
    @JsonProperty("fewerThan")
    public Integer fewerThan() {
        return fewerThan;
    }

    /**
     * True only for a shown 0. A hidden count is never 0 (R2 shows every 0), so this is false for every hidden count and
     * says nothing more than "hidden".
     */
    public boolean isZero() {
        return value != null && value == 0;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof ShownCount count
                && Objects.equals(value, count.value)
                && Objects.equals(fewerThan, count.fewerThan);
    }

    @Override
    public int hashCode() {
        return Objects.hash(value, fewerThan);
    }

    /** The shown text: "1,284", or "Fewer than 5" when hidden. */
    @Override
    public String toString() {
        return value == null ? Labels.fewerThan(fewerThan) : Numbers.count(value);
    }
}
