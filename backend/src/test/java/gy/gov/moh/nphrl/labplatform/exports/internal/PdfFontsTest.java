package gy.gov.moh.nphrl.labplatform.exports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.exports.internal.PdfFonts.Face;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.fontbox.ttf.CmapLookup;
import org.apache.fontbox.ttf.TTFParser;
import org.apache.fontbox.ttf.TrueTypeFont;
import org.apache.fontbox.ttf.gsub.GsubWorker;
import org.apache.fontbox.ttf.gsub.GsubWorkerFactory;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The PDF summary's fonts (plan S3.10, U1-12): the files and their licence are there, each file's SHA-256 equals the
 * README's, a missing font stops startup with the fixed message, and the measured facts the layout relies on hold (the
 * digit widths decide the fixed-width digit cells; the ligatures PDFBox applies keep the width of their letters; each
 * document gets its own embedded subset font).
 */
class PdfFontsTest {

    private static final Path FONTS = Path.of("src/main/resources/pdf/fonts");

    private static final PdfFonts PDF_FONTS = new PdfFonts();

    private static final org.assertj.core.data.Offset<Float> TINY = org.assertj.core.data.Offset.offset(0.0001f);

    @Test
    void theLicenceAndTheReadmeAreBesideTheThreeFonts() {
        for (String file : List.of(
                "OFL.txt", "README.md", "PublicSans-Regular.ttf", "PublicSans-SemiBold.ttf", "PublicSans-Italic.ttf")) {
            assertThat(FONTS.resolve(file)).as(file).isRegularFile();
        }
        assertThat(FONTS.resolve("OFL.txt")).content(StandardCharsets.UTF_8).contains("SIL Open Font License");
    }

    @Test
    void everyFilesChecksumEqualsTheReadmes() throws Exception {
        Map<String, String> pinned = readmeChecksums();
        assertThat(pinned)
                .containsOnlyKeys(
                        "PublicSans-Regular.ttf", "PublicSans-SemiBold.ttf", "PublicSans-Italic.ttf", "OFL.txt");
        for (Map.Entry<String, String> file : pinned.entrySet()) {
            assertThat(sha256(FONTS.resolve(file.getKey()))).as(file.getKey()).isEqualTo(file.getValue());
        }
        String readme = Files.readString(FONTS.resolve("README.md"), StandardCharsets.UTF_8);
        assertThat(readme)
                .contains("Release tag: `v2.001`")
                .contains("https://github.com/uswds/public-sans/releases/download/v2.001/public-sans-v2.001.zip");
    }

    @Test
    void aMissingFontStopsStartupWithTheFixedMessage() {
        assertThatThrownBy(() -> new PdfFonts("pdf/no-such-folder/"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(PdfFonts.UNREADABLE)
                .hasMessage("The PDF summary fonts could not be read.");
    }

    /**
     * The digit check decides the digit cells: Public Sans v2.001 has proportional digits (the "1" is narrower), so
     * figures are drawn in cells of the widest digit's advance, and a tabular width is the digit count times that cell.
     */
    @Test
    void theDigitWidthCheckDecidesTheDigitCells() {
        for (Face face : List.of(Face.REGULAR, Face.SEMIBOLD)) {
            PdfFonts.Metrics metrics = PDF_FONTS.metrics(face);
            List<Float> widths = new ArrayList<>();
            for (int digit = 0; digit < 10; digit++) {
                widths.add(metrics.digitWidth(digit, 1000));
            }
            assertThat(widths.stream().distinct().count())
                    .as("%s: proportional digits", face)
                    .isGreaterThan(1);
            assertThat(metrics.digitsEqual()).isFalse();
            float cell = metrics.digitCell(8);
            assertThat(cell).isCloseTo(widths.stream().max(Float::compare).orElseThrow() * 8 / 1000, TINY);
            assertThat(metrics.tabularWidth("1111", 8)).isCloseTo(4 * cell, TINY);
            assertThat(metrics.tabularWidth("8888", 8)).isCloseTo(4 * cell, TINY);
            assertThat(metrics.tabularWidth("1,234", 8)).isCloseTo(4 * cell + metrics.width(",", 8), TINY);
            assertThat(metrics.width("1111", 8)).isLessThan(metrics.width("8888", 8));
        }
        assertThat(PDF_FONTS.tabularDigits())
                .as("so the writer draws digit cells")
                .isFalse();
        assertThat(SummaryPdfWriter.digitCells(PDF_FONTS)).isTrue();
    }

    /**
     * PDFBox applies a font's Latin GSUB features (ccmp, liga, clig) when it shows text; for these fonts that makes
     * "fi" and "fl" one glyph each. Every substitution keeps the advance of the letters it replaces, so the layout's
     * width (the sum of the characters' advances) is the drawn width.
     */
    @ParameterizedTest
    @EnumSource(Face.class)
    void theLigaturesKeepTheAdvanceOfTheirLetters(Face face) throws Exception {
        byte[] bytes = Files.readAllBytes(FONTS.resolve(face.file()));
        try (TrueTypeFont font = new TTFParser().parse(new RandomAccessReadBuffer(bytes))) {
            CmapLookup cmap = font.getUnicodeCmapLookup();
            GsubWorker worker = new GsubWorkerFactory().getGsubWorker(cmap, font.getGsubData());
            StringBuilder characters = new StringBuilder();
            for (char c = 32; c < 127; c++) {
                characters.append(c);
            }
            characters.append((char) 0x2013);
            int substituted = 0;
            for (int first = 0; first < characters.length(); first++) {
                for (int second = 0; second < characters.length(); second++) {
                    for (int third = 0; third < characters.length(); third++) {
                        String text =
                                "" + characters.charAt(first) + characters.charAt(second) + characters.charAt(third);
                        List<Integer> glyphs = new ArrayList<>();
                        int before = 0;
                        for (char c : text.toCharArray()) {
                            glyphs.add(cmap.getGlyphId(c));
                            before += pdfWidth(font, cmap.getGlyphId(c));
                        }
                        List<Integer> shown = worker.applyTransforms(new ArrayList<>(glyphs));
                        if (!shown.equals(glyphs)) {
                            substituted++;
                            int after = 0;
                            for (int glyph : shown) {
                                after += pdfWidth(font, glyph);
                            }
                            // Never wider than measured; at most 1/1000 em narrower (the width array's rounding of
                            // one glyph instead of two), so a measured fit is always a drawn fit.
                            assertThat(after)
                                    .as("%s: %s, in the PDF's widths (1/1000 em, rounded)", face, text)
                                    .isBetween(before - 1, before);
                        }
                    }
                }
            }
            assertThat(substituted).as("the fonts do substitute (fi, fl)").isPositive();
        }
    }

    /** One PDType0Font per document and face: embedded, subset, never the same object for two documents. */
    @Test
    void eachDocumentLoadsItsOwnEmbeddedSubsetFont() throws IOException {
        try (PDDocument first = new PDDocument(IOUtils.createMemoryOnlyStreamCache());
                PDDocument second = new PDDocument(IOUtils.createMemoryOnlyStreamCache())) {
            PDType0Font one = PDF_FONTS.load(first, Face.REGULAR);
            PDType0Font two = PDF_FONTS.load(second, Face.REGULAR);
            assertThat(one).isNotSameAs(two);
            assertThat(one.isEmbedded()).isTrue();
            assertThat(one.willBeSubset()).isTrue();
            assertThat(one.getName()).startsWith("PublicSans");
            // The layout's width equals PDFBox's own for the same text.
            String text = "Figure 1,234,567" + NumberText.RANGE_DASH + "Staphylococcus aureus; office";
            assertThat(PDF_FONTS.metrics(Face.REGULAR).width(text, 10))
                    .isCloseTo(one.getStringWidth(text) / 1000 * 10, org.assertj.core.data.Offset.offset(0.001f));
        }
    }

    @Test
    void verticalMetricsLeaveRoomInTheRowHeights() {
        PdfFonts.Metrics regular = PDF_FONTS.metrics(Face.REGULAR);
        assertThat(regular.ascent(8) + regular.descent(8)).isLessThan(10f);
        assertThat(regular.ascent(8.5f) + regular.descent(8.5f)).isLessThan(11f);
        assertThat(regular.hasGlyph(0x2013)).isTrue();
        assertThat(regular.hasGlyph(0x2060)).isFalse();
    }

    /** A glyph's width as PDFBox writes it into the embedded font's width array: 1/1000 em, rounded. */
    private static int pdfWidth(TrueTypeFont font, int glyph) throws IOException {
        return Math.round(font.getAdvanceWidth(glyph) * 1000f / font.getUnitsPerEm());
    }

    private static Map<String, String> readmeChecksums() throws IOException {
        Pattern row = Pattern.compile("^\\| ([A-Za-z-]+\\.(?:ttf|txt)) \\| ([0-9a-f]{64}) \\|$", Pattern.MULTILINE);
        Matcher matcher = row.matcher(Files.readString(FONTS.resolve("README.md"), StandardCharsets.UTF_8));
        Map<String, String> checksums = new LinkedHashMap<>();
        while (matcher.find()) {
            checksums.put(matcher.group(1), matcher.group(2));
        }
        return checksums;
    }

    private static String sha256(Path file) throws IOException, NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }
}
