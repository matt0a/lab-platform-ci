package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.LimitQc;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.ResultForm;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * The plausible range of a numeric QC test's control readings (plan S2.16, D69), and of a qualitative test's limit
 * control readings (S3.13 U4a, D107; see {@link #of(LimitQc, String)}): the {@code minimum} and
 * {@code maximum} of the value field in the test's current form version, both included, which the forms publish as the
 * plausible measurement range. QC entry refuses a reading outside it (a typing error such as a negative glucose or
 * 99999), with the field message {@link #message()}. The loader makes sure every configured lot's target mean ± 10 SD
 * lies inside it, so a reading the Westgard rules should flag (from 3 SD) is never refused by the range.
 *
 * @param minimum the lowest value accepted
 * @param maximum the highest value accepted
 * @param testName the test's display name, e.g. {@code Glucose}
 * @param unit the test's unit, e.g. {@code mmol/L}
 * @param decimals the test's display precision ({@code x-decimals})
 */
record QcPlausibleRange(BigDecimal minimum, BigDecimal maximum, String testName, String unit, int decimals) {

    QcPlausibleRange {
        Objects.requireNonNull(minimum, "minimum");
        Objects.requireNonNull(maximum, "maximum");
        Objects.requireNonNull(testName, "testName");
        Objects.requireNonNull(unit, "unit");
        if (minimum.compareTo(maximum) > 0 || decimals < 0) {
            throw new IllegalArgumentException("a plausible range needs minimum <= maximum and decimals >= 0");
        }
    }

    /**
     * The range of a test's current form: empty for a qualitative test, and for a numeric test whose value field has
     * no {@code minimum} or no {@code maximum} (the loader refuses that for every numeric test with QC).
     */
    static Optional<QcPlausibleRange> of(ResultForm form) {
        if (!form.numeric() || form.plausibleRange() == null || form.unit() == null || form.displayDecimals() == null) {
            return Optional.empty();
        }
        return Optional.of(new QcPlausibleRange(
                form.plausibleRange().low(),
                form.plausibleRange().high(),
                form.testName(),
                form.unit(),
                form.displayDecimals()));
    }

    /**
     * The range of a qualitative test's limit controls (S3.13 U4a, D107): its value field's {@code minimum} and
     * {@code maximum}, {@code x-unit} and {@code x-decimals}, as the QC configuration gives them (the test has no unit of
     * its own), e.g. "Enter an HIV Ag/Ab ELISA value between 0.000 and 4.000 OD.".
     *
     * @param testName the test's display name
     */
    static QcPlausibleRange of(LimitQc limits, String testName) {
        return new QcPlausibleRange(
                limits.plausibleRange().low(),
                limits.plausibleRange().high(),
                testName,
                limits.unit(),
                limits.displayDecimals());
    }

    /** True if {@code minimum <= value <= maximum}, compared exactly. */
    boolean contains(BigDecimal value) {
        return value.compareTo(minimum) >= 0 && value.compareTo(maximum) <= 0;
    }

    /**
     * The field message, e.g. "Enter a glucose value between 0.5 and 60.0 mmol/L.". The rule (b1's form copies it):
     *
     * <ul>
     *   <li>the test name, trimmed, with its first word kept exactly as written when it has an upper-case letter after
     *       its first character (WBC, HbA1c, MCV) or is longer than one character and has no lower-case letter (T4,
     *       B12, CO2), otherwise with its first letter in lower case (Glucose → glucose);
     *   <li>the article as the name is read: a first word kept as written is an abbreviation read letter by letter, so
     *       it takes "an" when its first letter's name starts with a vowel sound (A, E, F, H, I, L, M, N, O, R, S, X: "an
     *       HIV Ag/Ab ELISA", "an RPR", "an HbA1c", "an MCV") and "a" otherwise ("a WBC count", "a T4"); any other name
     *       takes "an" when it starts with a, e, i or o and "a" otherwise ("an iron", "a glucose", "a urea"). A known
     *       limit: an abbreviation said as a word is still read letter by letter ("an SARS"); no such QC test is
     *       configured;
     *   <li>each bound with the test's display decimals, or with its own decimals where it has more (trailing zeros
     *       ignored), so a bound is never shown rounded.
     * </ul>
     */
    String message() {
        String name = sentenceName(testName);
        return "Enter " + article(name) + " " + name + " value between " + format(minimum) + " and " + format(maximum)
                + " " + unit + ".";
    }

    /** Letters whose spoken names start with a vowel sound ("ay", "ee", "ef", "aitch", ...). */
    private static final String VOWEL_SOUND_LETTERS = "AEFHILMNORSX";

    /** "a" or "an" before {@code name}, as it is read (see {@link #message()}). */
    private static String article(String name) {
        if (name.isEmpty()) {
            return "a";
        }
        char first = name.charAt(0);
        if (keptAsWritten(name)) {
            return VOWEL_SOUND_LETTERS.indexOf(Character.toUpperCase(first)) >= 0 ? "an" : "a";
        }
        return "aeio".indexOf(Character.toLowerCase(first)) >= 0 ? "an" : "a";
    }

    private String format(BigDecimal bound) {
        int scale = Math.max(decimals, Math.max(0, bound.stripTrailingZeros().scale()));
        return bound.setScale(scale, RoundingMode.UNNECESSARY).toPlainString();
    }

    private static String sentenceName(String name) {
        String trimmed = name.strip();
        if (trimmed.isEmpty() || keptAsWritten(trimmed)) {
            return trimmed;
        }
        return trimmed.substring(0, 1).toLowerCase(Locale.ROOT) + trimmed.substring(1);
    }

    /**
     * True if the first word of the (stripped) name is kept as written: it has an upper-case letter after its first
     * character, or is longer than one character with no lower-case letter.
     */
    private static boolean keptAsWritten(String trimmed) {
        int end = trimmed.indexOf(' ');
        String firstWord = end < 0 ? trimmed : trimmed.substring(0, end);
        boolean capitalAfterFirst = firstWord.codePoints().skip(1).anyMatch(Character::isUpperCase);
        boolean noLowerCase = firstWord.codePointCount(0, firstWord.length()) > 1
                && firstWord.codePoints().noneMatch(Character::isLowerCase);
        return capitalAfterFirst || noLowerCase;
    }
}
