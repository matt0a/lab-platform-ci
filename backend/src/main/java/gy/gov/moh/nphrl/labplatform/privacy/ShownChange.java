package gy.gov.moh.nphrl.labplatform.privacy;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import java.util.Objects;

/**
 * The change of a figure between two periods, as a reader may see it (plan R6), with its basis as
 * {@code KpiStates.describeChange} and {@code kpiText.ts} decide it today. Made only by {@link SmallCounts}, from two
 * shown values of the same kind. Three states:
 *
 * <ul>
 *   <li><b>Hidden</b> when either period's value is hidden (the change and one value would give the other):
 *       {@link #direction()}, {@link #basis()} and the amount are null, whatever the raw values were.
 *   <li><b>Absent</b> when either period has no value to compare (a rate with no tests or too few, a measure without
 *       data): not hidden, and {@link #direction()} and {@link #basis()} are null. Shown as the en dash.
 *   <li><b>Shown</b>: {@link #direction()} and {@link #basis()} set, and the amount: the size of the change, never
 *       negative, in percent ({@link ChangeBasis#PERCENT}), percentage points ({@link ChangeBasis#POINTS}) or hours
 *       ({@link ChangeBasis#HOURS}), or the previous count itself ({@link ChangeBasis#FROM_COUNT}).
 * </ul>
 *
 * <p>JSON: {@code direction}, {@code basis}, {@code amount}, {@code hidden}, {@code fewerThan} (always null).
 * {@link #amount()} is the number accessor, read inside {@code privacy} only. No ordering is offered.
 */
@JsonAutoDetect(
        fieldVisibility = JsonAutoDetect.Visibility.NONE,
        getterVisibility = JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = JsonAutoDetect.Visibility.NONE,
        setterVisibility = JsonAutoDetect.Visibility.NONE,
        creatorVisibility = JsonAutoDetect.Visibility.NONE)
@JsonInclude(JsonInclude.Include.ALWAYS)
@JsonPropertyOrder({"direction", "basis", "amount", "hidden", "fewerThan"})
public final class ShownChange {

    private final boolean hidden;
    private final ChangeDirection direction;
    private final ChangeBasis basis;
    private final Double amount;

    /**
     * @param hidden whether either side was hidden; then the other three are null
     * @param direction null when hidden or absent
     * @param basis null exactly when {@code direction} is
     * @param amount null exactly when {@code direction} is; finite and not negative otherwise
     */
    ShownChange(boolean hidden, ChangeDirection direction, ChangeBasis basis, Double amount) {
        if ((direction == null) != (basis == null) || (direction == null) != (amount == null)) {
            throw new IllegalArgumentException("A change has a direction, a basis and an amount together or none");
        }
        if (hidden && direction != null) {
            throw new IllegalArgumentException("A hidden change carries no direction, basis or amount");
        }
        if (amount != null && (!Double.isFinite(amount) || amount < 0)) {
            throw new IllegalArgumentException("A change's amount is finite and not negative");
        }
        this.hidden = hidden;
        this.direction = direction;
        this.basis = basis;
        this.amount = amount;
    }

    /** Hidden when either period's value is hidden (R6). */
    @JsonProperty("hidden")
    public boolean isHidden() {
        return hidden;
    }

    /** {@code UP}, {@code DOWN} or {@code NONE}; null when hidden or absent. */
    @JsonProperty("direction")
    public ChangeDirection direction() {
        return direction;
    }

    /** What the change is measured in; null when hidden or absent (never decided from a hidden value). */
    @JsonProperty("basis")
    public ChangeBasis basis() {
        return basis;
    }

    /** The size of the change in its basis (never negative), or the previous count for {@code FROM_COUNT}; null when hidden or absent. A number accessor. */
    @JsonProperty("amount")
    public Double amount() {
        return amount;
    }

    /** Always null in the JSON: a threshold is carried by hidden counts only (R3). */
    @JsonProperty("fewerThan")
    private Integer fewerThan() {
        return null;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof ShownChange shown
                && hidden == shown.hidden
                && direction == shown.direction
                && basis == shown.basis
                && Objects.equals(amount, shown.amount);
    }

    @Override
    public int hashCode() {
        return Objects.hash(hidden, direction, basis, amount);
    }

    /** The shown text: "up 12.0%", "down 3.5 points", "up 1.2 hours", "up from 12", "no change", "Hidden" or the en dash. */
    @Override
    public String toString() {
        if (hidden) {
            return Labels.HIDDEN;
        }
        return direction == null ? Labels.NO_VALUE : Labels.change(direction, basis, amount);
    }
}
