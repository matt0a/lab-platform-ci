package gy.gov.moh.nphrl.labplatform.exports.internal;

import gy.gov.moh.nphrl.labplatform.exports.internal.PdfFonts.Face;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryDocument.Cell;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryDocument.Column;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryDocument.Run;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryDocument.Table;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryDocument.Text;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryDocument.Tone;
import java.io.IOException;
import java.io.OutputStream;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.pdfwriter.compress.CompressParameters;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentCatalog;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.documentinterchange.markedcontent.PDPropertyList;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.interactive.viewerpreferences.PDViewerPreferences;
import org.apache.pdfbox.util.Matrix;
import org.springframework.stereotype.Component;

/**
 * Writes the PDF summary (plan S3.10, "Content and layout"): A4 portrait, 15 mm margins, two pages for a results
 * department; for Microbiology the antibiogram follows from page 3 on as many pages as its tables need (plan S3b.13,
 * D118: four in its fullest state today), so the page count comes from the layout; Public Sans only, real text drawn top to bottom in
 * reading order. With U2 the two charts ({@link ChartLayout}, painted by {@link PdfChartPainter}) sit side by side
 * between the key figures and "How the figures are counted", each block {@value ChartLayout#HEIGHT} pt tall and never
 * squeezed, their notes under them; when the notes no longer fit on page 1 below the charts they move as one block to
 * page 2, under the tables.
 *
 * <p>Every string is <b>laid out before anything is painted</b> ({@link #layout}): its text, face, size, position and
 * width from the font's advance widths, and the cell (or full-width box) it must stay inside. The painter only draws
 * that list, so the tests measure exactly what is drawn ({@code SummaryPdfWriterTest}). Every string passes
 * {@link PdfText#require} on the way in; a document that would draw one of the dashboard's parity-only texts as a whole
 * cell or line, or that does not fit its two pages, is refused. Figures (counts, percentages, hours, intervals) never
 * wrap and are drawn with every digit in a cell of the widest digit's advance when the font's digits differ in width
 * ({@link #digitCells}), so the numbers of a column line up; each such figure is wrapped in a {@code /Span} marked-content
 * sequence whose {@code /ActualText} is the figure, so copy, search and screen readers get "1,284" and not the gaps between
 * its digit cells (the property list sits in the page's {@code /Properties} resources; no {@code /MarkInfo}, no structure
 * tree).
 *
 * <p>The file: one {@link PDDocument} per export with a memory-only stream cache and its own fonts
 * ({@link PdfFonts#load}); saved without object streams ({@code CompressParameters.NO_COMPRESSION}) so the Info dictionary
 * and the page tree's {@code /Count} stay plain, content streams Flate-compressed; Info Title, Subject, Creator, Producer
 * and CreationDate, {@code /Lang (en)}, {@code /DisplayDocTitle} true; no Author, Keywords, {@code /MarkInfo}, actions,
 * links, form fields or attachments.
 */
@Component
class SummaryPdfWriter {

    static final float PAGE_WIDTH = PDRectangle.A4.getWidth();
    static final float PAGE_HEIGHT = PDRectangle.A4.getHeight();

    /** 15 mm. */
    static final float MARGIN = 15f / 25.4f * 72f;

    static final float LEFT = MARGIN;
    static final float RIGHT = PAGE_WIDTH - MARGIN;
    static final float TOP = PAGE_HEIGHT - MARGIN;
    static final float BOTTOM = MARGIN;

    /** The pinned columns' width: the content width (A4 less two 15 mm margins, 510.2 pt) rounded down. */
    static final float CONTENT_WIDTH = 510f;

    /** Page 2: the narrow table's width, the gutter, and the trend column beside it. */
    static final float SIDE_WIDTH = 170f;

    static final float GUTTER = 10f;
    static final float TREND_WIDTH = CONTENT_WIDTH - SIDE_WIDTH - GUTTER;

    /** Headers of page-2 tables wrap to at most this many lines (plan: "Headers may wrap to two lines"). */
    static final int HEADER_LINES = 2;

    /**
     * The chart blocks' widths, left to right (U2): side by side under the key figures, {@value #GUTTER} pt apart, so
     * both fit page 1 with the notes in every tested state. The right one is wide enough for the longest configured
     * trend title on one line ("Turnaround time by week (median and 90th percentile)").
     */
    static final float[] CHART_WIDTHS = {215f, 285f};

    /** A chart's notes take at most this many lines at the full width (plan, "Page 1 with U2"). */
    static final int CHART_NOTE_LINES = 2;

    static final String CHART_NOTES_TOO_LONG = "A chart's notes take more than two lines.";

    /*
     * Page 3, the antibiogram (plan S3b.13): fixed column widths in points, cells at 8 pt on two lines (the percentage
     * over the number tested). The antibiotic column holds "100.0%" with its digits in cells (29.75 pt in Public Sans
     * Regular at 8 pt) and "Too few" (29.68 pt) inside 3 pt of padding on each side, and the AWaRe word "Reserve"
     * (30.22 pt); the organism column holds the longest single word of an organism name on the panels
     * ("Staphylococcus", 57.70 pt in italics); the first-isolates column holds "isolates" in the header face
     * (29.74 pt). Eleven antibiotic columns, the invented panel's widest, fill the content width:
     * 67 + 36 + 11 x 37 = 510 pt.
     */

    /** The organism column of an antibiogram table. */
    static final float ANTIBIOGRAM_ORGANISM_WIDTH = 67f;

    /** The first-isolates column of an antibiogram table. */
    static final float ANTIBIOGRAM_FIRST_ISOLATES_WIDTH = 36f;

    /** Each antibiotic column of an antibiogram table. */
    static final float ANTIBIOGRAM_ANTIBIOTIC_WIDTH = 37f;

    /** The leading of the stacked lines of an antibiogram cell: at least the face's height, so lines never touch. */
    static final float ANTIBIOGRAM_LEADING = 9.5f;

    /** Above and below the lines of an antibiogram row. */
    static final float ANTIBIOGRAM_PADDING_Y = 2f;

    /**
     * The combined key's blocks, side by side, each antibiotic once in the reference list's order, filled block by
     * block. The plan asked for three; each block needs a code (the widest, "AMK", 18.58 pt), a name column sized for
     * the longest reference name (SXT's, 120.04 pt), the AWaRe word and the "(urine isolates)" cell (54.83 pt), each
     * with 3 pt of padding a side: 251 pt in all, so only two fit the content width (first layout pass, reported at the
     * cut line).
     */
    static final int KEY_BLOCKS = 2;

    /** The key's columns: code, name, AWaRe word, "(urine isolates)". */
    static final float[] KEY_WIDTHS = {25f, 127f, 37f, 62f};

    /** Between two key blocks. */
    static final float KEY_GUTTER = 8f;

    static final String ANTIBIOGRAM_TOO_WIDE = "An antibiogram table is wider than the page.";

    static final String DOES_NOT_FIT = "The summary does not fit on its page.";

    private static final float TITLE_LEADING = 20f;
    private static final float BODY_LEADING = 13f;
    private static final float HEADING_LEADING = 15f;
    private static final float SMALL_LEADING = 10f;
    private static final float TABLE_TITLE_SIZE = PdfTokens.BODY;
    private static final float CELL_PADDING_Y = 3f;
    private static final float NOTICE_PADDING_X = 6f;
    private static final float NOTICE_PADDING_Y = 4f;
    private static final float FOOTER_GAP = 8f;
    private static final float RULE = 0.75f;
    private static final float GRID_RULE = 0.5f;

    /** How far (points) a drawn string may pass its cell's edge: rounding of the advance widths only. */
    static final float FIT_TOLERANCE = 0.01f;

    static final String WIDER_THAN_ITS_CELL = "A string of the summary is wider than its cell.";

    /** The marked-content tag around a figure drawn digit by digit (it carries the figure's {@code /ActualText}). */
    private static final COSName SPAN = COSName.getPDFName("Span");

    private final PdfFonts fonts;

    SummaryPdfWriter(PdfFonts fonts) {
        this.fonts = fonts;
    }

    /** Whether figures are drawn in fixed-width digit cells: when the font's digits differ in width (they do). */
    static boolean digitCells(PdfFonts fonts) {
        return !fonts.tabularDigits();
    }

    // ---------------------------------------------------------------- the layout, kept for tests

    /** A rectangle in page coordinates (points, origin bottom left). */
    record Box(float left, float bottom, float right, float top) {

        boolean contains(Box inner, float tolerance) {
            return inner.left >= left - tolerance
                    && inner.right <= right + tolerance
                    && inner.bottom >= bottom - tolerance
                    && inner.top <= top + tolerance;
        }

        boolean overlaps(Box other, float tolerance) {
            return left < other.right - tolerance
                    && other.left < right - tolerance
                    && bottom < other.top - tolerance
                    && other.bottom < top - tolerance;
        }
    }

    /**
     * One drawn string: a whole line, or one face's part of a line.
     *
     * @param page the page, from 1 to the document's page count
     * @param text the characters drawn
     * @param source the whole cell text or line text before wrapping (what the parity-only check compares)
     * @param face the face
     * @param size the size in points
     * @param tone the colour
     * @param x the left edge
     * @param baseline the baseline
     * @param width the width from the advance widths (with digit cells when {@code digitCells})
     * @param digitCells whether its digits are drawn in fixed-width cells
     * @param cell the box it must stay inside: its cell less the padding, or the full content width
     * @param line the wrapped line it belongs to (0 for the first line of its text), for the tests
     * @param fullWidth a line spanning the content width (heading lines, notes, key lines)
     * @param vertical set upwards (a chart's value axis title): {@code x} is then the baseline's position across and
     *     {@code baseline} where the text starts
     * @param agentName drawn by page 3's key-name painter (an antibiotic's reference name, one unwrapped string in its
     *     own cell; plan S3b.13, "Which drawn strings are key names"); false for every other string
     */
    record Drawn(
            int page,
            String text,
            String source,
            Face face,
            float size,
            Tone tone,
            float x,
            float baseline,
            float width,
            boolean digitCells,
            Box cell,
            int line,
            boolean fullWidth,
            boolean vertical,
            boolean agentName) {

        /**
         * The box the glyphs occupy: the advance width by the face's ascender and descender (set upwards: the ascender
         * to the left of the baseline, the descender to its right).
         */
        Box box(PdfFonts fonts) {
            PdfFonts.Metrics metrics = fonts.metrics(face);
            if (vertical) {
                return new Box(x - metrics.ascent(size), baseline, x + metrics.descent(size), baseline + width);
            }
            return new Box(x, baseline - metrics.descent(size), x + width, baseline + metrics.ascent(size));
        }
    }

    /** A straight line (table rules). */
    record Rule(int page, float x1, float y1, float x2, float y2, float width, PdfTokens.Colour colour) {}

    /** A filled rectangle (the notice's background). */
    record Fill(int page, Box box, PdfTokens.Colour colour) {}

    /** A chart laid out on its page (U2): its shapes and the strings it placed (those are also in the texts). */
    record PlacedChart(int page, ChartLayout.Chart chart, ChartLayout.Geometry geometry) {}

    /**
     * Everything drawn, in drawing order.
     *
     * @param texts every string, in reading order
     * @param headers every table header cell (every page) with the lines it took
     * @param charts the charts (page 1), left to right
     * @param notesPage the page "How the figures are counted" is on: 1, or 2 when page 1 is full below the charts
     * @param pages the document's page count: 2, or more with the antibiogram (Microbiology)
     * @param antibiogramBlocks the antibiogram's blocks kept whole, in order (each table, then the key and the note
     *     together), each with the page it was placed on; empty without an antibiogram
     */
    record Layout(
            List<Drawn> texts,
            List<Rule> rules,
            List<Fill> fills,
            List<Header> headers,
            List<PlacedChart> charts,
            int notesPage,
            int pages,
            List<Block> antibiogramBlocks) {}

    /**
     * One block of the antibiogram that is never split across pages: a table (its caption, header and every row), or
     * the key and the note together.
     *
     * @param name "table 1" (in document order) or "key and note"
     * @param page the page it is drawn on
     * @param top where it starts
     * @param bottom where it ends
     */
    record Block(String name, int page, float top, float bottom) {}

    /** The name of the antibiogram block that holds the key and the note (the tables are "table 1", ...). */
    static final String KEY_AND_NOTE = "key and note";

    /** A table header cell and the lines it wrapped to. */
    record Header(String text, int lines) {}

    /** The page's content box: inside the margins. */
    static Box contentBox() {
        return new Box(LEFT, BOTTOM, RIGHT, TOP);
    }

    /**
     * Lays out the document: every string with its position and the box it must stay inside.
     *
     * @throws PdfText.UnsafeText when a string has a character that cannot be drawn
     * @throws IllegalStateException when a page's content does not fit above its footer, a drawn string is wider than
     *     its cell, or a parity-only text would be drawn
     */
    Layout layout(SummaryDocument document) {
        Builder builder = new Builder(document.parityOnly());
        builder.page1(document);
        builder.page2(document);
        if (document.antibiogram() != null) {
            builder.antibiogram(document.antibiogram());
        }
        int pages = builder.page;
        builder.footers(pages);
        return new Layout(
                List.copyOf(builder.texts),
                List.copyOf(builder.rules),
                List.copyOf(builder.fills),
                List.copyOf(builder.headers),
                List.copyOf(builder.charts),
                builder.notesPage,
                pages,
                List.copyOf(builder.blocks));
    }

    /** The bottom of the body area: above the footer and its gap. */
    float bodyBottom() {
        PdfFonts.Metrics small = fonts.metrics(Face.REGULAR);
        return BOTTOM + small.descent(PdfTokens.SMALL) + small.ascent(PdfTokens.SMALL) + FOOTER_GAP;
    }

    private final class Builder {

        private final Set<String> parityOnly;
        private final List<Drawn> texts = new ArrayList<>();
        private final List<Rule> rules = new ArrayList<>();
        private final List<Fill> fills = new ArrayList<>();
        private final List<Header> headers = new ArrayList<>();
        private final List<PlacedChart> charts = new ArrayList<>();
        private final List<Block> blocks = new ArrayList<>();
        private final boolean digitCells = SummaryPdfWriter.digitCells(fonts);
        private int page;
        private float y;
        private int notesPage = 1;

        Builder(List<String> parityOnly) {
            this.parityOnly = Set.copyOf(parityOnly);
        }

        // ---- pages

        void page1(SummaryDocument document) {
            startPage(1);
            paragraph(Text.words(document.title()), Face.SEMIBOLD, PdfTokens.TITLE, TITLE_LEADING);
            y -= 4;
            for (String line : document.headingLines()) {
                paragraph(Text.words(line), Face.REGULAR, PdfTokens.BODY, BODY_LEADING);
            }
            y -= 6;
            notice();
            y -= 12;
            paragraph(Text.words(SummaryPdf.KEY_FIGURES), Face.SEMIBOLD, PdfTokens.HEADING, HEADING_LEADING);
            y -= 4;
            wrappingTable(document.keyFigures(), LEFT);
            if (!document.afterKeyFigures().isEmpty()) {
                y -= 4;
                for (Text line : document.afterKeyFigures()) {
                    paragraph(line, Face.REGULAR, PdfTokens.SMALL, SMALL_LEADING);
                }
            }
            if (!document.charts().isEmpty()) {
                y -= 8;
                charts(document.charts());
            }
            if (y - notesHeight(document.notes()) < bodyBottom()) {
                // Page 1 is full below the charts: the notes move as one block to page 2, under the tables.
                notesPage = 2;
            } else {
                notes(document.notes());
            }
            endPage();
        }

        /** "How the figures are counted": the heading and each note, wrapped at the full width. */
        private void notes(List<String> notes) {
            y -= 12;
            paragraph(Text.words(SummaryPdf.HOW_COUNTED), Face.SEMIBOLD, PdfTokens.HEADING, HEADING_LEADING);
            y -= 2;
            for (String note : notes) {
                paragraph(Text.words(note), Face.REGULAR, PdfTokens.SMALL, SMALL_LEADING);
                y -= 3;
            }
        }

        /** How far {@link #notes} moves down the page: the same steps, measured. */
        private float notesHeight(List<String> notes) {
            float height = 12
                    + wrap(Text.words(SummaryPdf.HOW_COUNTED), Face.SEMIBOLD, PdfTokens.HEADING, CONTENT_WIDTH)
                                    .size()
                            * HEADING_LEADING
                    + 2;
            for (String note : notes) {
                height += wrap(Text.words(note), Face.REGULAR, PdfTokens.SMALL, CONTENT_WIDTH)
                                        .size()
                                * SMALL_LEADING
                        + 3;
            }
            return height;
        }

        /**
         * The charts side by side, each block exactly {@value ChartLayout#HEIGHT} pt tall, then each chart's notes at
         * the full width, starting with its title as a sentence, at most {@value #CHART_NOTE_LINES} lines each.
         */
        private void charts(List<ChartLayout.Chart> list) {
            float x = LEFT;
            float top = y;
            for (int index = 0; index < list.size(); index++) {
                ChartLayout.Chart chart = list.get(index);
                Box block = new Box(x, top - ChartLayout.HEIGHT, x + CHART_WIDTHS[index], top);
                ChartLayout.Geometry geometry = ChartLayout.layout(chart, block, fonts, digitCells);
                charts.add(new PlacedChart(page, chart, geometry));
                for (ChartLayout.Label label : geometry.labels()) {
                    chartLabel(label);
                }
                x += CHART_WIDTHS[index] + GUTTER;
            }
            y = top - ChartLayout.HEIGHT;
            boolean first = true;
            for (ChartLayout.Chart chart : list) {
                if (chart.notes().isEmpty()) {
                    continue;
                }
                y -= first ? 6 : 2;
                first = false;
                Text text = Text.muted(SummaryPdf.chartNotes(chart.title(), chart.notes()));
                if (wrap(text, Face.REGULAR, PdfTokens.SMALL, CONTENT_WIDTH).size() > CHART_NOTE_LINES) {
                    throw new IllegalStateException(CHART_NOTES_TOO_LONG);
                }
                paragraph(text, Face.REGULAR, PdfTokens.SMALL, SMALL_LEADING);
            }
        }

        /** One string of a chart, placed by {@link ChartLayout}. */
        private void chartLabel(ChartLayout.Label label) {
            if (parityOnly.contains(label.text())) {
                throw new IllegalStateException("A dashboard text kept for the parity check only would be drawn.");
            }
            add(
                    label.text(),
                    label.text(),
                    label.face(),
                    label.size(),
                    label.tone(),
                    label.x(),
                    label.baseline(),
                    label.figure() && digitCells,
                    label.cell(),
                    0,
                    false,
                    label.vertical(),
                    false);
        }

        void page2(SummaryDocument document) {
            startPage(2);
            SummaryDocument.Page2 content = document.page2();
            paragraph(Text.words(SummaryPdf.PAGE_2), Face.SEMIBOLD, PdfTokens.HEADING, HEADING_LEADING);
            y -= 6;
            float top = y;
            fixedTable(content.side(), LEFT);
            float sideBottom = y;
            float trendBottom = top;
            if (content.trend() != null) {
                y = top;
                float x = LEFT + SIDE_WIDTH + GUTTER;
                SummaryDocument.TrendColumn trend = content.trend();
                block(Text.words(trend.title()), Face.SEMIBOLD, TABLE_TITLE_SIZE, HEADING_LEADING - 2, x, TREND_WIDTH);
                y -= 2;
                for (Text line : trend.lines()) {
                    block(line, Face.REGULAR, PdfTokens.SMALL, SMALL_LEADING, x, TREND_WIDTH);
                    y -= 2;
                }
                if (trend.table() != null) {
                    y -= 2;
                    fixedTable(trend.table(), x);
                }
                trendBottom = y;
            }
            y = Math.min(sideBottom, trendBottom);
            if (content.below() != null) {
                y -= 12;
                fixedTable(content.below(), LEFT);
            }
            if (!content.under().isEmpty()) {
                y -= 6;
                for (Text line : content.under()) {
                    paragraph(line, Face.REGULAR, PdfTokens.SMALL, SMALL_LEADING);
                    y -= 2;
                }
            }
            if (notesPage == 2) {
                notes(document.notes());
            }
            endPage();
        }

        /**
         * The antibiogram from page 3 on (plan S3b.13, D118): the heading and its lines, the description, the
         * illustrative-panel and sources lines, the short-range line, then one table per panel in the order given, each
         * kept whole on one page, and the combined key and the note kept together after the last table. Every page
         * after the first starts with "Antibiogram, continued". Where the pages break (decided by the main session for
         * D118):
         *
         * <ol>
         *   <li>everything on page 3 when it fits there;
         *   <li>otherwise, when two pages are enough, the one break between two tables (the key and the note always
         *       after the last table, on the second page) for which both pages fit and their used heights differ
         *       least, the earlier break on a tie; the key and the note alone on the second page only when no break
         *       between tables fits (a single table, for one);
         *   <li>otherwise each block in order on the first page with room for it, the last table kept with the key and
         *       the note when the two fit together on one page.
         * </ol>
         *
         * A block too tall for a fresh page refuses the document, so no block is ever split. Nothing is ordered here:
         * every list is drawn in the order the document holds it, and no break depends on a figure's value.
         */
        void antibiogram(SummaryDocument.Antibiogram content) {
            startPage(SummaryPdf.FIRST_ANTIBIOGRAM_PAGE);
            paragraph(Text.words(AntibiogramCells.HEADING), Face.SEMIBOLD, PdfTokens.HEADING, HEADING_LEADING);
            y -= 4;
            for (String line : content.headingLines()) {
                paragraph(Text.words(line), Face.REGULAR, PdfTokens.BODY, BODY_LEADING);
            }
            y -= 6;
            for (Text line : content.intro()) {
                paragraph(line, Face.REGULAR, PdfTokens.SMALL, SMALL_LEADING);
                y -= 3;
            }
            if (content.shortRange() != null) {
                paragraph(content.shortRange(), Face.REGULAR, PdfTokens.SMALL, SMALL_LEADING);
                y -= 3;
            }
            if (content.empty() != null) {
                y -= 3;
                paragraph(content.empty(), Face.REGULAR, PdfTokens.SMALL, SMALL_LEADING);
            }
            List<Piece> tables = new ArrayList<>();
            for (int index = 0; index < content.tables().size(); index++) {
                SummaryDocument.AntibiogramTable table = content.tables().get(index);
                tables.add(new Piece("table " + (index + 1), () -> {
                    y -= 8;
                    antibiogramTable(table);
                }));
            }
            Piece keyAndNote = content.key().isEmpty() && content.note() == null
                    ? null
                    : new Piece(KEY_AND_NOTE, () -> {
                        if (!content.key().isEmpty()) {
                            y -= 8;
                            key(content.key());
                        }
                        if (content.note() != null) {
                            y -= 6;
                            paragraph(content.note(), Face.REGULAR, PdfTokens.SMALL, SMALL_LEADING);
                        }
                    });
            Mark start = mark();
            // 1. Everything on page 3.
            place(tables, 0, tables.size(), keyAndNote);
            if (y >= bodyBottom()) {
                endPage();
                return;
            }
            reset(start);
            // 2. Two pages, balanced.
            int split = balancedSplit(tables, keyAndNote, start);
            if (split > 0) {
                place(tables, 0, split, null);
                continuedPage();
                place(tables, split, tables.size(), keyAndNote);
                endPage();
                return;
            }
            // 3. More pages: in order, the last table with the key and the note when they fit together.
            int last = keyAndNote == null ? tables.size() : tables.size() - 1;
            for (int index = 0; index < last; index++) {
                keptWhole(tables.get(index));
            }
            if (keyAndNote != null) {
                if (tables.isEmpty()) {
                    keptWhole(keyAndNote);
                } else {
                    keptTogether(tables.getLast(), keyAndNote);
                }
            }
            endPage();
        }

        /** A block of the antibiogram kept whole: its name ("table 1", "key and note") and how it is laid out. */
        private record Piece(String name, Runnable layout) {}

        /** What has been laid out so far, to take back a tentative layout. */
        private record Mark(int texts, int rules, int fills, int headers, int blocks, float y, int page) {}

        private Mark mark() {
            return new Mark(texts.size(), rules.size(), fills.size(), headers.size(), blocks.size(), y, page);
        }

        private void reset(Mark mark) {
            texts.subList(mark.texts(), texts.size()).clear();
            rules.subList(mark.rules(), rules.size()).clear();
            fills.subList(mark.fills(), fills.size()).clear();
            headers.subList(mark.headers(), headers.size()).clear();
            blocks.subList(mark.blocks(), blocks.size()).clear();
            y = mark.y();
            page = mark.page();
        }

        /** Lays out one block where the page is now and records it. */
        private void lay(Piece piece) {
            float top = y;
            piece.layout().run();
            blocks.add(new Block(piece.name(), page, top, y));
        }

        /** Tables {@code from} to {@code to} (excluded) in order, then the key and the note if given, on this page. */
        private void place(List<Piece> tables, int from, int to, Piece keyAndNote) {
            for (int index = from; index < to; index++) {
                lay(tables.get(index));
            }
            if (keyAndNote != null) {
                lay(keyAndNote);
            }
        }

        /** Ends this page and starts the next antibiogram page under "Antibiogram, continued". */
        private void continuedPage() {
            endPage();
            startPage(page + 1);
            paragraph(Text.words(AntibiogramCells.CONTINUED), Face.SEMIBOLD, PdfTokens.HEADING, HEADING_LEADING);
        }

        /**
         * The number of tables on the first of two pages, by the balance rule (see {@link #antibiogram}); 0 when two
         * pages are not enough. Each candidate is laid out and taken back again from {@code start}.
         */
        private int balancedSplit(List<Piece> tables, Piece keyAndNote, Mark start) {
            int best = 0;
            float bestDifference = Float.MAX_VALUE;
            for (int split = 1; split < tables.size(); split++) {
                float[] used = twoPages(tables, keyAndNote, split, start);
                if (used != null && Math.abs(used[0] - used[1]) < bestDifference) {
                    best = split;
                    bestDifference = Math.abs(used[0] - used[1]);
                }
            }
            if (best == 0 && keyAndNote != null && !tables.isEmpty()) {
                // No break between tables fits: the key and the note alone on the second page, if that fits.
                if (twoPages(tables, keyAndNote, tables.size(), start) != null) {
                    best = tables.size();
                }
            }
            return best;
        }

        /**
         * Lays out tables up to {@code split} on this page and the rest with the key and the note on the next, measures
         * the height each page uses (from the top of the content box), and takes it all back; null when a page does not
         * fit.
         */
        private float[] twoPages(List<Piece> tables, Piece keyAndNote, int split, Mark start) {
            try {
                place(tables, 0, split, null);
                if (y < bodyBottom()) {
                    return null;
                }
                float first = TOP - y;
                continuedPage();
                place(tables, split, tables.size(), keyAndNote);
                if (y < bodyBottom()) {
                    return null;
                }
                return new float[] {first, TOP - y};
            } finally {
                reset(start);
            }
        }

        /**
         * Lays out {@code piece} below what is on the page; when it ends below the body area, takes it back and lays it
         * out again at the top of a new page under "Antibiogram, continued". A block too tall for a fresh page refuses
         * the document, so no block is ever split.
         */
        private void keptWhole(Piece piece) {
            Mark mark = mark();
            lay(piece);
            if (y < bodyBottom()) {
                reset(mark);
                continuedPage();
                lay(piece);
                if (y < bodyBottom()) {
                    throw new IllegalStateException(DOES_NOT_FIT);
                }
            }
        }

        /**
         * The last table and the key and the note on one page: below what is on the page, else together on a new page;
         * when they do not fit one page together, each is kept whole on its own.
         */
        private void keptTogether(Piece table, Piece keyAndNote) {
            Mark mark = mark();
            lay(table);
            lay(keyAndNote);
            if (y < bodyBottom()) {
                reset(mark);
                continuedPage();
                lay(table);
                lay(keyAndNote);
                if (y < bodyBottom()) {
                    reset(mark);
                    keptWhole(table);
                    keptWhole(keyAndNote);
                }
            }
        }

        /** The widths of an antibiogram table's columns: organism, first isolates, then one per antibiotic. */
        private float[] antibiogramWidths(int antibiotics) {
            float[] widths = new float[2 + antibiotics];
            widths[0] = ANTIBIOGRAM_ORGANISM_WIDTH;
            widths[1] = ANTIBIOGRAM_FIRST_ISOLATES_WIDTH;
            for (int index = 0; index < antibiotics; index++) {
                widths[2 + index] = ANTIBIOGRAM_ANTIBIOTIC_WIDTH;
            }
            return widths;
        }

        /**
         * One antibiogram table: its caption (the label's runs as given), the header (Organism, First isolates, each
         * antibiotic's code over its AWaRe word), then one row per organism, or the empty text under the header.
         */
        private void antibiogramTable(SummaryDocument.AntibiogramTable table) {
            float[] widths = antibiogramWidths(table.antibiotics().size());
            float width = 0;
            for (float column : widths) {
                width += column;
            }
            if (width > CONTENT_WIDTH + FIT_TOLERANCE) {
                throw new IllegalStateException(ANTIBIOGRAM_TOO_WIDE);
            }
            boolean[] numeric = new boolean[widths.length];
            for (int index = 1; index < numeric.length; index++) {
                numeric[index] = true;
            }
            paragraph(new Text(table.caption(), Tone.TEXT, false), Face.REGULAR, TABLE_TITLE_SIZE, HEADING_LEADING - 2);
            y -= 2;
            List<List<Line>> header = new ArrayList<>();
            header.add(List.of(new Line(Text.words(AntibiogramCells.ORGANISM), Face.SEMIBOLD)));
            header.add(List.of(new Line(Text.words(AntibiogramCells.FIRST_ISOLATES), Face.SEMIBOLD)));
            for (SummaryDocument.AntibioticColumn column : table.antibiotics()) {
                header.add(List.of(
                        new Line(Text.words(column.code()), Face.SEMIBOLD),
                        new Line(Text.muted(column.aware()), Face.REGULAR)));
            }
            stackedRow(header, widths, numeric, LEFT, true);
            rules.add(new Rule(page, LEFT, y, LEFT + width, y, RULE, PdfTokens.BORDER));
            if (table.empty() != null) {
                y -= ANTIBIOGRAM_PADDING_Y;
                block(table.empty(), Face.REGULAR, PdfTokens.SMALL, SMALL_LEADING, LEFT, width);
            } else {
                for (int index = 0; index < table.rows().size(); index++) {
                    SummaryDocument.OrganismRow row = table.rows().get(index);
                    List<List<Line>> cells = new ArrayList<>();
                    cells.add(List.of(new Line(new Text(row.name(), Tone.TEXT, false), Face.REGULAR)));
                    cells.add(List.of(new Line(Text.figure(row.firstIsolates()), Face.REGULAR)));
                    for (AntibiogramCells.CellText cell : row.cells()) {
                        cells.add(cellLines(cell));
                    }
                    stackedRow(cells, widths, numeric, LEFT, false);
                    if (index < table.rows().size() - 1) {
                        rules.add(new Rule(page, LEFT, y, LEFT + width, y, GRID_RULE, PdfTokens.GRID));
                    }
                }
            }
            rules.add(new Rule(page, LEFT, y, LEFT + width, y, RULE, PdfTokens.BORDER));
        }

        /**
         * One antibiogram cell's lines: a percentage and the number tested are figures (never wrapped, digits in
         * cells); "Too few", "No results" and the dash are words. Muted cells are muted on every line; every percentage
         * has the same tone.
         */
        private List<Line> cellLines(AntibiogramCells.CellText cell) {
            Tone tone = cell.muted() ? Tone.MUTED : Tone.TEXT;
            List<Line> lines = new ArrayList<>();
            for (int index = 0; index < cell.lines().size(); index++) {
                String line = cell.lines().get(index);
                boolean figure = index == 1 || "PERCENT".equals(cell.state());
                lines.add(new Line(new Text(List.of(new Run(line, false)), tone, figure), Face.REGULAR));
            }
            return lines;
        }

        /**
         * The combined key: {@value #KEY_BLOCKS} blocks side by side, filled block by block in the order given (the
         * reference list's); each line the code, the name (drawn by {@link #keyName} as one string), the AWaRe word and,
         * after an antibiotic counted on urine isolates only, "(urine isolates)" in its own cell.
         */
        private void key(List<SummaryDocument.KeyEntry> entries) {
            int perBlock = (entries.size() + KEY_BLOCKS - 1) / KEY_BLOCKS;
            float blockWidth = 0;
            for (float column : KEY_WIDTHS) {
                blockWidth += column;
            }
            float top = y;
            float lowest = y;
            for (int block = 0; block < KEY_BLOCKS; block++) {
                float x = LEFT + block * (blockWidth + KEY_GUTTER);
                y = top;
                for (int index = block * perBlock; index < Math.min(entries.size(), (block + 1) * perBlock); index++) {
                    keyLine(entries.get(index), x);
                }
                lowest = Math.min(lowest, y);
            }
            y = lowest;
        }

        /** One key line at {@code x}: four cells of one line each at 8 pt. */
        private void keyLine(SummaryDocument.KeyEntry entry, float x) {
            PdfFonts.Metrics metrics = fonts.metrics(Face.REGULAR);
            float size = PdfTokens.SMALL;
            float padding = (SMALL_LEADING - metrics.ascent(size) - metrics.descent(size)) / 2;
            float top = y;
            float bottom = y - SMALL_LEADING;
            float baseline = top - padding - metrics.ascent(size);
            float left = x;
            String[] texts = {
                entry.code(), entry.name(), entry.aware(), entry.urineOnly() ? AntibiogramCells.URINE_ONLY : ""
            };
            for (int column = 0; column < KEY_WIDTHS.length; column++) {
                Box cell =
                        new Box(left + PdfTokens.PADDING, bottom, left + KEY_WIDTHS[column] - PdfTokens.PADDING, top);
                if (column == 1) {
                    keyName(entry.name(), cell, baseline);
                } else if (!texts[column].isEmpty()) {
                    Text text = column == 0 ? Text.words(texts[column]) : Text.muted(texts[column]);
                    placeLine(
                            segments(text, column == 0 ? Face.SEMIBOLD : Face.REGULAR),
                            text,
                            size,
                            cell.left(),
                            baseline,
                            cell,
                            0,
                            false);
                }
                left += KEY_WIDTHS[column];
            }
            y = bottom;
        }

        /**
         * The key-name painter, the only one that names an antibiotic (plan S3b.13, "Which drawn strings are key names"):
         * the reference name as one unwrapped string in its own cell, marked {@code agentName}. A name wider than its
         * cell is refused, never wrapped, so the name is always exactly one drawn string.
         */
        private void keyName(String name, Box cell, float baseline) {
            if (parityOnly.contains(name)) {
                throw new IllegalStateException("A dashboard text kept for the parity check only would be drawn.");
            }
            add(
                    name,
                    name,
                    Face.REGULAR,
                    PdfTokens.SMALL,
                    Tone.TEXT,
                    cell.left(),
                    baseline,
                    false,
                    cell,
                    0,
                    false,
                    false,
                    true);
        }

        /** A line of a stacked cell: its text and the face it is drawn in. */
        private record Line(Text text, Face face) {}

        /**
         * One antibiogram row at 8 pt: each cell's lines stacked at {@link #ANTIBIOGRAM_LEADING}, words wrapped at
         * spaces within the cell and figures never; the row as tall as its tallest cell plus
         * {@link #ANTIBIOGRAM_PADDING_Y} above and below.
         */
        private void stackedRow(List<List<Line>> cells, float[] widths, boolean[] numeric, float x, boolean header) {
            float size = PdfTokens.SMALL;
            PdfFonts.Metrics metrics = fonts.metrics(Face.REGULAR);
            float textHeight = metrics.ascent(size) + metrics.descent(size);
            List<List<List<Segment>>> laidOut = new ArrayList<>();
            List<List<Text>> owners = new ArrayList<>();
            int most = 1;
            for (int column = 0; column < widths.length; column++) {
                float inner = widths[column] - 2 * PdfTokens.PADDING;
                List<List<Segment>> lines = new ArrayList<>();
                List<Text> owner = new ArrayList<>();
                for (Line line : cells.get(column)) {
                    List<List<Segment>> wrapped = line.text().figure()
                            ? List.of(segments(line.text(), line.face()))
                            : wrap(line.text(), line.face(), size, inner);
                    for (List<Segment> part : wrapped) {
                        lines.add(part);
                        owner.add(line.text());
                    }
                }
                if (header) {
                    headers.add(new Header(cells.get(column).getFirst().text().full(), lines.size()));
                }
                most = Math.max(most, lines.size());
                laidOut.add(lines);
                owners.add(owner);
            }
            float height = (most - 1) * ANTIBIOGRAM_LEADING + textHeight + 2 * ANTIBIOGRAM_PADDING_Y;
            float top = y;
            float bottom = y - height;
            float left = x;
            for (int column = 0; column < widths.length; column++) {
                Box cell = new Box(left + PdfTokens.PADDING, bottom, left + widths[column] - PdfTokens.PADDING, top);
                float baseline = top - ANTIBIOGRAM_PADDING_Y - metrics.ascent(size);
                List<List<Segment>> lines = laidOut.get(column);
                Text previous = null;
                int lineOfText = 0;
                for (int index = 0; index < lines.size(); index++) {
                    Text text = owners.get(column).get(index);
                    lineOfText = text == previous ? lineOfText + 1 : 0;
                    previous = text;
                    float width = measure(lines.get(index), size, text.figure() && digitCells);
                    float lineX = numeric[column] ? cell.right() - width : cell.left();
                    placeLine(lines.get(index), text, size, lineX, baseline, cell, lineOfText, false);
                    baseline -= ANTIBIOGRAM_LEADING;
                }
                left += widths[column];
            }
            y = bottom;
        }

        private void startPage(int number) {
            page = number;
            y = TOP;
        }

        private void endPage() {
            if (y < bodyBottom()) {
                throw new IllegalStateException(DOES_NOT_FIT);
            }
        }

        /**
         * The footer of every page, once the page count is known: the notice on the left, "Page N of M" on the right.
         */
        void footers(int pages) {
            for (int number = 1; number <= pages; number++) {
                page = number;
                footer(pages);
            }
        }

        private void footer(int pages) {
            PdfFonts.Metrics small = fonts.metrics(Face.REGULAR);
            float baseline = BOTTOM + small.descent(PdfTokens.SMALL);
            Box footer = new Box(LEFT, BOTTOM, LEFT + CONTENT_WIDTH, bodyBottom() - FOOTER_GAP);
            add(
                    SummaryPdf.FOOTER,
                    SummaryPdf.FOOTER,
                    Face.REGULAR,
                    PdfTokens.SMALL,
                    Tone.MUTED,
                    LEFT,
                    baseline,
                    false,
                    footer,
                    0,
                    true,
                    false,
                    false);
            String pageText = SummaryPdf.pageText(page, pages);
            float width = small.width(pageText, PdfTokens.SMALL);
            add(
                    pageText,
                    pageText,
                    Face.REGULAR,
                    PdfTokens.SMALL,
                    Tone.MUTED,
                    LEFT + CONTENT_WIDTH - width,
                    baseline,
                    false,
                    footer,
                    0,
                    true,
                    false,
                    false);
        }

        // ---- blocks

        /** A full-width paragraph at the left margin, wrapped at the content width. */
        private void paragraph(Text text, Face face, float size, float leading) {
            block(text, face, size, leading, LEFT, CONTENT_WIDTH);
        }

        /** A paragraph in a column of its own (full width of that column), wrapped there. */
        private void block(Text text, Face face, float size, float leading, float x, float width) {
            Box area = new Box(x, BOTTOM, x + width, TOP);
            List<List<Segment>> lines = wrap(text, face, size, width);
            PdfFonts.Metrics metrics = fonts.metrics(face);
            float baseline = y - metrics.ascent(size);
            for (int index = 0; index < lines.size(); index++) {
                placeLine(lines.get(index), text, size, x, baseline, area, index, true);
                baseline -= leading;
            }
            y -= Math.max(1, lines.size()) * leading;
        }

        private void notice() {
            Text text = Text.warning(SummaryPdf.NOTICE);
            PdfFonts.Metrics metrics = fonts.metrics(Face.REGULAR);
            float height = metrics.ascent(PdfTokens.BODY) + metrics.descent(PdfTokens.BODY) + 2 * NOTICE_PADDING_Y;
            float width = measure(List.of(new Segment(SummaryPdf.NOTICE, Face.REGULAR)), PdfTokens.BODY, false)
                    + 2 * NOTICE_PADDING_X;
            Box box = new Box(LEFT, y - height, LEFT + width, y);
            fills.add(new Fill(page, box, PdfTokens.WARNING_BACKGROUND));
            float baseline = y - NOTICE_PADDING_Y - metrics.ascent(PdfTokens.BODY);
            Box inner = new Box(
                    LEFT + NOTICE_PADDING_X,
                    box.bottom() + NOTICE_PADDING_Y,
                    box.right() - NOTICE_PADDING_X,
                    box.top() - NOTICE_PADDING_Y);
            placeLine(
                    List.of(new Segment(SummaryPdf.NOTICE, Face.REGULAR)),
                    text,
                    PdfTokens.BODY,
                    LEFT + NOTICE_PADDING_X,
                    baseline,
                    inner,
                    0,
                    true);
            y -= height;
        }

        /** Page 1's key-figures table: headers and body cells wrap at spaces; figures never wrap. */
        private void wrappingTable(Table table, float x) {
            float size = PdfTokens.KEY_FIGURES;
            float leading = PdfTokens.KEY_FIGURES_LEADING;
            rowOfCells(headerCells(table), table.columns(), x, Face.SEMIBOLD, size, leading, true, true);
            rules.add(new Rule(page, x, y, x + table.width(), y, RULE, PdfTokens.BORDER));
            for (List<Cell> row : table.rows()) {
                rowOfCells(row, table.columns(), x, Face.REGULAR, size, leading, true, false);
                rules.add(new Rule(page, x, y, x + table.width(), y, GRID_RULE, PdfTokens.GRID));
            }
        }

        /** A page-2 table: title, headers wrapped to at most two lines, body rows of one line at 10 pt. */
        private void fixedTable(Table table, float x) {
            if (table.title() != null) {
                block(
                        Text.words(table.title()),
                        Face.SEMIBOLD,
                        TABLE_TITLE_SIZE,
                        HEADING_LEADING - 2,
                        x,
                        table.width());
                y -= 2;
            }
            rowOfCells(
                    headerCells(table), table.columns(), x, Face.SEMIBOLD, PdfTokens.SMALL, SMALL_LEADING, true, true);
            rules.add(new Rule(page, x, y, x + table.width(), y, RULE, PdfTokens.BORDER));
            for (List<Cell> row : table.rows()) {
                rowOfCells(row, table.columns(), x, Face.REGULAR, PdfTokens.SMALL, PdfTokens.ROW, false, false);
            }
            rules.add(new Rule(page, x, y, x + table.width(), y, RULE, PdfTokens.BORDER));
        }

        private List<Cell> headerCells(Table table) {
            List<Cell> cells = new ArrayList<>();
            for (Column column : table.columns()) {
                cells.add(Cell.of(Text.words(column.header())));
            }
            return cells;
        }

        /**
         * One row: each cell's texts stacked, wrapped when {@code wrap}; the row is as tall as its tallest cell, plus
         * padding (wrapping rows) or exactly {@code leading} (one-line rows).
         */
        private void rowOfCells(
                List<Cell> cells,
                List<Column> columns,
                float x,
                Face face,
                float size,
                float leading,
                boolean wrap,
                boolean header) {
            PdfFonts.Metrics metrics = fonts.metrics(face);
            float textHeight = metrics.ascent(size) + metrics.descent(size);
            List<List<List<Segment>>> laidOut = new ArrayList<>();
            List<List<Text>> owners = new ArrayList<>();
            int most = 1;
            for (int column = 0; column < columns.size(); column++) {
                float inner = columns.get(column).width() - 2 * PdfTokens.PADDING;
                List<List<Segment>> lines = new ArrayList<>();
                List<Text> owner = new ArrayList<>();
                for (Text text : cells.get(column).texts()) {
                    List<List<Segment>> wrapped = wrap || header
                            ? wrap(text, face, size, text.figure() ? Float.MAX_VALUE : inner)
                            : List.of(segments(text, face));
                    for (List<Segment> line : wrapped) {
                        lines.add(line);
                        owner.add(text);
                    }
                }
                if (header) {
                    headers.add(new Header(cells.get(column).texts().getFirst().full(), lines.size()));
                }
                most = Math.max(most, lines.size());
                laidOut.add(lines);
                owners.add(owner);
            }
            float padding = wrap ? CELL_PADDING_Y : (leading - textHeight) / 2;
            float height = wrap ? (most - 1) * leading + textHeight + 2 * padding : most * leading;
            float top = y;
            float bottom = y - height;
            float left = x;
            for (int column = 0; column < columns.size(); column++) {
                Column definition = columns.get(column);
                Box cell =
                        new Box(left + PdfTokens.PADDING, bottom, left + definition.width() - PdfTokens.PADDING, top);
                float baseline = top - padding - metrics.ascent(size);
                List<List<Segment>> lines = laidOut.get(column);
                Text previous = null;
                int lineOfText = 0;
                for (int index = 0; index < lines.size(); index++) {
                    Text text = owners.get(column).get(index);
                    lineOfText = text == previous ? lineOfText + 1 : 0;
                    previous = text;
                    float width = measure(lines.get(index), size, text.figure() && digitCells);
                    float lineX = definition.numeric() ? cell.right() - width : cell.left();
                    placeLine(lines.get(index), text, size, lineX, baseline, cell, lineOfText, false);
                    baseline -= wrap || header ? leading : 0;
                }
                left += definition.width();
            }
            y = bottom;
        }

        // ---- lines and words

        /** Consecutive characters in one face. */
        private record Segment(String text, Face face) {}

        private Face faceOf(Run run, Face base) {
            return run.italic() ? Face.ITALIC : base;
        }

        /** The text as one line of segments (no wrapping). */
        private List<Segment> segments(Text text, Face base) {
            List<Segment> line = new ArrayList<>();
            for (Run run : text.runs()) {
                append(line, run.text(), faceOf(run, base));
            }
            return line;
        }

        /**
         * Greedy wrapping at spaces within {@code width}; a word longer than the width stays whole, and placing it then
         * refuses the document ({@link #WIDER_THAN_ITS_CELL}).
         */
        private List<List<Segment>> wrap(Text text, Face base, float size, float width) {
            record Word(String text, Face face) {}
            List<Word> words = new ArrayList<>();
            for (Run run : text.runs()) {
                Face face = faceOf(run, base);
                String[] parts = run.text().split(" ", -1);
                for (int index = 0; index < parts.length; index++) {
                    if (index > 0) {
                        words.add(null); // a space
                    }
                    if (!parts[index].isEmpty()) {
                        words.add(new Word(parts[index], face));
                    }
                }
            }
            List<List<Segment>> lines = new ArrayList<>();
            List<Segment> line = new ArrayList<>();
            boolean pendingSpace = false;
            Face spaceFace = base;
            for (Word word : words) {
                if (word == null) {
                    pendingSpace = !line.isEmpty();
                    continue;
                }
                List<Segment> candidate = new ArrayList<>(line);
                if (pendingSpace) {
                    append(candidate, " ", spaceFace);
                }
                append(candidate, word.text(), word.face());
                if (!line.isEmpty() && measure(candidate, size, text.figure() && digitCells) > width) {
                    lines.add(line);
                    line = new ArrayList<>();
                    append(line, word.text(), word.face());
                } else {
                    line = candidate;
                }
                pendingSpace = false;
                spaceFace = word.face();
            }
            if (!line.isEmpty() || lines.isEmpty()) {
                lines.add(line);
            }
            return lines;
        }

        private void append(List<Segment> line, String text, Face face) {
            if (text.isEmpty()) {
                return;
            }
            if (!line.isEmpty() && line.getLast().face() == face) {
                Segment last = line.removeLast();
                line.add(new Segment(last.text() + text, face));
            } else {
                line.add(new Segment(text, face));
            }
        }

        private float measure(List<Segment> line, float size, boolean digits) {
            float width = 0;
            for (Segment segment : line) {
                PdfFonts.Metrics metrics = fonts.metrics(segment.face());
                width += digits
                        ? metrics.tabularWidth(PdfText.require(segment.text(), metrics), size)
                        : metrics.width(PdfText.require(segment.text(), metrics), size);
            }
            return width;
        }

        private void placeLine(
                List<Segment> line,
                Text text,
                float size,
                float x,
                float baseline,
                Box cell,
                int lineOfText,
                boolean fullWidth) {
            String source = text.full();
            if (parityOnly.contains(source)) {
                throw new IllegalStateException("A dashboard text kept for the parity check only would be drawn.");
            }
            boolean digits = text.figure() && digitCells;
            float cursor = x;
            for (Segment segment : line) {
                PdfFonts.Metrics metrics = fonts.metrics(segment.face());
                PdfText.require(segment.text(), metrics);
                float width = digits ? metrics.tabularWidth(segment.text(), size) : metrics.width(segment.text(), size);
                add(
                        segment.text(),
                        source,
                        segment.face(),
                        size,
                        text.tone(),
                        cursor,
                        baseline,
                        digits,
                        cell,
                        lineOfText,
                        fullWidth,
                        false,
                        false);
                cursor += width;
            }
        }

        private void add(
                String text,
                String source,
                Face face,
                float size,
                Tone tone,
                float x,
                float baseline,
                boolean digits,
                Box cell,
                int line,
                boolean fullWidth,
                boolean vertical,
                boolean agentName) {
            PdfFonts.Metrics metrics = fonts.metrics(face);
            PdfText.require(text, metrics);
            PdfText.require(source, fonts.metrics(Face.REGULAR));
            float width = digits ? metrics.tabularWidth(text, size) : metrics.width(text, size);
            float start = vertical ? baseline : x;
            float low = vertical ? cell.bottom() : cell.left();
            float high = vertical ? cell.top() : cell.right();
            if (start < low - FIT_TOLERANCE || start + width > high + FIT_TOLERANCE) {
                // A word longer than its cell (wrapping never breaks a word) or a figure wider than its column: refused
                // rather than drawn into the next column. A fixed message: never the text.
                throw new IllegalStateException(WIDER_THAN_ITS_CELL);
            }
            texts.add(new Drawn(
                    page, text, source, face, size, tone, x, baseline, width, digits, cell, line, fullWidth, vertical,
                    agentName));
        }
    }

    // ---------------------------------------------------------------- painting

    /**
     * Lays out and writes the document to {@code out}: two pages, or more with the antibiogram (Microbiology).
     *
     * @return the number of pages written
     *
     * @throws IOException when PDFBox fails
     * @throws PdfText.UnsafeText when a string has a character that cannot be drawn
     * @throws IllegalStateException when the content does not fit (its pages or a string's cell) or a parity-only text
     *     would be drawn
     */
    int write(SummaryDocument document, OutputStream out) throws IOException {
        Objects.requireNonNull(document, "document");
        Layout layout = layout(document);
        try (PDDocument pdf = new PDDocument(IOUtils.createMemoryOnlyStreamCache())) {
            Map<Face, PDType0Font> loaded = new EnumMap<>(Face.class);
            for (Face face : Face.values()) {
                loaded.put(face, fonts.load(pdf, face));
            }
            for (int page = 1; page <= layout.pages(); page++) {
                PDPage sheet = new PDPage(PDRectangle.A4);
                pdf.addPage(sheet);
                paintPage(pdf, sheet, layout, page, loaded);
            }
            metadata(pdf, document);
            pdf.save(out, CompressParameters.NO_COMPRESSION);
        }
        return layout.pages();
    }

    /** Paints one page of the layout (the test's failure point: a spy can fail page 2 after page 1 is painted). */
    void paintPage(PDDocument pdf, PDPage sheet, Layout layout, int page, Map<Face, PDType0Font> loaded)
            throws IOException {
        try (PDPageContentStream content = new PDPageContentStream(pdf, sheet)) {
            for (Fill fill : layout.fills()) {
                if (fill.page() == page) {
                    colour(content, fill.colour(), false);
                    Box box = fill.box();
                    content.addRect(box.left(), box.bottom(), box.right() - box.left(), box.top() - box.bottom());
                    content.fill();
                }
            }
            for (Rule rule : layout.rules()) {
                if (rule.page() == page) {
                    colour(content, rule.colour(), true);
                    content.setLineWidth(rule.width());
                    content.moveTo(rule.x1(), rule.y1());
                    content.lineTo(rule.x2(), rule.y2());
                    content.stroke();
                }
            }
            for (PlacedChart chart : layout.charts()) {
                if (chart.page() == page) {
                    PdfChartPainter.paint(content, chart.geometry().primitives());
                }
            }
            for (Drawn drawn : layout.texts()) {
                if (drawn.page() == page && !drawn.text().isEmpty()) {
                    text(content, drawn, loaded.get(drawn.face()));
                }
            }
        }
    }

    private void text(PDPageContentStream content, Drawn drawn, PDType0Font font) throws IOException {
        colour(
                content,
                switch (drawn.tone()) {
                    case TEXT -> PdfTokens.TEXT;
                    case MUTED -> PdfTokens.MUTED;
                    case WARNING -> PdfTokens.WARNING;
                },
                false);
        if (drawn.vertical()) {
            // A chart's value axis title, set upwards (a quarter turn anticlockwise about its start). PDFBox's text
            // stripper reads rotated text back in fragments, so the read-back scans of PdfSummaryIT cannot see it
            // whole; the guard for it is the layout-level scan of every Drawn string (vertical ones included) in
            // CultureSummaryContentTest.noTextNamesAMedicine.
            content.beginText();
            content.setFont(font, drawn.size());
            content.setTextMatrix(Matrix.getRotateInstance(Math.PI / 2, drawn.x(), drawn.baseline()));
            content.showText(drawn.text());
            content.endText();
        } else if (!drawn.digitCells()) {
            content.beginText();
            content.setFont(font, drawn.size());
            content.newLineAtOffset(drawn.x(), drawn.baseline());
            content.showText(drawn.text());
            content.endText();
        } else {
            // The figure's real text for copy, search and screen readers: its glyphs are shown one by one (gaps between
            // digit cells), so the whole figure is a /Span whose /ActualText is the figure (PDF 32000-1, 14.9.4).
            COSDictionary properties = new COSDictionary();
            properties.setString(COSName.ACTUAL_TEXT, drawn.text());
            content.beginMarkedContent(SPAN, PDPropertyList.create(properties));
            content.beginText();
            content.setFont(font, drawn.size());
            // Each digit centred in a cell of the widest digit's advance; other characters at their own advance.
            PdfFonts.Metrics metrics = fonts.metrics(drawn.face());
            float cell = metrics.digitCell(drawn.size());
            float cursor = drawn.x();
            float lineStart = 0;
            boolean first = true;
            String text = drawn.text();
            for (int index = 0; index < text.length(); ) {
                int codePoint = text.codePointAt(index);
                String glyph = Character.toString(codePoint);
                boolean digit = PdfFonts.Metrics.isDigit(codePoint);
                float advance = digit ? cell : metrics.width(glyph, drawn.size());
                float glyphX = digit ? cursor + (cell - metrics.digitWidth(codePoint - '0', drawn.size())) / 2 : cursor;
                if (first) {
                    content.newLineAtOffset(glyphX, drawn.baseline());
                    first = false;
                } else {
                    content.newLineAtOffset(glyphX - lineStart, 0);
                }
                lineStart = glyphX;
                content.showText(glyph);
                cursor += advance;
                index += Character.charCount(codePoint);
            }
            content.endText();
            content.endMarkedContent();
        }
    }

    private static void colour(PDPageContentStream content, PdfTokens.Colour colour, boolean stroking)
            throws IOException {
        if (stroking) {
            content.setStrokingColor(colour.red(), colour.green(), colour.blue());
        } else {
            content.setNonStrokingColor(colour.red(), colour.green(), colour.blue());
        }
    }

    private void metadata(PDDocument pdf, SummaryDocument document) {
        PdfFonts.Metrics regular = fonts.metrics(Face.REGULAR);
        PDDocumentInformation info = pdf.getDocumentInformation();
        info.setTitle(PdfText.require(document.infoTitle(), regular));
        info.setSubject(PdfText.require(document.subject(), regular));
        info.setCreator(SummaryPdf.PRODUCT);
        info.setProducer(SummaryPdf.PRODUCT);
        info.setCreationDate(
                GregorianCalendar.from(ZonedDateTime.ofInstant(document.generatedAt(), CultureExportSummary.GUYANA)));
        PDDocumentCatalog catalog = pdf.getDocumentCatalog();
        catalog.setLanguage("en");
        PDViewerPreferences preferences = new PDViewerPreferences(new org.apache.pdfbox.cos.COSDictionary());
        preferences.setDisplayDocTitle(true);
        catalog.setViewerPreferences(preferences);
    }
}
