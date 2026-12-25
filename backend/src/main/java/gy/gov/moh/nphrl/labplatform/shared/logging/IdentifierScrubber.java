package gy.gov.moh.nphrl.labplatform.shared.logging;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Replaces anything of the shape of a patient code or an accession number in a rendered log line (plan M2.6b,
 * Amendment 13, measure 2). {@link ScrubbingEncoder} runs it over every line it is about to write, so it does not
 * matter which field of the line carried the value.
 *
 * <p><b>The shapes</b> are deliberately WIDER than the valid formats, so that a mistyped or refused value is caught too:
 *
 * <ul>
 *   <li>a patient code: {@code P} in either case, a hyphen, and six letters or digits in either case;
 *   <li>an accession number: {@code NPHRL} in either case, a hyphen, six digits, a hyphen, four digits.
 * </ul>
 *
 * No word boundary is required on either side, so a value run together with other letters is caught; over-matching
 * (a word such as "p-values", or "P–values" with an en dash) is accepted: it costs readability, never a leak.
 *
 * <p><b>Look-alike characters (plan M2.6t, Amendment 25).</b> A hyphen's place is a <i>hyphen slot</i>
 * ({@link #HYPHEN_SLOT}): gap characters holding at most one dash and at least one dash or one soft hyphen. A dash is
 * every character Unicode classes as dash punctuation (Pd: the hyphen-minus, U+2010 to U+2015, U+FF0D and the rest),
 * the minus sign U+2212, {@code %2D} or {@code %2d}, or the UTF-8 percent-encoded forms of U+2010 to U+2015, U+2212
 * and U+FF0D; a soft hyphen is U+00AD or {@code %C2%AD}. Between any two characters of a shape, besides colour
 * sequences, every character Unicode classes as a format character (Cf, such as U+200B or U+FEFF) and the common ones
 * percent-encoded may stand. Hex digits are taken in either case.
 *
 * <p>Not recognised (stated limits; each pinned by a T3 case of {@code IdentifierScrubberTest}):
 * <ul>
 *   <li>dash-like characters that Unicode does not class as dash punctuation: U+02D7, U+207B, U+208B, U+2043, U+2796;
 *   <li>the percent-encoded forms of the other dash punctuation (such as U+2E3A);
 *   <li>two dashes in one slot; a slot of format characters only, without a dash or a soft hyphen; a space or an
 *       underscore in a hyphen's place;
 *   <li>invisible characters that are not format characters: combining marks such as U+034F, and the variation
 *       selectors U+FE00 to U+FE0F;
 *   <li>full-width letters and digits; look-alike letters of other scripts (a Cyrillic {@code Р});
 *   <li>double encoding such as {@code %252D}; a format character inside a percent-encoded form.
 * </ul>
 *
 * <p><b>The console's charset.</b> {@link ScrubbingEncoder} encodes the rendered line before it scrubs it (encoding
 * can create a character that completes a shape; see {@link ScrubbingEncoder}), and since Amendment 26's step M2.6v it
 * always encodes in UTF-8, which holds every character: every look-alike character reaches this scrubber as it is.
 * (Before M2.6v, a console charset that could not hold one, windows-1252 for U+2011 and U+200B, turned it into
 * {@code ?}.)
 *
 * <p><b>What widening claims</b> (plan M2.6t, D-i). Every character that the scrubber of before Amendment 25 removed
 * is still removed, and the new shapes besides: every old match is a new match with the same bounds, the merged spans
 * cover at least as much, and what is written again after a placeholder (colour-setting sequences only) holds no
 * character the old one removed. Not claimed: that the output holds no shape; a placeholder's own letters can take
 * part in an apparent one.
 *
 * <p><b>Terminal colour sequences are transparent.</b> Spring Boot's console pattern colours parts of a line, and a
 * colour sequence (ESC, {@code [}, parameters, a final character) can fall inside an identifier. Between any two
 * characters of a shape any number of such sequences may stand. The repetitions are possessive (privacy review N1): a
 * colour sequence always starts with ESC and no shape character is ESC, so giving nothing back changes no match, and
 * the engine repeats them without one stack frame per repetition, so a hostile run of sequences cannot overflow the
 * stack. The search is not linear for every text: a run of sequences whose final bytes are {@code P} or {@code N}
 * makes each a candidate start that walks the rest of the run (quadratic in its length; plan M2.6t, F9). No match is
 * given up for speed.
 *
 * <p><b>Overlapping values (privacy review N2).</b> Every match of either shape is found, from every start position
 * (overlapping matches included), over the original text. Spans that overlap are merged, and each merged span is
 * replaced once, as a whole, by one replacement text followed by the colour-setting sequences (final byte {@code m})
 * that stood inside it, in their order, so the terminal's colour state after it is what it would have been and no
 * character of any identifier in it remains; every other sequence and format character inside it is dropped (D-f). A span that holds only patient-code matches becomes {@value #PATIENT_CODE}; any other span (accession numbers
 * only, or both kinds, such as a patient code {@code P-7FNPHR} whose last letters begin an accession number) becomes
 * {@value #ACCESSION_NUMBER}: one placeholder per span, the more specific kind, so the line says that a sample was named
 * without a second placeholder that would suggest two values. Spans that only touch are replaced separately.
 *
 * <p>A text without a match is returned as the same object. The scrubber finds a value written out as text; it does not
 * find one split across two lines or encoded (Base64, hexadecimal, a JSON unicode escape) (plan M2.6b, "What this does
 * not prove"). A field that the console pattern cuts to a maximum width (the thread's and the logger's names) could cut
 * a value so that its shape is lost; so {@link RedactedEvent} scrubs those two names before the layout sees them
 * (Amendment 13, correction 3), and {@link ScrubbingEncoder} scrubs the whole rendered line after.
 *
 * <p><b>The invariant: a value is printed whole and replaced, or not at all (privacy review of M2-U2a, finding 1; code
 * review of M2-U2a, rounds 1 and 2, finding 1).</b> What is printed of an event's arguments and key-value values is
 * EITHER all of them, each whole, which the encoder then sees together in one assembled line and scrubs as one text,
 * OR none of them, each replaced by a fixed token, with the message pattern's own text kept. So a value that runs
 * across an argument and its neighbour (pattern {@code "{}{}"}, {@code NPHRL-} then {@code 261208-0012}) is either
 * printed whole and replaced, or not printed at all: never the part on one side of a token. How:
 *
 * <ul>
 *   <li>{@link SafeText} cuts nothing and scrubs nothing: an argument too long for its budget, one whose containers
 *       could not be walked, or one whose own {@code toString()} threw is replaced WHOLE by a token;
 *   <li>{@link RedactedEvent} applies the group rule: when any argument or key-value value of an event is replaced
 *       whole, every other one is replaced too ({@link SafeText#WITH_A_WITHHELD_ONE}). The same holds when an argument
 *       printed by its type only (its identity, a throwable's class name) stands joined to another argument, with
 *       nothing but a shape's characters between them in the pattern (a dash, the minus sign, a format character
 *       or a lone surrogate counts as one; {@link RedactedEvent#JOINABLE}). Where fixed text that no shape can hold stands
 *       between (a space, a colon, a key-value pair's quotes), no value can run across, and the others are printed:
 *       argument data holds no terminal control character ({@link SafeText#render} removes every complete control
 *       sequence from it and withholds an argument in which an ESC or a C1 character remains), so no colour sequence,
 *       to which this scrubber is transparent, can begin in one argument and end in another across that text;
 *   <li>the two names the console pattern cuts, the thread's and the logger's, are scrubbed whole before the layout
 *       (correction 3), and fixed pattern text always stands between them and the message;
 *   <li>{@link LogTextRules} cuts only where {@link #safeCut} allows, because its fixed words must be found in the
 *       text as it came.
 * </ul>
 *
 * Inside a walked container, a token ({@link SafeText#WITHHELD}, an element's {@code toString()} failure, an
 * element's identity) stands between separators ({@code ", "}, {@code "="}, brackets) that no shape can hold, so no
 * element completes another. What stays outside: the unseen data of an argument printed by its type only is not
 * examined, so a value whose first part ends there inside an unfinished control sequence ({@code ESC [}) and whose
 * rest follows in the next argument after a space could leave that rest printed (a deliberately built case; closing
 * it would withhold the arguments of most library lines that log an object); the message pattern is the caller's
 * constant text, not data, and is
 * printed as it is (data written into a pattern is not covered); a value that the caller splits with fixed text
 * between its parts ({@code "{} {}"}) is not one shape for the scrubber, withheld or not; and a library may cut its
 * own text before the mechanism sees it (privacy review of M2-U2a, round 2, note 3: Spring's
 * {@code LogFormatUtils.formatValue} at 100 characters, on two DEBUG lines that only a developer's lift lets through).
 *
 * <p>Plain class with no Spring dependency: logback creates its encoder before any application context exists.
 */
public final class IdentifierScrubber {

    /** What a patient code is replaced by. */
    public static final String PATIENT_CODE = "[patient code]";

    /** What an accession number is replaced by, and a span that holds both kinds. */
    public static final String ACCESSION_NUMBER = "[accession number]";

    /**
     * One terminal control sequence: ESC, {@code [}, parameter bytes, intermediate bytes, a final byte (ECMA-48). The
     * repetitions are possessive; the classes do not overlap, so the match is the same.
     */
    static final String COLOUR_SEQUENCE = "\\x1B\\[[\\x30-\\x3F]*+[\\x20-\\x2F]*+[\\x40-\\x7E]";

    private static final Pattern COLOUR = Pattern.compile(COLOUR_SEQUENCE);

    /** Colour sequences only: what may stand between the characters of a percent-encoded form, as inside {@code %2D}. */
    private static final String COLOURS = "(?:" + COLOUR_SEQUENCE + ")*+";

    /**
     * The percent-encoded dashes (D-a): {@code %2D} as before, the UTF-8 forms of U+2010 to U+2015 and U+2212, and of
     * the full-width hyphen U+FF0D (second reader of M2-U6, suggestion 2: the form a browser sends).
     */
    private static final List<String> ENCODED_DASHES = List.of(
            "%2D",
            "%E2%80%90", "%E2%80%91", "%E2%80%92", "%E2%80%93", "%E2%80%94", "%E2%80%95", "%E2%88%92", "%EF%BC%8D");

    /** The percent-encoded soft hyphen (D-c). */
    private static final String ENCODED_SOFT_HYPHEN = "%C2%AD";

    /** The percent-encoded format characters other than the soft hyphen (D-b): U+200B to U+200F, U+2060, U+FEFF. */
    private static final List<String> ENCODED_FORMAT =
            List.of("%E2%80%8B", "%E2%80%8C", "%E2%80%8D", "%E2%80%8E", "%E2%80%8F", "%E2%81%A0", "%EF%BB%BF");

    /**
     * D-a: one dash in a hyphen's place: every dash punctuation (Unicode Pd, whole code points), the minus sign
     * U+2212, or one of {@link #ENCODED_DASHES}.
     */
    static final String DASH = "(?:[\\p{Pd}\\x{2212}]|" + encoded(ENCODED_DASHES) + ")";

    /** D-c: a soft hyphen, raw or percent-encoded. */
    static final String SOFT_HYPHEN = "(?:\\x{AD}|" + encoded(List.of(ENCODED_SOFT_HYPHEN)) + ")";

    /**
     * D-b: the gap, what may stand between any two characters of a shape: colour sequences, every format character
     * (Unicode Cf, whole code points), and the common ones percent-encoded. Possessive (privacy review N1): no
     * alternative can take a shape character (a letter, a digit, a dash) or begin one, so giving nothing back changes no
     * match, and the engine repeats it without one stack frame per repetition.
     */
    static final String GAP = "(?:" + COLOUR_SEQUENCE + "|\\p{Cf}|" + encoded(ENCODED_FORMAT) + "|"
            + encoded(List.of(ENCODED_SOFT_HYPHEN)) + ")*+";

    /** The gap BEFORE a hyphen slot: the gap without the soft hyphen, raw or encoded (D-c). Possessive. */
    static final String GAP_BEFORE_HYPHEN =
            "(?:" + COLOUR_SEQUENCE + "|[\\p{Cf}&&[^\\x{AD}]]|" + encoded(ENCODED_FORMAT) + ")*+";

    /**
     * D-c: the hyphen slot, {@code G0 (?: D G | S G (?: D G )? )}. It accepts gap characters holding at most one dash,
     * and at least one dash or one soft hyphen. Only the gap before it leaves the soft hyphen out, so that a soft
     * hyphen in a hyphen's place is not eaten by a possessive gap first.
     */
    static final String HYPHEN_SLOT =
            GAP_BEFORE_HYPHEN + "(?:" + DASH + GAP + "|" + SOFT_HYPHEN + GAP + "(?:" + DASH + GAP + ")?)";

    private static final String LETTER_OR_DIGIT = "[A-Za-z0-9]";

    private static final String DIGIT = "[0-9]";

    /** {@code P}, a hyphen slot, six letters or digits, in either case. */
    static final Pattern PATIENT_CODE_SHAPE =
            Pattern.compile("[Pp]" + HYPHEN_SLOT + String.join(GAP, Collections.nCopies(6, LETTER_OR_DIGIT)));

    /** {@code NPHRL}, a hyphen slot, six digits, a hyphen slot, four digits, in either case. */
    static final Pattern ACCESSION_NUMBER_SHAPE =
            Pattern.compile(String.join(GAP, "[Nn]", "[Pp]", "[Hh]", "[Rr]", "[Ll]")
                    + HYPHEN_SLOT
                    + String.join(GAP, Collections.nCopies(6, DIGIT))
                    + HYPHEN_SLOT
                    + String.join(GAP, Collections.nCopies(4, DIGIT)));

    /**
     * D-g, the fast path: whether a code point may begin a hyphen slot's dash or soft hyphen ({@code %}, a dash
     * punctuation, U+2212, U+00AD). Every shape holds a hyphen slot, and every form a slot accepts holds one of these.
     * Precomputed for the BMP; {@link Character#getType} for the rest.
     */
    private static final boolean[] FAST_PATH_BMP = new boolean[Character.MAX_VALUE + 1];

    static {
        for (int c = 0; c <= Character.MAX_VALUE; c++) {
            FAST_PATH_BMP[c] = fastPathCharacter(c);
        }
    }

    private IdentifierScrubber() {}

    private static boolean fastPathCharacter(int codePoint) {
        return codePoint == '%'
                || codePoint == 0x2212
                || codePoint == 0xAD
                || Character.getType(codePoint) == Character.DASH_PUNCTUATION;
    }

    /** Whether {@code text} holds a fast-path character (D-g); a text without one holds no shape. */
    static boolean mayHoldAShape(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (FAST_PATH_BMP[c]) {
                return true;
            }
            if (Character.isHighSurrogate(c) && i + 1 < text.length()) {
                int codePoint = text.codePointAt(i);
                if (Character.isSupplementaryCodePoint(codePoint) && fastPathCharacter(codePoint)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** {@code forms} as one alternation: hex letters in either case, colour sequences between the characters. */
    private static String encoded(List<String> forms) {
        List<String> alternatives = new ArrayList<>();
        for (String form : forms) {
            StringBuilder regex = new StringBuilder();
            for (int i = 0; i < form.length(); i++) {
                if (i > 0) {
                    regex.append(COLOURS);
                }
                char c = form.charAt(i);
                if (Character.isLetter(c)) {
                    regex.append('[')
                            .append(Character.toUpperCase(c))
                            .append(Character.toLowerCase(c))
                            .append(']');
                } else {
                    regex.append(c);
                }
            }
            alternatives.add(regex.toString());
        }
        return "(?:" + String.join("|", alternatives) + ")";
    }

    /** A matched run of the text: {@code [start, end)}, and whether an accession number is among its matches. */
    record Span(int start, int end, boolean accession) {}

    /**
     * {@code text} with every run of either shape replaced (overlapping runs merged and replaced once); {@code text}
     * itself (the same object) when there is none, and null for null. Built from {@link #kept}: each merged span's
     * placeholder at its start, then every input character that is kept, in order.
     */
    public static String scrub(String text) {
        if (text == null) {
            return null;
        }
        List<Span> spans = merged(text);
        if (spans.isEmpty()) {
            return text;
        }
        BitSet kept = kept(text, spans);
        StringBuilder scrubbed = new StringBuilder(text.length());
        int next = 0;
        for (int i = 0; i < text.length(); i++) {
            if (next < spans.size() && spans.get(next).start() == i) {
                scrubbed.append(spans.get(next).accession() ? ACCESSION_NUMBER : PATIENT_CODE);
                next++;
            }
            if (kept.get(i)) {
                scrubbed.append(text.charAt(i));
            }
        }
        return scrubbed.toString();
    }

    /**
     * The input positions whose characters {@link #scrub} writes (plan M2.6t, T7): every position outside the merged
     * spans, and inside a span the positions of each colour-setting sequence (final byte {@code m}), written again
     * after the placeholder so the terminal's colour state is kept (D-f). Every other character of a span, other
     * sequences and format characters included, is dropped.
     */
    static BitSet kept(String text) {
        return kept(text, merged(text));
    }

    private static BitSet kept(String text, List<Span> spans) {
        BitSet kept = new BitSet(text.length());
        kept.set(0, text.length());
        for (Span span : spans) {
            kept.clear(span.start(), span.end());
            Matcher sequences = COLOUR.matcher(text).region(span.start(), span.end());
            while (sequences.find()) {
                if (text.charAt(sequences.end() - 1) == 'm') {
                    kept.set(sequences.start(), sequences.end());
                }
            }
        }
        return kept;
    }

    /**
     * Where {@code text} may be cut at or before {@code cut} without splitting a run of either shape (privacy review of
     * M2-U2a, finding 1): {@code cut} itself, or the start of the merged run that crosses it, so that the part kept
     * holds each value either whole (and the encoder replaces it) or not at all. For a cut that must be decided on the
     * text as it came (the rows of {@link LogTextRules} find their fixed words there; scrubbing first could change
     * them). {@code cut} unchanged for null, or when it is not strictly inside the text.
     */
    static int safeCut(String text, int cut) {
        if (text == null || cut <= 0 || cut >= text.length()) {
            return cut;
        }
        for (Span span : merged(text)) {
            if (span.start() < cut && cut < span.end()) {
                return span.start();
            }
        }
        return cut;
    }

    /** Every run of either shape in {@code text}, overlapping runs merged, in order; empty if there is none. */
    static List<Span> merged(String text) {
        if (!mayHoldAShape(text)) {
            return List.of();
        }
        List<Span> spans = new ArrayList<>();
        collect(text, ACCESSION_NUMBER_SHAPE, true, spans);
        collect(text, PATIENT_CODE_SHAPE, false, spans);
        if (spans.isEmpty()) {
            return List.of();
        }
        spans.sort(Comparator.comparingInt(Span::start));
        List<Span> merged = new ArrayList<>();
        int index = 0;
        while (index < spans.size()) {
            Span first = spans.get(index++);
            int start = first.start();
            int end = first.end();
            boolean accession = first.accession();
            while (index < spans.size() && spans.get(index).start() < end) {
                Span overlapping = spans.get(index++);
                end = Math.max(end, overlapping.end());
                accession |= overlapping.accession();
            }
            merged.add(new Span(start, end, accession));
        }
        return merged;
    }

    /** Every match of {@code shape} in {@code text}, from every start position, overlapping matches included. */
    private static void collect(String text, Pattern shape, boolean accession, List<Span> spans) {
        Matcher match = shape.matcher(text);
        int from = 0;
        while (from < text.length() && match.find(from)) {
            spans.add(new Span(match.start(), match.end(), accession));
            from = match.start() + 1;
        }
    }
}
