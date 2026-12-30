package gy.gov.moh.nphrl.labplatform.exports.internal;

import java.util.Objects;

/**
 * The one gate every string passes before the PDF summary draws it (plan S3.10, "Text safety"). A string is drawn only
 * if every character in it is printable text the chosen font has a glyph for:
 *
 * <ul>
 *   <li>refused: C0 and C1 control characters (tab, line breaks and DEL included), the line and paragraph separators,
 *       every format character (among them U+2060 WORD JOINER, the bidi controls U+202A to U+202E and U+2066 to
 *       U+2069, the zero-width characters and the soft hyphen), unpaired surrogates, and any character outside the
 *       Basic Multilingual Plane or without a glyph in the face;
 *   <li>never changed: the text is drawn as glyphs, so nothing in it is ever interpreted as markup ({@code <b>&amp;</b>}
 *       is drawn as those nine characters).
 * </ul>
 *
 * <p>A refusal fails the whole document ({@link UnsafeText}, a fixed message that never quotes the text); the export
 * then answers 500 with nothing sent and nothing audited.
 */
final class PdfText {

    /** The fixed message of a refusal: never the text or the character. */
    static final String REFUSED = "A text of the PDF summary has a character that cannot be drawn.";

    private PdfText() {}

    /** A string the PDF summary will not draw. */
    static final class UnsafeText extends IllegalArgumentException {

        private static final long serialVersionUID = 1L;

        UnsafeText() {
            super(REFUSED);
        }
    }

    /**
     * {@code text} unchanged, once every character is known to be drawable in {@code face}.
     *
     * @throws UnsafeText for a control, separator or format character, an unpaired surrogate, or a character without
     *     a glyph
     */
    static String require(String text, PdfFonts.Metrics face) {
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(face, "face");
        for (int index = 0; index < text.length(); ) {
            int codePoint = text.codePointAt(index);
            if (!drawable(codePoint) || !face.hasGlyph(codePoint)) {
                throw new UnsafeText();
            }
            index += Character.charCount(codePoint);
        }
        return text;
    }

    /** Printable text: no control, separator, format or surrogate character. */
    private static boolean drawable(int codePoint) {
        return switch (Character.getType(codePoint)) {
            case Character.CONTROL,
                    Character.FORMAT,
                    Character.LINE_SEPARATOR,
                    Character.PARAGRAPH_SEPARATOR,
                    Character.SURROGATE,
                    Character.PRIVATE_USE,
                    Character.UNASSIGNED -> false;
            default -> true;
        };
    }
}
