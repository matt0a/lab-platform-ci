package gy.gov.moh.nphrl.labplatform.privacy;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/**
 * The one copy of the display rounding of shown values, moved unchanged from {@code exports.internal.NumberText} and the
 * frontend's {@code lib/format.ts} (plan (f), "Rounding, one rule each"). Rounding is for display only; every input is
 * full precision. Used by the engine (whether a change rounds to "no change") and by the formatter.
 *
 * <ul>
 *   <li>A number: the shortest decimal that round-trips the double ({@link BigDecimal#valueOf}), half up (away from
 *       zero) to its decimals, grouped with "," every three digits; zero carries no minus sign.
 *   <li>A percent: {@code p * 100}, its exact binary value taken to 15 significant digits, then one decimal half up
 *       (0.4145 is "41.5").
 *   <li>Hours: minutes divided by 60 (the same double the dashboard computes).
 * </ul>
 */
final class Numbers {

    private static final int MAX_DECIMALS = 6;

    private static final MathContext FIFTEEN_DIGITS = new MathContext(15, RoundingMode.HALF_UP);

    private static final double MINUTES_PER_HOUR = 60;

    private Numbers() {}

    /** {@code formatNumber(value, decimals)}: "1,284", "1,234,567.9", "0.0" for -0.04 at one decimal. */
    static String number(double value, int decimals) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("Not a finite number");
        }
        if (decimals < 0 || decimals > MAX_DECIMALS) {
            throw new IllegalArgumentException("decimals must be a whole number from 0 to 6");
        }
        return grouped(BigDecimal.valueOf(value).setScale(decimals, RoundingMode.HALF_UP));
    }

    /** A count with thousands separators: "1,284". */
    static String count(long count) {
        return grouped(BigDecimal.valueOf(count));
    }

    /** Minutes as hours, at full precision: {@code minutes / 60}. */
    static double toHours(double minutes) {
        return minutes / MINUTES_PER_HOUR;
    }

    /** A proportion's percent digits without the "%": 0.4145 is "41.5". */
    static String percentDigits(double proportion) {
        if (!Double.isFinite(proportion) || proportion < 0 || proportion > 1) {
            throw new IllegalArgumentException("A proportion runs from 0 to 1");
        }
        double scaled = proportion * 100;
        BigDecimal tidied = new BigDecimal(scaled).round(FIFTEEN_DIGITS);
        return grouped(tidied.setScale(1, RoundingMode.HALF_UP));
    }

    /** Groups the whole part of a rounded number; zero never carries a minus sign (BigDecimal has no negative zero). */
    private static String grouped(BigDecimal rounded) {
        String plain = rounded.abs().toPlainString();
        int point = plain.indexOf('.');
        String whole = point < 0 ? plain : plain.substring(0, point);
        StringBuilder text = new StringBuilder(plain.length() + whole.length() / 3 + 1);
        if (rounded.signum() < 0) {
            text.append('-');
        }
        for (int index = 0; index < whole.length(); index++) {
            if (index > 0 && (whole.length() - index) % 3 == 0) {
                text.append(',');
            }
            text.append(whole.charAt(index));
        }
        if (point >= 0) {
            text.append(plain, point, plain.length());
        }
        return text.toString();
    }
}
