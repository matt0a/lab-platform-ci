package gy.gov.moh.nphrl.labplatform.privacy;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * The mark a figure's text carries through a file's layout (plan (f) and M4.12): its kind and its key, so a test can
 * find every figure drawn and check it against its expected text by key ({@code PdfPrivacyIT}, M4.12b). A mark carries
 * no number.
 *
 * <p>The constructor is package-private, and this unit gives no public way to make a mark: the approved text says only
 * that the formatter has "a {@code FigureMark} of kind and key" (M4.8b) and that it is "the {@code FigureMark} that only
 * {@code ShownText} makes" (M4.12, not yet approved). How {@code ShownText} hands a mark to the content that draws a
 * figure is left to M4.12's plan (a gap recorded in M4.8b's evidence); nothing outside {@code privacy} needs one before
 * then.
 */
public final class FigureMark {

    /**
     * Which of {@link ShownText}'s forms the marked text is: a count, a rate's percent, one bound of its interval (the
     * bound named), the interval, a turnaround in hours, or a change between periods.
     */
    public enum Kind {
        COUNT,
        PERCENT,
        LOWER,
        UPPER,
        INTERVAL,
        HOURS,
        CHANGE
    }

    /** A key: 1 to 200 characters, letters, digits and {@code . _ : / -}, starting with a letter. */
    private static final Pattern KEY = Pattern.compile("^[A-Za-z][A-Za-z0-9._:/-]{0,199}$");

    private final Kind kind;
    private final String key;

    FigureMark(Kind kind, String key) {
        this.kind = Objects.requireNonNull(kind, "kind");
        if (key == null || !KEY.matcher(key).matches()) {
            throw new IllegalArgumentException(
                    "A figure's key is 1 to 200 letters, digits or . _ : / -, starting with a letter");
        }
        this.key = key;
    }

    /** The form of the marked text. */
    public Kind kind() {
        return kind;
    }

    /** The figure's key, chosen by the content that draws it (for example {@code kpi:results.volume}). */
    public String key() {
        return key;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof FigureMark mark && kind == mark.kind && key.equals(mark.key);
    }

    @Override
    public int hashCode() {
        return Objects.hash(kind, key);
    }

    @Override
    public String toString() {
        return kind + " " + key;
    }
}
