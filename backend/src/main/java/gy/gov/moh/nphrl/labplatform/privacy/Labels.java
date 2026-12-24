package gy.gov.moh.nphrl.labplatform.privacy;

/**
 * The fixed words of shown values (plan R3, R11): "Fewer than {@code k}" for a hidden count, "Hidden" for any other
 * hidden value, and the en dash for an absent one (no tests, no band, no data, no comparison), as the dashboard's tables
 * write it.
 */
final class Labels {

    /** Any hidden value other than a count (a rate, an interval, a measure, a change). */
    static final String HIDDEN = "Hidden";

    /** An absent value: an en dash ({@code NumberText.NO_VALUE}, U+2013). */
    static final String NO_VALUE = "\u2013";

    /** "no change": a change that rounds to 0.0, or two equal small counts. */
    static final String NO_CHANGE = "no change";

    private Labels() {}

    /** A hidden count: "Fewer than 5" with the effective threshold. */
    static String fewerThan(int k) {
        return "Fewer than " + k;
    }

    /**
     * A shown change, without its " vs ..." part, in the plan's words ((f), the signature of {@code change}): "up 12.0%",
     * "down 3.5 points", "up 1.2 hours", "up from 12", "no change". The basis and the rounding are today's
     * {@code describeChange}; today's PDF and tiles write a rate's change as "pts", and they keep that until Part 2
     * routes them through this formatter (M4.10b, M4.10c), which will change their text to "points".
     */
    static String change(ChangeDirection direction, ChangeBasis basis, double amount) {
        if (direction == ChangeDirection.NONE) {
            return NO_CHANGE;
        }
        String way = direction == ChangeDirection.UP ? "up" : "down";
        return switch (basis) {
            case FROM_COUNT -> way + " from " + Numbers.number(amount, 0);
            case PERCENT -> way + " " + Numbers.number(amount, 1) + "%";
            case POINTS -> way + " " + Numbers.number(amount, 1) + " points";
            case HOURS -> way + " " + Numbers.number(amount, 1) + " hours";
        };
    }
}
