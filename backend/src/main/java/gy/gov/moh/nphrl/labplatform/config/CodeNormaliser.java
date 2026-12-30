package gy.gov.moh.nphrl.labplatform.config;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * <b>The one normalisation of outside values before matching</b> (main-application plan, stage 6, 5e (g); step M6.8a):
 * {@link ReferenceCodes#resolve} matches an outside value by this form, and the config loader computes the same form of
 * every code-map release value when it loads it, so the two always agree. Public, so that a later importer normalises as
 * stage 6 does (Amendment 27 (g)).
 *
 * <p>In this order:
 * <ol>
 *   <li>the soft hyphen (U+00AD) and the zero-width characters (U+200B, U+200C, U+200D, U+2060, U+FEFF) removed;
 *   <li>Unicode NFKC (compatibility forms such as full-width letters and ligatures become their plain letters, and the
 *       non-breaking hyphen becomes U+2010);
 *   <li>the look-alike dashes (U+2010, U+2011, the en dash U+2013, the minus sign U+2212) written as "-";
 *   <li>every run of white space and space separators collapsed to one space, and the ends trimmed;
 *   <li>case folded with {@link Locale#ROOT}: upper case first, then lower case, so that a letter whose upper case is two
 *       letters matches them (for example the small sharp s, U+00DF, and "SS"; not the capital one, U+1E9E, which gives
 *       the small one and is refused, below);
 *   <li>NFKC once more, so the result is always in NFKC.
 * </ol>
 *
 * The invisible characters are removed <b>before</b> NFKC (unit M6-U3's code review round 1, finding 8): an invisible
 * character between a letter and a combining mark blocks their composition, so removing it after NFKC left a decomposed
 * text ({@code e}, U+200B, U+0301 gave {@code e} + U+0301, which never matched the composed {@code é}). NFKC produces
 * none of these characters, so removing them first changes nothing else. The last NFKC is for the case folding, which
 * for a few letters writes a letter and a combining mark that NFKC composes (the upper case of U+01F0 is "J" and
 * U+030C, whose lower case is "j" and U+030C); the steps between write only ASCII hyphens and spaces. The dashes and
 * invisible characters are those of {@code docs/DEFERRED.md} item 54's list. A value that is only invisible characters
 * and spaces normalises to the empty text, which matches nothing.
 *
 * <p>An unevenness, kept on purpose (register item 177 (d)): the controls U+001C to U+001F count as spacing at the ends
 * of a value (the trim is {@link String#strip()}, which follows {@link Character#isWhitespace}) but not inside it (the
 * white-space pattern does not hold them). It is harmless, because a release file refuses every such character, so no
 * stored value holds one; and the output stays as it is, because it is frozen once a release is stored (below).
 *
 * <p><b>Its output is frozen once any code-map release is stored</b> (unit M6-U3's code review confirm round, finding
 * 3): the loader stores each map's normalised form, and every start's reconcile compares those stored forms with a fresh
 * parse of the release file, so a different result for a stored value would refuse every start ("membership differs").
 * Changing what this method returns, for any input, needs a reviewed plan that says how the stored releases are carried
 * over. No caller of this stage logs the result or its argument.
 *
 * <p><b>Only a plain form is matched</b> (Erratum 5 to 5e, E211; step M6.9g): {@link #isMatchable} is true when the
 * normalised form is not empty and holds only the characters U+0020 to U+007E. For some letters two spellings of one
 * code that differ only by case have two forms: the capital sharp s (U+1E9E) gives U+00DF, which itself gives "ss", and
 * the dotted capital I (U+0130) gives "i" and U+0307, not "i". Since the output is frozen, such a value is refused
 * instead of folded another way. <b>Any caller that matches by the form must first refuse a value for which
 * {@code isMatchable} is false.</b> The range is widened only by a reviewed plan, and an outside value is never respelled
 * to pass the check: the outside system's own spelling would then stay unmapped.
 */
public final class CodeNormaliser {

    /** The soft hyphen and the zero-width characters, removed. */
    private static final Pattern INVISIBLE = Pattern.compile("[\u00AD\u200B\u200C\u200D\u2060\uFEFF]");

    /** The look-alike dashes, written as "-". */
    private static final Pattern DASHES = Pattern.compile("[\u2010\u2011\u2013\u2212]");

    /** A run of white space or space separators. */
    private static final Pattern SPACES = Pattern.compile("[\\s\\p{Zs}]+");

    private CodeNormaliser() {}

    /**
     * The normalised form of {@code value}.
     *
     * @throws NullPointerException for null
     */
    public static String normalise(String value) {
        Objects.requireNonNull(value, "value");
        String text = INVISIBLE.matcher(value).replaceAll("");
        text = Normalizer.normalize(text, Normalizer.Form.NFKC);
        text = DASHES.matcher(text).replaceAll("-");
        text = SPACES.matcher(text).replaceAll(" ").strip();
        return Normalizer.normalize(text.toUpperCase(Locale.ROOT).toLowerCase(Locale.ROOT), Normalizer.Form.NFKC);
    }

    /**
     * Whether {@code value} may be matched by its normalised form: that form is not empty, and every character of it is
     * one of U+0020 to U+007E (Erratum 5 to 5e, E211). The rule is on the form, not on the value as written, so
     * full-width letters, a listed look-alike dash and a zero-width space are accepted.
     *
     * @param value the value as written, not its normalised form
     * @throws NullPointerException for null
     */
    public static boolean isMatchable(String value) {
        String form = normalise(value);
        return !form.isEmpty() && form.chars().allMatch(c -> c >= 0x20 && c <= 0x7E);
    }
}
