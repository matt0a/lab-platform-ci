package gy.gov.moh.nphrl.labplatform.exports.internal;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.BitSet;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import org.apache.fontbox.ttf.CmapLookup;
import org.apache.fontbox.ttf.TTFParser;
import org.apache.fontbox.ttf.TrueTypeFont;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.springframework.stereotype.Component;

/**
 * The PDF summary's fonts (plan S3.10, "Fonts"): Public Sans Regular, SemiBold and Italic, static TrueType files in
 * {@code src/main/resources/pdf/fonts/} (release, URL and checksums in its {@code README.md}).
 *
 * <ul>
 *   <li>The font <b>bytes</b> are read once, at startup; a missing or unreadable file stops the application with
 *       {@value #UNREADABLE}.
 *   <li>Each document loads its own fonts from those bytes ({@link #load}, {@code PDType0Font.load}, embedded as a
 *       subset): no parsed font is ever shared between documents or threads, so two exports can run at once.
 *   <li>The measurements the layout needs (advance widths, which characters have a glyph, the vertical metrics) are
 *       taken once at startup into plain immutable tables ({@link Metrics}); the parsed font they were read from is
 *       closed straight away.
 * </ul>
 *
 * <p>No Standard 14 font and no font that is not embedded is ever referenced, so PDFBox never looks for system fonts.
 */
@Component
class PdfFonts {

    /** Where the fonts are on the class path. */
    static final String LOCATION = "pdf/fonts/";

    /** The fixed startup failure: never a path or a cause from the file system. */
    static final String UNREADABLE = "The PDF summary fonts could not be read.";

    /** The three faces. */
    enum Face {
        REGULAR("PublicSans-Regular.ttf"),
        SEMIBOLD("PublicSans-SemiBold.ttf"),
        ITALIC("PublicSans-Italic.ttf");

        private final String file;

        Face(String file) {
            this.file = file;
        }

        String file() {
            return file;
        }
    }

    private final Map<Face, byte[]> bytes = new EnumMap<>(Face.class);
    private final Map<Face, Metrics> metrics = new EnumMap<>(Face.class);

    /** The fonts on the class path ({@value #LOCATION}). */
    PdfFonts() {
        this(LOCATION);
    }

    /**
     * The fonts at another class-path location (tests: a location without them fails as startup would).
     *
     * @throws IllegalStateException {@value #UNREADABLE} when a font is missing or cannot be parsed
     */
    PdfFonts(String location) {
        for (Face face : Face.values()) {
            byte[] read = read(location + face.file());
            bytes.put(face, read);
            metrics.put(face, Metrics.of(read));
        }
    }

    private static byte[] read(String resource) {
        try (InputStream in = PdfFonts.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException(UNREADABLE);
            }
            return in.readAllBytes();
        } catch (IOException failure) {
            throw new IllegalStateException(UNREADABLE);
        }
    }

    /** A face's measurements (immutable, shared freely). */
    Metrics metrics(Face face) {
        return metrics.get(face);
    }

    /**
     * Loads a face into {@code document} as an embedded subset: one {@link PDType0Font} per document and face, never
     * shared.
     */
    PDType0Font load(PDDocument document, Face face) throws IOException {
        return PDType0Font.load(document, new ByteArrayInputStream(bytes.get(face)), true);
    }

    /** Whether the digits 0 to 9 have one advance width in the Regular and SemiBold faces (tabular digits). */
    boolean tabularDigits() {
        return metrics(Face.REGULAR).digitsEqual() && metrics(Face.SEMIBOLD).digitsEqual();
    }

    /**
     * A face's measurements: the advance width of every character of the Basic Multilingual Plane that has a glyph, in
     * 1/1000 em rounded exactly as PDFBox writes the embedded font's width array (by which viewers place the glyphs),
     * and the vertical metrics in font units. Widths are summed per character: PDFBox applies no kerning, and the only
     * substitution it makes for these fonts (the {@code fi} and {@code fl} ligatures of their Latin GSUB table) keeps
     * the advance of the two letters, or in the rounded width array is at most 1/1000 em narrower, so a measured width
     * is never less than the drawn one ({@code PdfFontsTest} checks it).
     */
    static final class Metrics {

        /** Advances are kept in 1/1000 em, rounded, as the PDF's width array states them. */
        private static final float THOUSAND = 1000f;

        private final int unitsPerEm;
        private final int[] advances = new int[0x10000];
        private final BitSet glyphs = new BitSet(0x10000);
        private final int ascender;
        private final int descender;
        private final int[] digits = new int[10];
        private final int widestDigit;

        private Metrics(TrueTypeFont font) throws IOException {
            unitsPerEm = font.getUnitsPerEm();
            CmapLookup cmap = font.getUnicodeCmapLookup();
            for (int codePoint = 0; codePoint < 0x10000; codePoint++) {
                int glyph = cmap.getGlyphId(codePoint);
                if (glyph > 0) {
                    glyphs.set(codePoint);
                    // As PDFBox writes the embedded font's width array, by which viewers place the glyphs.
                    advances[codePoint] = Math.round(font.getAdvanceWidth(glyph) * THOUSAND / unitsPerEm);
                }
            }
            ascender = font.getHorizontalHeader().getAscender();
            descender = -font.getHorizontalHeader().getDescender();
            int widest = 0;
            for (int digit = 0; digit < 10; digit++) {
                digits[digit] = advances['0' + digit];
                widest = Math.max(widest, digits[digit]);
            }
            widestDigit = widest;
        }

        static Metrics of(byte[] bytes) {
            try (TrueTypeFont font = new TTFParser().parse(new RandomAccessReadBuffer(bytes))) {
                return new Metrics(font);
            } catch (IOException | RuntimeException failure) {
                throw new IllegalStateException(UNREADABLE);
            }
        }

        /** Whether the face has a glyph for the character (Basic Multilingual Plane only; nothing beyond it). */
        boolean hasGlyph(int codePoint) {
            return codePoint >= 0 && codePoint < 0x10000 && glyphs.get(codePoint);
        }

        /**
         * The width of {@code text} at {@code size} points, the sum of its characters' advances.
         *
         * @throws IllegalArgumentException when a character has no glyph (the text was not checked by {@link PdfText})
         */
        float width(String text, float size) {
            Objects.requireNonNull(text, "text");
            long units = 0;
            for (int index = 0; index < text.length(); ) {
                int codePoint = text.codePointAt(index);
                if (!hasGlyph(codePoint)) {
                    throw new IllegalArgumentException("A character without a glyph in the font.");
                }
                units += advances[codePoint];
                index += Character.charCount(codePoint);
            }
            return units * size / THOUSAND;
        }

        /**
         * The width of {@code text} at {@code size} with every digit in a cell of the widest digit's advance (tabular
         * figures drawn by hand, {@link SummaryPdfWriter}); other characters keep their own advance.
         */
        float tabularWidth(String text, float size) {
            float width = 0;
            for (int index = 0; index < text.length(); ) {
                int codePoint = text.codePointAt(index);
                width += isDigit(codePoint) ? digitCell(size) : width(Character.toString(codePoint), size);
                index += Character.charCount(codePoint);
            }
            return width;
        }

        /** One digit cell at {@code size}: the widest digit's advance. */
        float digitCell(float size) {
            return widestDigit * size / THOUSAND;
        }

        /** The advance of one digit at {@code size}. */
        float digitWidth(int digit, float size) {
            return digits[digit] * size / THOUSAND;
        }

        /** Above the baseline, at {@code size} (the horizontal header's ascender). */
        float ascent(float size) {
            return ascender * size / unitsPerEm;
        }

        /** Below the baseline, at {@code size}, as a positive distance (the horizontal header's descender). */
        float descent(float size) {
            return descender * size / unitsPerEm;
        }

        /** Whether every digit has the same advance. */
        boolean digitsEqual() {
            for (int digit : digits) {
                if (digit != widestDigit) {
                    return false;
                }
            }
            return true;
        }

        static boolean isDigit(int codePoint) {
            return codePoint >= '0' && codePoint <= '9';
        }
    }
}
