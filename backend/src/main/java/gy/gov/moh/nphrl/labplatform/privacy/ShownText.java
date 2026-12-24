package gy.gov.moh.nphrl.labplatform.privacy;

import java.util.Objects;

/**
 * The one formatter of shown values (plan (f), "The formatter's contract"; M4.8b): every place where a figure becomes
 * text goes through one of these signatures. Each gives the shown text; "Fewer than {@code k}" for a hidden count and
 * "Hidden" for any other hidden value; and the en dash (U+2013, today's {@code NumberText.NO_VALUE}) for an absent value
 * (no tests, no band, no data, no comparison). A consumer that wants another word for an absent value asks the query
 * first ({@code hasNoTests()}, {@code hasBand()}, {@code hasData()}).
 *
 * <p>Rounding, one rule each, moved unchanged from {@code NumberText} and {@code lib/format.ts}: a count grouped with no
 * decimals ("1,284"); a percent as {@code p * 100} taken to 15 significant digits, then one decimal half up (0.4145 is
 * "41.5"); hours as minutes divided by 60, one decimal half up (252 minutes is "4.2"); a change's size at one decimal
 * half up. Nothing here computes from a hidden value: a hidden value has no number, and its text is the same for every
 * raw value under the same threshold.
 *
 * <p>The public API of {@code privacy} is pinned ({@code PrivacyApiSurfaceTest}): a form found missing is a plan
 * amendment that reopens unit M4-C2, never a quiet addition.
 */
public final class ShownText {

    private ShownText() {}

    /** A count: "1,284"; "Fewer than 5" when hidden. */
    public static String count(ShownCount count) {
        Objects.requireNonNull(count, "count");
        return count.isHidden() ? Labels.fewerThan(count.fewerThan()) : Numbers.count(count.value());
    }

    /**
     * A count with its noun: "1 result", "3 results", "Fewer than 5 results". A hidden count always takes the plural, so
     * the noun never tells 1 from several.
     */
    public static String count(ShownCount count, String singular, String plural) {
        Objects.requireNonNull(count, "count");
        requireNoun(singular);
        requireNoun(plural);
        if (count.isHidden()) {
            return Labels.fewerThan(count.fewerThan()) + " " + plural;
        }
        return Numbers.count(count.value()) + " " + (count.value() == 1 ? singular : plural);
    }

    /** A rate: "41.5%" or "41.5"; "Hidden" when hidden; the en dash with no tests or too few. */
    public static String percent(ShownRate rate, PercentForm form) {
        Objects.requireNonNull(rate, "rate");
        return fraction(rate, rate.rate(), form);
    }

    /** The interval's lower bound: "7.4%" or "7.4"; "Hidden" when hidden; the en dash with no band. */
    public static String lower(ShownRate rate, PercentForm form) {
        Objects.requireNonNull(rate, "rate");
        return fraction(rate, rate.lower(), form);
    }

    /** The interval's upper bound: "20.8%" or "20.8"; "Hidden" when hidden; the en dash with no band. */
    public static String upper(ShownRate rate, PercentForm form) {
        Objects.requireNonNull(rate, "rate");
        return fraction(rate, rate.upper(), form);
    }

    /** The interval: "7.4% to 20.8%" or "7.4 to 20.8"; "Hidden" when hidden; the en dash with no band. */
    public static String interval(ShownRate rate, PercentForm form) {
        Objects.requireNonNull(rate, "rate");
        Objects.requireNonNull(form, "form");
        if (rate.isHidden()) {
            return Labels.HIDDEN;
        }
        if (!rate.hasBand()) {
            return Labels.NO_VALUE;
        }
        return withForm(rate.lower(), form) + " to " + withForm(rate.upper(), form);
    }

    /** A turnaround in minutes as hours, one decimal, no unit: 252 minutes is "4.2"; "Hidden"; the en dash with no data. */
    public static String hours(ShownMeasure minutes) {
        Objects.requireNonNull(minutes, "minutes");
        if (minutes.isHidden()) {
            return Labels.HIDDEN;
        }
        return minutes.value() == null ? Labels.NO_VALUE : Numbers.number(Numbers.toHours(minutes.value()), 1);
    }

    /**
     * A change between periods, without its " vs ..." part: "up 12.0%", "down 3.5 points", "up 1.2 hours", "up from 12",
     * "no change"; "Hidden" when hidden; the en dash when there is nothing to compare.
     */
    public static String change(ShownChange change) {
        Objects.requireNonNull(change, "change");
        if (change.isHidden()) {
            return Labels.HIDDEN;
        }
        if (change.direction() == null) {
            return Labels.NO_VALUE;
        }
        return Labels.change(change.direction(), change.basis(), change.amount());
    }

    private static String fraction(ShownRate rate, Double value, PercentForm form) {
        Objects.requireNonNull(form, "form");
        if (rate.isHidden()) {
            return Labels.HIDDEN;
        }
        return value == null ? Labels.NO_VALUE : withForm(value, form);
    }

    private static String withForm(double proportion, PercentForm form) {
        String digits = Numbers.percentDigits(proportion);
        return form == PercentForm.WITH_SIGN ? digits + "%" : digits;
    }

    private static void requireNoun(String noun) {
        if (noun == null || noun.isBlank()) {
            throw new IllegalArgumentException("A noun is not blank");
        }
    }
}
