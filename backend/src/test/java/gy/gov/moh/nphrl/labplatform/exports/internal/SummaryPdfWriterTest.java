package gy.gov.moh.nphrl.labplatform.exports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries;
import gy.gov.moh.nphrl.labplatform.exports.internal.PdfFonts.Face;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryDocument.Text;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryPdfWriter.Box;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryPdfWriter.Drawn;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryPdfWriter.Layout;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.documentinterchange.markedcontent.PDPropertyList;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The PDF summary writer (plan S3.10, U1-10 and U1-11), on made-up figures ({@link SummaryFixtures}): every drawn string
 * is measured as the layout keeps it, each wrapped line on its own, and stays inside its cell and the page's content
 * box; exactly two A4 pages for every range length and the fullest states; the document's metadata, fonts and absent
 * active content; text drawn literally; the parity-only dashboard sentences never drawn; refused characters fail the
 * whole document.
 */
class SummaryPdfWriterTest {

    static final PdfFonts FONTS = new PdfFonts();

    static final SummaryPdfWriter WRITER = new SummaryPdfWriter(FONTS);

    /** A Sunday, so a 366-day range ends on a week that is "so far, 7/7". */
    static final LocalDate TODAY = LocalDate.of(2026, 11, 22);

    static final Instant GENERATED = Instant.parse("2026-11-22T18:32:00Z");

    private static final float TOLERANCE = 0.01f;

    /** Longer than any facility name in {@code config/facilities.json} (made up). */
    private static final String LONGEST_FACILITY = "Demo Regional Hospital of the Upper Region, made-up name for tests";

    /** The range lengths of the presets and the bounds: one day, 7, 30, 31 (daily), 32 (weekly), 60, 90, 180, 366. */
    private static final List<Integer> DAYS = List.of(1, 7, 30, 31, 32, 60, 90, 180, 366);

    // ---- U1-11: fit ----

    /**
     * Every drawn string, each wrapped line on its own, stays inside its cell (full-width lines inside the content
     * width) and inside the page's content box, and no line's box overlaps another's (so no wrapped line runs into the
     * next row); figures never wrap; headers take at most two lines; the footer is never reached. At 366 days with the
     * widest strings of both pages and every range length, for Serology (with the CI column), Haem/Chem (without) and
     * the fullest artificial trend column (the period line, its reason and 53 weekly rows together).
     */
    @Test
    void everyStringStaysInsideItsCellAndTheContentBox() {
        List<SummaryDocument> documents = new ArrayList<>();
        for (int days : DAYS) {
            LocalDate first = TODAY.minusDays(days - 1L);
            for (boolean widest : List.of(true, false)) {
                for (String qc : List.of("READY", "NOT_PERMITTED", "PREPARING")) {
                    documents.add(results("Serology", SummaryFixtures.serology(first, TODAY, widest, qc)));
                    documents.add(results("Haematology/Chemistry", SummaryFixtures.haemChem(first, TODAY, widest, qc)));
                }
            }
        }
        for (int days : DAYS) {
            LocalDate first = TODAY.minusDays(days - 1L);
            for (boolean widest : List.of(true, false)) {
                for (CultureExportSummary.FacilityName facility : java.util.Arrays.asList(
                        null, new CultureExportSummary.FacilityName("NARH", LONGEST_FACILITY))) {
                    SummaryFixtures.Micro micro = SummaryFixtures.micro(first, TODAY, widest);
                    documents.add(CultureSummaryContent.of(
                            SummaryFixtures.microHeading(first, TODAY, facility, GENERATED),
                            micro.figures(),
                            micro.months(),
                            micro.antibiogram(),
                            SummaryFixtures.referenceCodes()));
                }
            }
            // Seven-digit counts on every rate row ("1,234,567 of 1,234,567 performed blood cultures").
            SummaryFixtures.Micro sevenDigits = SummaryFixtures.microSevenDigitRates(first, TODAY);
            documents.add(CultureSummaryContent.of(
                    SummaryFixtures.microHeading(
                            first, TODAY, new CultureExportSummary.FacilityName("NARH", LONGEST_FACILITY), GENERATED),
                    sevenDigits.figures(),
                    sevenDigits.months(),
                    sevenDigits.antibiogram(),
                    SummaryFixtures.referenceCodes()));
        }
        documents.add(fullestTrendColumn());
        documents.add(longestLabels());
        List<String> problems = new ArrayList<>();
        for (SummaryDocument document : documents) {
            Layout layout = WRITER.layout(document);
            String what = document.title() + " " + document.headingLines().getFirst();
            // Microbiology documents carry their antibiogram from page 3 (S3b.13 U6c): every page is checked, and the
            // antibiogram's page rules too.
            problems.addAll(fitProblems(layout, what, layout.pages()));
            if (document.antibiogram() != null) {
                problems.addAll(antibiogramPageProblems(layout, document, what));
                problems.addAll(balanceProblems(layout, what));
            }
            // The charts' strings are among those measured (U2-6): both charts placed, each with its strings.
            if (layout.charts().size() != 2
                    || layout.charts().stream()
                            .anyMatch(chart -> chart.geometry().labels().isEmpty())) {
                problems.add(what + ": not two charts with their strings");
            }
            for (SummaryPdfWriter.PlacedChart chart : layout.charts()) {
                for (ChartLayout.Label label : chart.geometry().labels()) {
                    if (layout.texts().stream()
                            .noneMatch(drawn -> drawn.text().equals(label.text())
                                    && drawn.x() == label.x()
                                    && drawn.baseline() == label.baseline())) {
                        problems.add(what + ": a chart string not drawn: " + label.text());
                    }
                }
            }
            problems.addAll(chartNoteProblems(layout, document, what));
        }
        // Every problem of every document at once, each with its string and measurements (none expected).
        assertThat(problems.stream().distinct().toList()).isEmpty();
    }

    /**
     * The seven-digit rate rows fit as the S3b.15 U1b review estimated (deferred to U2): "1,234,567 of 1,234,567 performed
     * blood cultures" in Microbiology's Counts column takes exactly two lines, as the tested low-confidence state does,
     * and the row passes the fit checks.
     */
    @Test
    void aSevenDigitRateRowTakesTwoLinesInItsCountsCell() {
        SummaryFixtures.Micro micro = SummaryFixtures.microSevenDigitRates(TODAY.minusDays(365), TODAY);
        SummaryDocument document = CultureSummaryContent.of(
                SummaryFixtures.microHeading(TODAY.minusDays(365), TODAY, null, GENERATED),
                micro.figures(),
                micro.months(),
                micro.antibiogram(),
                SummaryFixtures.referenceCodes());
        Layout layout = WRITER.layout(document);
        assertThat(fitProblems(layout, "seven-digit rates", layout.pages())).isEmpty();
        String counts = "1,234,567 of 1,234,567 performed blood cultures";
        List<Drawn> lines = layout.texts().stream()
                .filter(drawn -> drawn.page() == 1 && drawn.source().equals(counts))
                .toList();
        // Two rate rows with blood cultures (positivity and contamination), each on two lines.
        assertThat(lines).isNotEmpty();
        assertThat(lines.stream().mapToInt(Drawn::line).max().orElseThrow()).isEqualTo(1);
        assertThat(lines.stream().filter(drawn -> drawn.line() == 0).count()).isEqualTo(2);
    }

    /** Each chart's notes start with its title and take at most two lines at the full width (U2-3). */
    static List<String> chartNoteProblems(Layout layout, SummaryDocument document, String what) {
        List<String> problems = new ArrayList<>();
        for (ChartLayout.Chart chart : document.charts()) {
            if (chart.notes().isEmpty()) {
                continue;
            }
            String text = SummaryPdf.chartNotes(chart.title(), chart.notes());
            List<Drawn> lines = layout.texts().stream()
                    .filter(drawn -> drawn.page() == 1 && drawn.source().equals(text))
                    .toList();
            if (lines.isEmpty()) {
                problems.add(what + ": chart notes not drawn: " + text);
            } else if (lines.stream().mapToInt(Drawn::line).max().orElseThrow() + 1
                    > SummaryPdfWriter.CHART_NOTE_LINES) {
                problems.add(what + ": chart notes on more than two lines: " + text);
            }
        }
        return problems;
    }

    /**
     * The "Previous period, …" header takes at most two lines in both results layouts for every previous range a
     * period can have: every length from 1 to 366 days ending on every day of 2026 to 2035 (the years the platform will
     * plausibly run; the header's digits are proportional, so its width depends on the years shown, and ranges across
     * a year end are included), wrapped at spaces in the header face and size as the writer wraps it.
     */
    @Test
    void everyPreviousPeriodHeaderTakesAtMostTwoLines() {
        PdfFonts.Metrics metrics = FONTS.metrics(Face.SEMIBOLD);
        float size = PdfTokens.KEY_FIGURES;
        List<Float> inners = List.of(
                ResultsSummaryContent.WITH_CI[3] - 2 * PdfTokens.PADDING,
                ResultsSummaryContent.WITHOUT_CI[2] - 2 * PdfTokens.PADDING);
        List<String> problems = new ArrayList<>();
        for (LocalDate last = LocalDate.of(2026, 1, 1); last.getYear() <= 2035; last = last.plusDays(1)) {
            for (int days = 1; days <= 366; days++) {
                String header = SummaryPdf.previousHeader(last.minusDays(days - 1L), last);
                for (float inner : inners) {
                    int lines = 1;
                    String line = "";
                    for (String word : header.split(" ")) {
                        String candidate = line.isEmpty() ? word : line + " " + word;
                        if (!line.isEmpty() && metrics.width(candidate, size) > inner) {
                            lines++;
                            line = word;
                        } else {
                            line = candidate;
                        }
                    }
                    if (lines > SummaryPdfWriter.HEADER_LINES) {
                        problems.add("%s on %d lines in %.0f pt".formatted(header, lines, inner));
                    }
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    /** The measured widths are the drawn widths: the layout's width of a string equals PDFBox's for the same font. */
    @Test
    void measuredWidthsAreTheFontsWidths() throws IOException {
        try (PDDocument pdf = new PDDocument()) {
            for (Face face : Face.values()) {
                PDFont font = FONTS.load(pdf, face);
                for (String text : List.of("90th percentile turnaround time", "Too few results to compare", "office")) {
                    assertThat(FONTS.metrics(face).width(text, 8.5f))
                            .isCloseTo(
                                    font.getStringWidth(text) / 1000 * 8.5f,
                                    org.assertj.core.data.Offset.offset(0.001f));
                }
            }
        }
    }

    @Test
    void exactlyTwoA4PortraitPagesWithTheNoticeAndPageNumbersOnEach() throws IOException {
        for (int days : DAYS) {
            LocalDate first = TODAY.minusDays(days - 1L);
            byte[] pdf = write(results("Serology", SummaryFixtures.serology(first, TODAY, true, "READY")));
            try (PDDocument document = Loader.loadPDF(pdf)) {
                assertThat(document.getNumberOfPages()).isEqualTo(2);
                for (int page = 1; page <= 2; page++) {
                    PDPage sheet = document.getPage(page - 1);
                    assertThat(sheet.getMediaBox().getWidth()).isEqualTo(PDRectangle.A4.getWidth());
                    assertThat(sheet.getMediaBox().getHeight()).isEqualTo(PDRectangle.A4.getHeight());
                    String text = pageText(document, page);
                    assertThat(text).contains(SummaryPdf.FOOTER).contains("Page " + page + " of 2");
                }
                assertThat(pageText(document, 1)).contains(SummaryPdf.NOTICE + "\n");
            }
        }
    }

    /**
     * A string wider than its cell is refused at run time, not only by the fit test: a word longer than its column
     * (wrapping never breaks a word) in a key-figures label, in a page-2 table title and in the full-width page title.
     * The message is fixed and never quotes the text; the exports answer it as any other failure of the writer (500,
     * the class only in the log, nothing audited; {@code PdfSummaryIT}).
     */
    @Test
    void aStringWiderThanItsCellIsRefused() {
        String longWord = "Unbreakable".repeat(8);
        DashboardSummaries.Summary figures = SummaryFixtures.haemChem(TODAY.minusDays(6), TODAY, false, "READY");
        List<DashboardSummaries.Kpi> kpis = new ArrayList<>(figures.kpis());
        kpis.set(0, relabel(kpis.getFirst(), "Tests " + longWord));
        List<SummaryDocument> documents = List.of(
                results("Haematology/Chemistry", withKpis(figures, kpis)),
                results("Haematology/Chemistry " + longWord.repeat(2), figures),
                withSideTitle(results("Haematology/Chemistry", figures), "Tests " + longWord));
        for (SummaryDocument document : documents) {
            assertThatThrownBy(() -> WRITER.layout(document))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage(SummaryPdfWriter.WIDER_THAN_ITS_CELL)
                    .message()
                    .doesNotContain(longWord);
            assertThatThrownBy(() -> write(document)).isInstanceOf(IllegalStateException.class);
        }
        // Each label on its own still fits when it can wrap at its spaces: only a word wider than the cell is refused.
        kpis.set(0, relabel(kpis.getFirst(), "Tests completed in the whole of the period"));
        assertThat(fitProblems(
                        WRITER.layout(results("Haematology/Chemistry", withKpis(figures, kpis))), "a long label"))
                .isEmpty();
    }

    // ---- U1-11: the document ----

    @Test
    void theDocumentsMetadataFontsAndNoActiveContent() throws IOException {
        SummaryDocument summary =
                results("Haematology/Chemistry", SummaryFixtures.haemChem(TODAY.minusDays(89), TODAY, false, "READY"));
        byte[] bytes = write(summary);
        String raw = new String(bytes, StandardCharsets.ISO_8859_1);
        assertThat(raw).startsWith("%PDF-").contains("/Count 2").doesNotContain("/ObjStm");
        // Names of the object structure (not bytes inside compressed streams or font programs).
        PdfChecks.Read read = PdfChecks.read(bytes);
        assertThat(read.names()).contains("Lang", "ViewerPreferences", "DisplayDocTitle", "FontFile2");
        assertThat(read.names()).doesNotContainAnyElementsOf(PdfChecks.ACTIVE);
        try (PDDocument document = Loader.loadPDF(bytes)) {
            PDDocumentInformation info = document.getDocumentInformation();
            assertThat(info.getTitle()).isEqualTo("Haematology/Chemistry summary, 25 Aug 2026 to 22 Nov 2026");
            assertThat(info.getTitle()).matches("[ -~]+");
            assertThat(info.getSubject())
                    .isEqualTo("Key figures, two charts and the tables behind them from the NPHRL Lab Data Platform"
                            + " dashboard. Synthetic data, not for clinical use.");
            assertThat(info.getCreator()).isEqualTo("NPHRL Lab Data Platform");
            assertThat(info.getProducer()).isEqualTo("NPHRL Lab Data Platform");
            assertThat(info.getAuthor()).isNull();
            assertThat(info.getKeywords()).isNull();
            assertThat(info.getCreationDate().toInstant()).isEqualTo(GENERATED);
            assertThat(document.getDocumentCatalog().getLanguage()).isEqualTo("en");
            assertThat(document.getDocumentCatalog().getViewerPreferences().displayDocTitle())
                    .isTrue();
            assertThat(document.getDocumentCatalog().getMarkInfo()).isNull();
            assertThat(document.getDocumentCatalog().getMetadata()).isNull();
            assertThat(document.getDocumentCatalog().getAcroForm()).isNull();
            assertThat(document.getDocumentCatalog().getOpenAction()).isNull();
            List<String> fonts = new ArrayList<>();
            for (PDPage page : document.getPages()) {
                assertThat(page.getAnnotations()).isEmpty();
                for (COSName name : page.getResources().getFontNames()) {
                    PDFont font = page.getResources().getFont(name);
                    fonts.add(font.getName());
                    assertThat(font.isEmbedded()).as(font.getName()).isTrue();
                    assertThat(font.isStandard14()).as(font.getName()).isFalse();
                    assertThat(font.getName()).matches("[A-Z]{6}\\+PublicSans-(Regular|SemiBold|Italic)");
                }
            }
            assertThat(fonts).isNotEmpty();
        }
    }

    /**
     * A figure drawn digit by digit (each digit centred in a cell of the widest digit) reads as its real text with
     * PDFBox's <b>default</b> text stripper (no raised spacing tolerance), through the {@code /ActualText} of the
     * {@code /Span} around it: every figure of both pages appears whole. Recorded as PDFBox 3.0.8 returns it: without
     * the {@code /ActualText} the default stripper read "1 ,284", "1 4.2%" and "1 00.0%" (gaps between digit cells
     * taken for spaces); with it, "1,284", "14.2%" and "100.0%", sometimes followed by one extra space (the stripper
     * still measures the gaps after the figure's first glyph, whose text is the whole figure, and the others are empty).
     * Viewers' copy and search (Edge, Acrobat) are not tested here.
     */
    @Test
    void figuresReadAsTheirRealTextWithTheDefaultTextStripper() throws IOException {
        List<SummaryDocument> documents = List.of(
                results("Serology", SummaryFixtures.serology(TODAY.minusDays(6), TODAY, false, "READY")),
                results("Haematology/Chemistry", SummaryFixtures.haemChem(TODAY.minusDays(365), TODAY, true, "READY")));
        for (SummaryDocument summary : documents) {
            List<Drawn> figures = WRITER.layout(summary).texts().stream()
                    .filter(Drawn::digitCells)
                    .toList();
            assertThat(figures).isNotEmpty();
            try (PDDocument document = Loader.loadPDF(write(summary))) {
                List<String> pages = new ArrayList<>();
                for (int page = 1; page <= 2; page++) {
                    PDFTextStripper plain = new PDFTextStripper();
                    plain.setStartPage(page);
                    plain.setEndPage(page);
                    pages.add(plain.getText(document));
                }
                for (Drawn figure : figures) {
                    assertThat(pages.get(figure.page() - 1))
                            .as("figure [%s] on page %d", figure.text(), figure.page())
                            .contains(figure.text());
                }
                if (summary.title().startsWith("Serology")) {
                    // One or two spaces after the figure (PDFBox measures the gaps after its first glyph), never three.
                    assertThat(pages.getFirst())
                            .containsPattern(Pattern.compile("Tests completed 1,284 {1,2}(?! )"))
                            .contains("25.0% 14.2% to 40.2%")
                            .contains("100.0%")
                            .doesNotContain("1 ,284")
                            .doesNotContain("1 4.2%")
                            .doesNotContain("1 00.0%");
                }
            }
        }
    }

    /**
     * The digits actually drawn, not only the {@code /ActualText} around them: with the {@code /ActualText} in place,
     * PDFBox 3.0.8's stripper gives a span's first glyph the whole actual text and the later glyphs an empty string, so
     * the parity tests prove the actual text and could not see a figure drawn differently. A stripper that ignores
     * marked content ({@link GlyphsOnly}, with the raised spacing tolerance) reads the glyphs themselves, and every
     * figure drawn in digit cells appears in that text ({@link #drawnGlyphs}: its characters exactly, a gap read as one
     * space allowed), at least as often on its page as it is drawn there, for results
     * (Serology with the CI column, Haem/Chem at its widest over 366 days) and Microbiology (narrow and widest, nationally
     * and for one facility).
     */
    @Test
    void theDigitsDrawnReadAsTheFigureWithoutTheActualText() throws IOException {
        List<SummaryDocument> documents = new ArrayList<>();
        documents.add(results("Serology", SummaryFixtures.serology(TODAY.minusDays(6), TODAY, false, "READY")));
        documents.add(
                results("Haematology/Chemistry", SummaryFixtures.haemChem(TODAY.minusDays(365), TODAY, true, "READY")));
        for (boolean widest : List.of(false, true)) {
            for (CultureExportSummary.FacilityName facility :
                    java.util.Arrays.asList(null, new CultureExportSummary.FacilityName("NARH", LONGEST_FACILITY))) {
                LocalDate first = TODAY.minusDays(179);
                SummaryFixtures.Micro micro = SummaryFixtures.micro(first, TODAY, widest);
                documents.add(CultureSummaryContent.of(
                        SummaryFixtures.microHeading(first, TODAY, facility, GENERATED),
                        micro.figures(),
                        micro.months(),
                        micro.antibiogram(),
                        SummaryFixtures.referenceCodes()));
            }
        }
        int checked = 0;
        for (SummaryDocument summary : documents) {
            List<Drawn> figures = WRITER.layout(summary).texts().stream()
                    .filter(Drawn::digitCells)
                    .toList();
            assertThat(figures).as(summary.title()).isNotEmpty();
            try (PDDocument document = Loader.loadPDF(write(summary))) {
                for (int page = 1; page <= document.getNumberOfPages(); page++) {
                    GlyphsOnly glyphs = new GlyphsOnly();
                    glyphs.setStartPage(page);
                    glyphs.setEndPage(page);
                    String text = glyphs.getText(document);
                    int onPage = page;
                    java.util.Map<String, Long> drawn = figures.stream()
                            .filter(figure -> figure.page() == onPage)
                            .collect(java.util.stream.Collectors.groupingBy(
                                    Drawn::text, java.util.stream.Collectors.counting()));
                    for (java.util.Map.Entry<String, Long> figure : drawn.entrySet()) {
                        assertThat(occurrences(text, drawnGlyphs(figure.getKey())))
                                .as(
                                        "figure [%s] drawn %d times on page %d of %s",
                                        figure.getKey(), figure.getValue(), page, summary.title())
                                .isGreaterThanOrEqualTo(figure.getValue());
                        checked++;
                    }
                }
            }
        }
        assertThat(checked).isGreaterThan(documents.size());
    }

    /**
     * {@link GlyphsOnly} really ignores {@code /ActualText}: on a page whose glyphs "123" sit in a {@code /Span} whose
     * actual text is "987", the default stripper reads "987" and {@link GlyphsOnly} reads "123".
     */
    @Test
    void theGlyphsOnlyStripperIgnoresTheActualText() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (PDDocument pdf = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            pdf.addPage(page);
            PDFont font = FONTS.load(pdf, Face.REGULAR);
            try (PDPageContentStream content = new PDPageContentStream(pdf, page)) {
                COSDictionary properties = new COSDictionary();
                properties.setString(COSName.ACTUAL_TEXT, "987");
                content.beginMarkedContent(COSName.getPDFName("Span"), PDPropertyList.create(properties));
                content.beginText();
                content.setFont(font, 12);
                content.newLineAtOffset(72, 700);
                content.showText("123");
                content.endText();
                content.endMarkedContent();
            }
            // Saved and read back, as the summaries are: the subset font's ToUnicode map is written on saving.
            pdf.save(bytes);
        }
        try (PDDocument pdf = Loader.loadPDF(bytes.toByteArray())) {
            assertThat(new PDFTextStripper().getText(pdf)).contains("987").doesNotContain("123");
            assertThat(new GlyphsOnly().getText(pdf)).contains("123").doesNotContain("987");
        }
    }

    // ---- U1-10: text safety ----

    @Test
    void markupInALabelIsDrawnLiterally() throws IOException {
        DashboardSummaries.Summary figures = SummaryFixtures.haemChem(TODAY.minusDays(6), TODAY, false, "READY");
        List<DashboardSummaries.Kpi> kpis = new ArrayList<>(figures.kpis());
        DashboardSummaries.Kpi first = kpis.getFirst();
        kpis.set(0, relabel(first, "<b>&amp;</b>"));
        byte[] bytes = write(results("Haematology/Chemistry", withKpis(figures, kpis)));
        try (PDDocument document = Loader.loadPDF(bytes)) {
            assertThat(pageText(document, 1)).contains("<b>&amp;</b>");
        }
    }

    @ParameterizedTest
    @ValueSource(
            ints = {0x00, 0x09, 0x0A, 0x1B, 0x7F, 0x85, 0x9F, 0x2060, 0x202A, 0x202E, 0x2066, 0x2069, 0x4E00, 0x1F600})
    void aRefusedCharacterAnywhereFailsTheWholeDocument(int codePoint) {
        DashboardSummaries.Summary figures = SummaryFixtures.haemChem(TODAY.minusDays(6), TODAY, false, "READY");
        List<DashboardSummaries.Kpi> kpis = new ArrayList<>(figures.kpis());
        kpis.set(1, relabel(kpis.get(1), "Abnormal" + Character.toString(codePoint) + " results"));
        SummaryDocument document = results("Haematology/Chemistry", withKpis(figures, kpis));
        assertThatThrownBy(() -> write(document)).isInstanceOf(PdfText.UnsafeText.class);
        // In the department name (the page title and the ASCII-only Info title) too.
        assertThatThrownBy(() -> write(results(
                        "Haemato" + Character.toString(codePoint) + "logy",
                        SummaryFixtures.haemChem(TODAY.minusDays(6), TODAY, false, "READY"))))
                .isInstanceOf(PdfText.UnsafeText.class);
    }

    // ---- parity-only texts are never drawn ----

    /**
     * The dashboard sentences the states keep for the parity check only ({@code Qc.parityOnly()}) are never drawn: each
     * drawn line's full text before wrapping is compared, for every QC state (a substring test on extracted text could
     * not tell "No QC runs" the PDF's own cell from the tile's headline).
     */
    @Test
    void noParityOnlyDashboardSentenceIsDrawn() {
        List<String> checked = new ArrayList<>();
        for (String qc : List.of("READY", "NOT_PERMITTED", "PREPARING", "FAILED", "NO_RUNS")) {
            DashboardSummaries.Summary figures = "NO_RUNS".equals(qc)
                    ? noRuns(SummaryFixtures.serology(TODAY.minusDays(6), TODAY, false, "READY"))
                    : SummaryFixtures.serology(TODAY.minusDays(6), TODAY, false, qc);
            SummaryDocument document = results("Serology", figures);
            List<String> parityOnly = new ArrayList<>();
            for (DashboardSummaries.Kpi kpi : figures.kpis()) {
                KpiStates.of(kpi, figures.range(), figures.previousRange()).ifPresent(state -> {
                    if (state instanceof KpiStates.Qc tile) {
                        parityOnly.addAll(tile.parityOnly());
                    }
                });
            }
            assertThat(parityOnly).isNotEmpty();
            assertThat(document.parityOnly()).containsExactlyInAnyOrderElementsOf(parityOnly);
            for (Drawn drawn : WRITER.layout(document).texts()) {
                assertThat(parityOnly).as("%s: %s", qc, drawn.source()).doesNotContain(drawn.source());
            }
            checked.addAll(parityOnly);
        }
        assertThat(checked).contains("Quality-control results are being prepared", "1,284 rejected");
    }

    @Test
    void aDocumentThatWouldDrawAParityOnlyTextIsRefused() {
        SummaryDocument document =
                results("Serology", SummaryFixtures.serology(TODAY.minusDays(6), TODAY, false, "PREPARING"));
        SummaryDocument tampered = new SummaryDocument(
                document.title(),
                document.infoTitle(),
                document.subject(),
                document.generatedAt(),
                document.headingLines(),
                document.keyFigures(),
                List.of(Text.words(SummaryTexts.QC_PREPARING_TEXT)),
                document.notes(),
                document.page2(),
                document.parityOnly(),
                document.charts(),
                document.antibiogram());
        assertThatThrownBy(() -> WRITER.layout(tampered)).isInstanceOf(IllegalStateException.class);
    }

    // ---- U2-6: page 2, the texts, the notes moving ----

    /**
     * The tables of page 2 are unchanged by the charts: every string of page 2 apart from the footer and a moved notes
     * block is drawn exactly where the same document without charts draws it.
     */
    @Test
    void theChartsLeaveThePage2TablesUnchanged() {
        List<SummaryDocument> documents = new ArrayList<>();
        for (int days : DAYS) {
            LocalDate first = TODAY.minusDays(days - 1L);
            documents.add(results("Serology", SummaryFixtures.serology(first, TODAY, true, "READY")));
            documents.add(results("Haematology/Chemistry", SummaryFixtures.haemChem(first, TODAY, false, "READY")));
            SummaryFixtures.Micro micro = SummaryFixtures.micro(first, TODAY, true);
            documents.add(CultureSummaryContent.of(
                    SummaryFixtures.microHeading(first, TODAY, null, GENERATED),
                    micro.figures(),
                    micro.months(),
                    micro.antibiogram(),
                    SummaryFixtures.referenceCodes()));
        }
        documents.add(fullestTrendColumn());
        for (SummaryDocument document : documents) {
            assertThat(document.charts()).isNotEmpty();
            List<Drawn> with = page2Tables(WRITER.layout(document), document);
            List<Drawn> without = page2Tables(WRITER.layout(withoutCharts(document)), document);
            assertThat(with).as(document.headingLines().getFirst()).isNotEmpty().isEqualTo(without);
        }
    }

    /**
     * The Subject, results notes 6 and 7 and Microbiology note 6 are the Cut line table's with-charts texts; "Data
     * starts ..." moves from under the volume table to under the chart (decision 4), printed once.
     */
    @Test
    void theTextsThatDifferAreTheWithChartsVariants() {
        SummaryDocument serology =
                results("Serology", SummaryFixtures.serology(TODAY.minusDays(89), TODAY, false, "READY"));
        assertThat(serology.subject())
                .isEqualTo("Key figures, two charts and the tables behind them from the NPHRL Lab Data Platform"
                        + " dashboard. Synthetic data, not for clinical use.");
        assertThat(serology.notes())
                .contains(
                        "Weekly tables list Monday to Sunday weeks; a part week at either end and the week that is not"
                                + " over are marked as such. Charts draw whole weeks that are over only.",
                        "The dashboard shows tests completed as a figure; the table and chart here give the same count"
                                + " by day or week.");
        SummaryDocument haemChem =
                results("Haematology/Chemistry", SummaryFixtures.haemChem(TODAY.minusDays(89), TODAY, false, "READY"));
        assertThat(haemChem.notes())
                .contains(SummaryPdf.RESULTS_NOTE_WEEKS)
                .doesNotContain(SummaryPdf.RESULTS_NOTE_VOLUME);
        // The data start in the 90 days: said once, under the chart, no longer under the table.
        String dataStarts = SummaryTexts.dataStartsNote(TODAY.minusDays(89).plusDays(9));
        assertThat(serology.page2().under()).extracting(Text::full).doesNotContain(dataStarts);
        assertThat(serology.charts().getFirst().notes()).contains(dataStarts);
        long drawn = WRITER.layout(serology).texts().stream()
                .filter(text -> text.source().contains(dataStarts))
                .map(Drawn::source)
                .distinct()
                .count();
        assertThat(drawn).isEqualTo(1);
    }

    /**
     * When page 1 is full below the charts, the notes move as one block to page 2, under the tables at the full width,
     * and the document is still exactly two pages that fit; otherwise they stay on page 1.
     */
    @Test
    void theNotesMoveToPage2WhenPage1IsFull() {
        DashboardSummaries.Summary figures = SummaryFixtures.haemChem(TODAY.minusDays(6), TODAY, true, "READY");
        List<DashboardSummaries.Kpi> kpis = new ArrayList<>();
        for (int copy = 0; copy < 2; copy++) {
            kpis.addAll(figures.kpis());
        }
        SummaryDocument full = results("Haematology/Chemistry", withKpis(figures, kpis));
        Layout layout = WRITER.layout(full);
        assertThat(layout.notesPage()).isEqualTo(2);
        assertThat(fitProblems(layout, "page 1 full")).isEmpty();
        Drawn heading = layout.texts().stream()
                .filter(drawn -> drawn.source().equals(SummaryPdf.HOW_COUNTED))
                .findFirst()
                .orElseThrow();
        assertThat(heading.page()).isEqualTo(2);
        assertThat(heading.fullWidth()).isTrue();
        float lowestTable = (float) layout.texts().stream()
                .filter(drawn -> drawn.page() == 2 && !drawn.fullWidth())
                .mapToDouble(Drawn::baseline)
                .min()
                .orElseThrow();
        assertThat(heading.baseline()).isLessThan(lowestTable);
        for (String note : full.notes()) {
            assertThat(layout.texts().stream().filter(drawn -> drawn.source().equals(note)))
                    .isNotEmpty()
                    .allMatch(drawn -> drawn.page() == 2);
        }

        Layout usual = WRITER.layout(
                results("Haematology/Chemistry", SummaryFixtures.haemChem(TODAY.minusDays(89), TODAY, true, "READY")));
        assertThat(usual.notesPage()).isEqualTo(1);
    }

    // ---- U2-7: vector paths and glyphs, token colours ----

    /**
     * The charts are vector paths and glyphs only: no image XObject, no transparency group, no graphics state, shading
     * or pattern; every colour painted is a {@link PdfTokens} colour, the charts' among them (series 1 and 2, the band).
     */
    @Test
    void theChartsAreVectorPathsInTokenColoursOnly() throws IOException {
        java.util.Set<String> painted = new java.util.TreeSet<>();
        List<SummaryDocument> documents = List.of(
                results("Serology", SummaryFixtures.serology(TODAY.minusDays(365), TODAY, true, "READY")),
                results("Serology", SummaryFixtures.serology(TODAY.minusDays(89), TODAY, false, "READY")),
                results("Haematology/Chemistry", SummaryFixtures.haemChem(TODAY.minusDays(89), TODAY, false, "READY")),
                fullestTrendColumn());
        List<SummaryDocument> all = new ArrayList<>(documents);
        SummaryFixtures.Micro micro = SummaryFixtures.micro(TODAY.minusDays(89), TODAY, false);
        all.add(CultureSummaryContent.of(
                SummaryFixtures.microHeading(TODAY.minusDays(89), TODAY, null, GENERATED),
                micro.figures(),
                micro.months(),
                micro.antibiogram(),
                SummaryFixtures.referenceCodes()));
        for (SummaryDocument document : all) {
            PdfChecks.Paint paint = PdfChecks.paint(write(document));
            assertThat(paint.problems()).as(document.title()).isEmpty();
            assertThat(PdfChecks.tokenColours()).as(document.title()).containsAll(paint.colours());
            painted.addAll(paint.colours());
        }
        assertThat(painted)
                .contains(PdfTokens.CHART_1.hex(), PdfTokens.CHART_2.hex(), PdfTokens.CHART_1_BAND.hex())
                .contains(PdfTokens.GRID.hex(), PdfTokens.BORDER.hex());
    }

    /** A chart's strings are drawn and scanned like any other: glyphs of the fonts only, and found in the page text. */
    @Test
    void theChartStringsAreRealTextOnPage1() throws IOException {
        SummaryDocument document =
                results("Haematology/Chemistry", SummaryFixtures.haemChem(TODAY.minusDays(89), TODAY, false, "READY"));
        try (PDDocument pdf = Loader.loadPDF(write(document))) {
            String page1 = pageText(pdf, 1);
            assertThat(page1)
                    .contains("Tests completed per week")
                    .contains("Turnaround time by week (median and 90th percentile)")
                    .contains(SummaryPdf.AXIS_WEEK)
                    .contains(SummaryCases.P90_SERIES_NAME)
                    .contains("Median");
        }
    }

    // ---- S3b.13 U6b: the antibiogram from page 3 on (D118) ----

    /**
     * The range lengths the antibiogram is drawn for: a sample, the nine of {@link #DAYS} (the presets and the bounds,
     * as for pages 1 and 2), not every length from 1 to 366 (U6 review, part one). On the antibiogram pages the range
     * length changes only the period line, "Period: <range> (<n> days, Guyana time)", one line at body size and far
     * narrower than the content width in its widest form, which the sample holds: 366 days ending {@link #TODAY} crosses
     * a year end (both years written) with a three-digit count; 1 day gives the shortest form. The short-range line,
     * which also depends on the length, is drawn in its longest wording by the fixture whatever the length, and its
     * wording per length is pinned by the shared cases (89, 90, 358, 359, 366 days). Every one of 366 lengths would
     * multiply the fit test's layouts (each with its overlap check) about forty times for no other text.
     */
    private static final List<Integer> ANTIBIOGRAM_DAYS = DAYS;

    /**
     * The page count comes from the layout: results files keep exactly two pages ("Page N of 2"); a Microbiology file
     * with a short antibiogram (one organism per panel) has three, the fullest state of today four, each page with the
     * footer and "Page N of M" for its own count; {@code write} returns the count it wrote.
     */
    @Test
    void thePageCountFollowsTheLayout() throws IOException {
        SummaryDocument serology =
                results("Serology", SummaryFixtures.serology(TODAY.minusDays(89), TODAY, false, "READY"));
        assertThat(serology.antibiogram()).isNull();
        assertThat(WRITER.layout(serology).pages()).isEqualTo(SummaryPdf.RESULTS_PAGES);
        assertThat(WRITER.write(serology, new ByteArrayOutputStream())).isEqualTo(2);
        for (SummaryFixtures.Rows rows :
                List.of(SummaryFixtures.Rows.FIRST_OF_EACH, SummaryFixtures.Rows.EVERY_ORGANISM)) {
            int expected = rows == SummaryFixtures.Rows.FIRST_OF_EACH ? 3 : 4;
            SummaryDocument micro = microWithAntibiogram(179, null, SummaryFixtures.Cells.WIDEST, rows, 3, 0);
            assertThat(WRITER.layout(micro).pages()).as(rows.name()).isEqualTo(expected);
            assertThat(WRITER.write(micro, new ByteArrayOutputStream())).isEqualTo(expected);
            try (PDDocument document = Loader.loadPDF(write(micro))) {
                assertThat(document.getNumberOfPages()).isEqualTo(expected);
                for (int page = 1; page <= expected; page++) {
                    PDPage sheet = document.getPage(page - 1);
                    assertThat(sheet.getMediaBox().getWidth()).isEqualTo(PDRectangle.A4.getWidth());
                    assertThat(sheet.getMediaBox().getHeight()).isEqualTo(PDRectangle.A4.getHeight());
                    assertThat(pageText(document, page))
                            .contains(SummaryPdf.FOOTER)
                            .contains("Page " + page + " of " + expected)
                            .doesNotContainPattern("Page \\d of (?!" + expected + ")");
                }
                assertThat(pageText(document, 3)).startsWith(AntibiogramCells.HEADING + "\n");
            }
        }
        assertThat(SummaryPdf.pageText(4, 4)).isEqualTo("Page 4 of 4");
        assertThatThrownBy(() -> SummaryPdf.pageText(3, 2)).isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * Row 33 with D118, the cut-line test: the fullest antibiogram of today (every organism with a panel, 11 columns,
     * "100.0%" over "9,999" in every cell or every state in turn, the longest facility name, the sampled range lengths
     * of {@link #ANTIBIOGRAM_DAYS} (1 to 366 days), the short-range line, and the note with both conditional sentences
     * at {@code excludedNonUrine} 1 and 2 with {@code unpanelledFirstIsolates} above 0) fits on pages 3 and 4: four
     * pages, every string of every page
     * inside its cell and the content box, no two strings overlapping, figures on one line, headers on at most two
     * lines; no table split across pages, the key and the note together, page 4 headed "Antibiogram, continued"; and
     * the break between pages 3 and 4 is the one the balance rule chooses ({@link #balanceProblems}), worked out here
     * from the measured blocks, not named.
     */
    @Test
    void theFullestAntibiogramFitsOnPages3And4() {
        assertThat(antibiogramFitProblems(SummaryFixtures.Rows.EVERY_ORGANISM, 4))
                .isEmpty();
    }

    /**
     * The balance rule chooses a break that is not after the first table when that balances the two pages better: with
     * the large panel last (a made-up order), the four small tables on page 3 and the large one with the key and the
     * note on page 4.
     */
    @Test
    void theBalanceRuleCanBreakAfterALaterTable() {
        assertThat(antibiogramFitProblems(SummaryFixtures.Rows.LARGE_PANEL_LAST, 4))
                .isEmpty();
        Layout layout = WRITER.layout(microWithAntibiogram(
                179, null, SummaryFixtures.Cells.WIDEST, SummaryFixtures.Rows.LARGE_PANEL_LAST, 3, 1));
        assertThat(tablesOnFirstAntibiogramPage(layout)).isGreaterThan(1);
    }

    /**
     * A single table that does not fit page 3 together with the key and the note: there is no table to move, so the key
     * and the note go to page 4 alone, under "Antibiogram, continued".
     */
    @Test
    void aSingleTableKeepsPage3AndTheKeyAndNoteGoToPage4() {
        assertThat(antibiogramFitProblems(SummaryFixtures.Rows.ONE_LARGE_TABLE, 4))
                .isEmpty();
        Layout layout = WRITER.layout(microWithAntibiogram(
                179, null, SummaryFixtures.Cells.WIDEST, SummaryFixtures.Rows.ONE_LARGE_TABLE, 3, 1));
        assertThat(layout.antibiogramBlocks())
                .extracting(SummaryPdfWriter.Block::name, SummaryPdfWriter.Block::page)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("table 1", 3),
                        org.assertj.core.groups.Tuple.tuple(SummaryPdfWriter.KEY_AND_NOTE, 4));
    }

    /** A short antibiogram (the first organism of each panel; every table, column and key line) fits on page 3 alone. */
    @Test
    void aShortAntibiogramFitsOnPage3() {
        assertThat(antibiogramFitProblems(SummaryFixtures.Rows.FIRST_OF_EACH, 3))
                .isEmpty();
    }

    /**
     * More than today (every panel twice, 10 tables and 30 rows): two pages are not enough, so each table goes whole on
     * the first page with room for it, a new page headed "Antibiogram, continued" when the next does not fit, and the
     * last table stays with the key and the note; the antibiogram takes pages 3 to 5 and the file has five pages, every
     * one inside its content box.
     */
    @Test
    void aLongerAntibiogramContinuesOnAFifthPage() {
        assertThat(antibiogramFitProblems(SummaryFixtures.Rows.EVERY_PANEL_TWICE, 5))
                .isEmpty();
    }

    /**
     * The fit checks over every variant of {@code rows}: the expected page count, {@link #fitProblems}, and the
     * antibiogram's own rules ({@link #antibiogramPageProblems}).
     */
    private static List<String> antibiogramFitProblems(SummaryFixtures.Rows rows, int pages) {
        List<String> problems = new ArrayList<>();
        for (int days : ANTIBIOGRAM_DAYS) {
            for (CultureExportSummary.FacilityName facility :
                    java.util.Arrays.asList(null, new CultureExportSummary.FacilityName("NARH", LONGEST_FACILITY))) {
                for (long excluded : List.of(1L, 2L)) {
                    for (SummaryFixtures.Cells cells : SummaryFixtures.Cells.values()) {
                        SummaryDocument document = microWithAntibiogram(days, facility, cells, rows, 1_284, excluded);
                        String what = "%s, %d days, %s, excluded %d, %s"
                                .formatted(rows, days, facility == null ? "all" : "one facility", excluded, cells);
                        try {
                            Layout layout = WRITER.layout(document);
                            if (layout.pages() != pages) {
                                problems.add(what + ": " + layout.pages() + " pages, not " + pages);
                            }
                            problems.addAll(fitProblems(layout, what, layout.pages()));
                            problems.addAll(antibiogramPageProblems(layout, document, what));
                            problems.addAll(balanceProblems(layout, what));
                        } catch (IllegalStateException refused) {
                            problems.add(what + ": " + refused.getMessage());
                        }
                    }
                }
            }
        }
        return problems.stream().distinct().toList();
    }

    /**
     * The antibiogram's page rules: one block per table and one for the key and the note, in document order, each on one
     * page from page 3 on (so no table is split and the key and the note stay together), on pages in order, each inside
     * the body area; every antibiogram string other than the footer lies inside a block or above the first block of
     * its page (the heading lines there); the key and the note last; "Antibiogram, continued" drawn once at the top of
     * every antibiogram page after the first and never elsewhere.
     */
    static List<String> antibiogramPageProblems(Layout layout, SummaryDocument document, String what) {
        List<String> problems = new ArrayList<>();
        List<SummaryPdfWriter.Block> blocks = layout.antibiogramBlocks();
        List<String> names = new ArrayList<>();
        for (int index = 1; index <= document.antibiogram().tables().size(); index++) {
            names.add("table " + index);
        }
        names.add(SummaryPdfWriter.KEY_AND_NOTE);
        if (!blocks.stream().map(SummaryPdfWriter.Block::name).toList().equals(names)) {
            problems.add(what + ": blocks "
                    + blocks.stream().map(SummaryPdfWriter.Block::name).toList());
        }
        int previous = SummaryPdf.FIRST_ANTIBIOGRAM_PAGE;
        for (SummaryPdfWriter.Block block : blocks) {
            if (block.page() < previous || block.page() > layout.pages()) {
                problems.add(what + ": " + block.name() + " on page " + block.page());
            }
            previous = block.page();
            if (block.top() > SummaryPdfWriter.TOP + TOLERANCE || block.bottom() < WRITER.bodyBottom() - TOLERANCE) {
                problems.add(what + ": " + block.name() + " outside the body area: " + block);
            }
        }
        if (!blocks.isEmpty() && blocks.getLast().page() != layout.pages()) {
            problems.add(what + ": the key and the note are not on the last page");
        }
        for (Drawn drawn : layout.texts()) {
            if (drawn.page() < SummaryPdf.FIRST_ANTIBIOGRAM_PAGE || drawn.fullWidth() && isFooter(drawn)) {
                continue;
            }
            List<SummaryPdfWriter.Block> onPage = blocks.stream()
                    .filter(block -> block.page() == drawn.page())
                    .toList();
            boolean inBlock = onPage.stream()
                    .anyMatch(block -> drawn.baseline() <= block.top() + TOLERANCE
                            && drawn.baseline() >= block.bottom() - TOLERANCE);
            boolean aboveBlocks =
                    !onPage.isEmpty() && drawn.baseline() > onPage.getFirst().top();
            if (!inBlock && !aboveBlocks) {
                problems.add("%s: [%s] on page %d outside every block".formatted(what, drawn.text(), drawn.page()));
            }
        }
        for (int page = SummaryPdf.FIRST_ANTIBIOGRAM_PAGE; page <= layout.pages(); page++) {
            int onPage = page;
            List<Drawn> continued = layout.texts().stream()
                    .filter(drawn -> drawn.page() == onPage && drawn.source().equals(AntibiogramCells.CONTINUED))
                    .toList();
            int expected = page == SummaryPdf.FIRST_ANTIBIOGRAM_PAGE ? 0 : 1;
            if (continued.size() != expected) {
                problems.add(what + ": page " + page + " has " + continued.size() + " continued headings");
            } else if (expected == 1) {
                float highest = (float) layout.texts().stream()
                        .filter(drawn -> drawn.page() == onPage)
                        .mapToDouble(Drawn::baseline)
                        .max()
                        .orElseThrow();
                if (continued.getFirst().baseline() != highest) {
                    problems.add(what + ": the continued heading is not first on page " + page);
                }
            }
        }
        if (layout.texts().stream()
                .anyMatch(drawn -> drawn.page() < SummaryPdf.FIRST_ANTIBIOGRAM_PAGE
                        && drawn.source().equals(AntibiogramCells.CONTINUED))) {
            problems.add(what + ": a continued heading before the antibiogram");
        }
        return problems;
    }

    /** The number of table blocks on the first antibiogram page. */
    static int tablesOnFirstAntibiogramPage(Layout layout) {
        return (int) layout.antibiogramBlocks().stream()
                .filter(block -> block.page() == SummaryPdf.FIRST_ANTIBIOGRAM_PAGE
                        && !block.name().equals(SummaryPdfWriter.KEY_AND_NOTE))
                .count();
    }

    /**
     * The page-break rule of D118 (decided by the main session), worked out again from the measured blocks: each
     * block's height ({@code top - bottom}), the room the heading part of page 3 and the "continued" heading take (the
     * top of each page's first block), and the body area. One antibiogram page when everything fits there; on two pages
     * the break between tables for which both fit and the used heights differ least, the earlier on a tie, and the key
     * and the note alone on the second page only when no break between tables fits; on more pages, the last table on
     * the page of the key and the note when the two fit one page together.
     */
    static List<String> balanceProblems(Layout layout, String what) {
        List<String> problems = new ArrayList<>();
        List<SummaryPdfWriter.Block> blocks = layout.antibiogramBlocks();
        if (blocks.isEmpty()) {
            return problems;
        }
        int first = SummaryPdf.FIRST_ANTIBIOGRAM_PAGE;
        int antibiogramPages = layout.pages() - first + 1;
        float room = SummaryPdfWriter.TOP - WRITER.bodyBottom();
        SummaryPdfWriter.Block keyAndNote = blocks.getLast();
        List<SummaryPdfWriter.Block> tables = blocks.subList(0, blocks.size() - 1);
        int tablesCount = tables.size();
        float heading = SummaryPdfWriter.TOP
                - blocks.stream()
                        .filter(block -> block.page() == first)
                        .findFirst()
                        .orElseThrow()
                        .top();
        float total = heading;
        for (SummaryPdfWriter.Block block : blocks) {
            total += block.top() - block.bottom();
        }
        if (antibiogramPages == 1) {
            return problems;
        }
        if (total <= room + TOLERANCE) {
            problems.add(what + ": everything fits page 3 but takes " + antibiogramPages + " pages");
        }
        if (antibiogramPages == 2) {
            float continued = SummaryPdfWriter.TOP
                    - blocks.stream()
                            .filter(block -> block.page() == first + 1)
                            .findFirst()
                            .orElseThrow()
                            .top();
            int best = 0;
            float bestDifference = Float.MAX_VALUE;
            for (int split = 1; split <= tablesCount; split++) {
                if (split == tablesCount && best > 0) {
                    break; // the key and the note alone only when no break between tables fits
                }
                float page3 = heading;
                float page4 = continued + keyAndNote.top() - keyAndNote.bottom();
                for (int index = 0; index < tablesCount; index++) {
                    float height = tables.get(index).top() - tables.get(index).bottom();
                    if (index < split) {
                        page3 += height;
                    } else {
                        page4 += height;
                    }
                }
                if (page3 <= room + TOLERANCE
                        && page4 <= room + TOLERANCE
                        && Math.abs(page3 - page4) < bestDifference - TOLERANCE) {
                    best = split;
                    bestDifference = Math.abs(page3 - page4);
                }
            }
            if (tablesOnFirstAntibiogramPage(layout) != best) {
                problems.add(what + ": " + tablesOnFirstAntibiogramPage(layout) + " tables on page 3, the rule gives "
                        + best);
            }
        } else if (tablesCount > 0) {
            SummaryPdfWriter.Block last = tables.getLast();
            float continued = SummaryPdfWriter.TOP
                    - blocks.stream()
                            .filter(block -> block.page() > first)
                            .findFirst()
                            .orElseThrow()
                            .top();
            boolean together =
                    last.top() - last.bottom() + keyAndNote.top() - keyAndNote.bottom() <= room - continued + TOLERANCE;
            if (last.page() != keyAndNote.page() && together) {
                problems.add(what + ": the last table is not with the key and the note");
            }
        }
        return problems;
    }

    private static boolean isFooter(Drawn drawn) {
        return drawn.source().equals(SummaryPdf.FOOTER) || drawn.source().startsWith("Page ");
    }

    /**
     * Rows 33 and 35: each key name is drawn by the key-name painter as exactly one string, equal to its reference name,
     * on one line in its own cell (on the key's page, page 4 in the fullest state), which is wide enough for the longest
     * reference name (the reference name of SXT); "(urine isolates)" after NIT, NOR and FOS is drawn in a cell of its
     * own, never by the key-name painter.
     */
    @Test
    void everyKeyNameIsExactlyOneDrawnStringInItsOwnCell() {
        SummaryDocument document = microWithAntibiogram(
                179, null, SummaryFixtures.Cells.WIDEST, SummaryFixtures.Rows.EVERY_ORGANISM, 3, 0);
        Layout layout = WRITER.layout(document);
        int keyPage = layout.antibiogramBlocks().getLast().page();
        assertThat(keyPage).isEqualTo(4);
        List<SummaryDocument.KeyEntry> key = document.antibiogram().key();
        assertThat(key)
                .extracting(SummaryDocument.KeyEntry::name)
                .containsExactlyElementsOf(SummaryFixtures.referenceNames());
        for (SummaryDocument.KeyEntry entry : key) {
            List<Drawn> drawn = layout.texts().stream()
                    .filter(text ->
                            text.text().contains(entry.name()) || text.source().contains(entry.name()))
                    .toList();
            assertThat(drawn).as(entry.name()).hasSize(1);
            Drawn name = drawn.getFirst();
            assertThat(name.agentName()).isTrue();
            assertThat(name.text()).isEqualTo(entry.name()).isEqualTo(name.source());
            assertThat(name.page()).isEqualTo(keyPage);
            assertThat(name.line()).isZero();
            assertThat(name.digitCells()).isFalse();
        }
        // The name column holds the widest reference name of the file (today the 29-character one of SXT).
        float longest = 0;
        for (String reference : SummaryFixtures.referenceNames()) {
            longest = Math.max(longest, FONTS.metrics(Face.REGULAR).width(reference, PdfTokens.SMALL));
        }
        assertThat(SummaryPdfWriter.KEY_WIDTHS[1] - 2 * PdfTokens.PADDING).isGreaterThanOrEqualTo(longest);
        List<String> urineOnlyNames = SummaryFixtures.referenceAntibiotics().stream()
                .filter(row -> SummaryFixtures.URINE_ONLY.contains(row.code()))
                .map(SummaryFixtures.ReferenceAntibiotic::name)
                .toList();
        assertThat(urineOnlyNames).hasSize(3);
        List<Drawn> urine = layout.texts().stream()
                .filter(text -> text.text().equals(AntibiogramCells.URINE_ONLY))
                .toList();
        assertThat(urine).hasSize(3).noneMatch(Drawn::agentName);
        List<Drawn> names = layout.texts().stream().filter(Drawn::agentName).toList();
        for (Drawn note : urine) {
            assertThat(names)
                    .noneMatch(name -> name.page() == note.page() && name.cell().equals(note.cell()));
            // On the same key line as the name of NIT, NOR or FOS, after it.
            assertThat(names)
                    .anyMatch(name -> name.page() == note.page()
                            && name.baseline() == note.baseline()
                            && name.x() < note.x()
                            && urineOnlyNames.contains(name.text()));
        }
    }

    /**
     * Row 35, the writer half (D51), on every antibiogram page: from the drawn-string record, every drawn string
     * containing a reference name (read from {@code antibiotics.json}, never from the document) has {@code agentName}
     * true and equals that name exactly, every {@code agentName} string is a reference name on an antibiogram page, and
     * results files and pages 1 and 2 draw none. Short, fullest and longer antibiograms, both cell variants.
     */
    @Test
    void onlyTheKeyNamePainterDrawsAReferenceName() {
        List<String> names = SummaryFixtures.referenceNames();
        List<SummaryDocument> documents = new ArrayList<>();
        int expectedKeyNames = 0;
        for (SummaryFixtures.Rows rows : SummaryFixtures.Rows.values()) {
            for (SummaryFixtures.Cells cells : SummaryFixtures.Cells.values()) {
                SummaryDocument document = microWithAntibiogram(
                        366, new CultureExportSummary.FacilityName("NARH", LONGEST_FACILITY), cells, rows, 1_284, 2);
                documents.add(document);
                expectedKeyNames += document.antibiogram().key().size();
            }
        }
        documents.add(results("Serology", SummaryFixtures.serology(TODAY.minusDays(89), TODAY, true, "READY")));
        documents.add(
                results("Haematology/Chemistry", SummaryFixtures.haemChem(TODAY.minusDays(89), TODAY, true, "READY")));
        int keyNames = 0;
        for (SummaryDocument document : documents) {
            for (Drawn drawn : WRITER.layout(document).texts()) {
                String lower = drawn.text().toLowerCase(java.util.Locale.ROOT);
                boolean holdsName =
                        names.stream().anyMatch(name -> lower.contains(name.toLowerCase(java.util.Locale.ROOT)));
                if (holdsName) {
                    assertThat(drawn.agentName()).as("[%s]", drawn.text()).isTrue();
                    assertThat(names).as("[%s]", drawn.text()).contains(drawn.text());
                }
                if (drawn.agentName()) {
                    assertThat(names).contains(drawn.text());
                    assertThat(drawn.page()).isGreaterThanOrEqualTo(SummaryPdf.FIRST_ANTIBIOGRAM_PAGE);
                    keyNames++;
                }
            }
        }
        assertThat(keyNames).isEqualTo(expectedKeyNames);
    }

    /**
     * U3's review, settled by the main session: a cell under the minimum is drawn as "Too few" over the number tested
     * only; its S, I and R counts (17, 5 and 7 of 29 here) are never drawn, on any antibiogram page. Every percentage
     * has one face and one tone, and every other state is muted: nothing is emphasised by its figure.
     */
    @Test
    void aCellUnderTheMinimumIsDrawnAsTooFewOverTheNumberTestedOnly() {
        Layout layout = WRITER.layout(microWithAntibiogram(
                29, null, SummaryFixtures.Cells.EVERY_STATE, SummaryFixtures.Rows.EVERY_PANEL_TWICE, 0, 0));
        List<Drawn> antibiogram = layout.texts().stream()
                .filter(drawn -> drawn.page() >= SummaryPdf.FIRST_ANTIBIOGRAM_PAGE)
                .toList();
        List<Drawn> tooFew = antibiogram.stream()
                .filter(drawn -> drawn.text().equals(AntibiogramCells.TOO_FEW))
                .toList();
        assertThat(tooFew).isNotEmpty();
        // Tables on more than one antibiogram page, so the rule is checked on every page that holds cells.
        assertThat(tooFew.stream().map(Drawn::page).distinct().count()).isGreaterThan(1);
        for (Drawn cell : tooFew) {
            List<String> inCell = antibiogram.stream()
                    .filter(drawn -> drawn.page() == cell.page() && drawn.cell().equals(cell.cell()))
                    .map(Drawn::text)
                    .toList();
            assertThat(inCell).containsExactly(AntibiogramCells.TOO_FEW, "29");
        }
        assertThat(antibiogram).extracting(Drawn::text).doesNotContain("17", "5", "7");
        List<Drawn> percentages = antibiogram.stream()
                .filter(drawn -> drawn.text().endsWith("%") && drawn.digitCells())
                .toList();
        assertThat(percentages)
                .isNotEmpty()
                .allMatch(drawn -> drawn.tone() == SummaryDocument.Tone.TEXT
                        && drawn.face() == Face.REGULAR
                        && drawn.size() == PdfTokens.SMALL);
        assertThat(antibiogram.stream()
                        .filter(drawn -> List.of(AntibiogramCells.TOO_FEW, "29", AntibiogramCells.NOT_ON_PANEL)
                                .contains(drawn.text())))
                .isNotEmpty()
                .allMatch(drawn -> drawn.tone() == SummaryDocument.Tone.MUTED);
    }

    /**
     * Tables, rows, columns and the key are drawn in the order the document holds them (the form's panels and
     * organisms, the reference list's antibiotics), whatever the figures and across pages: the widest cells and every
     * state in turn give the same sequence of captions, organism names, codes and key names, and the tables' pages never
     * go back.
     */
    @Test
    void theAntibiogramIsDrawnInTheOrderGivenWhateverTheFigures() {
        for (SummaryFixtures.Rows rows : SummaryFixtures.Rows.values()) {
            Layout widest = WRITER.layout(microWithAntibiogram(179, null, SummaryFixtures.Cells.WIDEST, rows, 0, 0));
            Layout everyState =
                    WRITER.layout(microWithAntibiogram(179, null, SummaryFixtures.Cells.EVERY_STATE, rows, 0, 0));
            assertThat(orderedTexts(widest)).as(rows.name()).isNotEmpty().isEqualTo(orderedTexts(everyState));
            assertThat(widest.antibiogramBlocks())
                    .extracting(SummaryPdfWriter.Block::page)
                    .isSorted();
        }
    }

    /** A table wider than the content width (12 columns, which the split at 11 never makes) is refused. */
    @Test
    void anAntibiogramTableWiderThanThePageIsRefused() {
        SummaryDocument document =
                microWithAntibiogram(179, null, SummaryFixtures.Cells.WIDEST, SummaryFixtures.Rows.FIRST_OF_EACH, 0, 0);
        SummaryDocument.Antibiogram antibiogram = document.antibiogram();
        SummaryDocument.AntibiogramTable first = antibiogram.tables().getFirst();
        List<SummaryDocument.AntibioticColumn> twelve = new ArrayList<>(first.antibiotics());
        twelve.add(new SummaryDocument.AntibioticColumn("OXA", "Access"));
        List<SummaryDocument.OrganismRow> rows = new ArrayList<>();
        for (SummaryDocument.OrganismRow row : first.rows()) {
            List<AntibiogramCells.CellText> cells = new ArrayList<>(row.cells());
            cells.add(cells.getFirst());
            rows.add(new SummaryDocument.OrganismRow(row.name(), row.firstIsolates(), cells));
        }
        SummaryDocument wide = withAntibiogram(
                document,
                new SummaryDocument.Antibiogram(
                        antibiogram.headingLines(),
                        antibiogram.intro(),
                        antibiogram.shortRange(),
                        List.of(new SummaryDocument.AntibiogramTable(first.caption(), twelve, rows, null)),
                        null,
                        antibiogram.key(),
                        antibiogram.note()));
        assertThatThrownBy(() -> WRITER.layout(wide))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(SummaryPdfWriter.ANTIBIOGRAM_TOO_WIDE);
    }

    /** A table taller than a whole page is refused, never split across pages. */
    @Test
    void anAntibiogramTableTallerThanAPageIsRefused() {
        SummaryDocument document = microWithAntibiogram(
                179, null, SummaryFixtures.Cells.WIDEST, SummaryFixtures.Rows.EVERY_ORGANISM, 0, 0);
        SummaryDocument.Antibiogram antibiogram = document.antibiogram();
        SummaryDocument.AntibiogramTable first = antibiogram.tables().getFirst();
        List<SummaryDocument.OrganismRow> rows = new ArrayList<>();
        for (int copy = 0; copy < 4; copy++) {
            rows.addAll(first.rows());
        }
        SummaryDocument tall = withAntibiogram(
                document,
                new SummaryDocument.Antibiogram(
                        antibiogram.headingLines(),
                        antibiogram.intro(),
                        antibiogram.shortRange(),
                        List.of(new SummaryDocument.AntibiogramTable(first.caption(), first.antibiotics(), rows, null)),
                        null,
                        antibiogram.key(),
                        antibiogram.note()));
        assertThatThrownBy(() -> WRITER.layout(tall))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(SummaryPdfWriter.DOES_NOT_FIT);
    }

    /** Captions, organism names, antibiotic codes and key names of the antibiogram pages, in drawing order. */
    private static List<String> orderedTexts(Layout layout) {
        java.util.Set<String> codes = new java.util.HashSet<>();
        SummaryFixtures.referenceAntibiotics().forEach(row -> codes.add(row.code()));
        return layout.texts().stream()
                .filter(drawn -> drawn.page() >= SummaryPdf.FIRST_ANTIBIOGRAM_PAGE)
                .filter(drawn -> drawn.face() == Face.ITALIC || codes.contains(drawn.text()) || drawn.agentName())
                .map(Drawn::text)
                .toList();
    }

    /**
     * The Microbiology summary of {@code days} days ending {@link #TODAY} with its antibiogram
     * ({@link SummaryFixtures#antibiogram}): the organism rows {@code rows} says.
     */
    static SummaryDocument microWithAntibiogram(
            int days,
            CultureExportSummary.FacilityName facility,
            SummaryFixtures.Cells cells,
            SummaryFixtures.Rows rows,
            long unpanelled,
            long excluded) {
        LocalDate first = TODAY.minusDays(days - 1L);
        CultureExportSummary.Heading heading = SummaryFixtures.microHeading(first, TODAY, facility, GENERATED);
        SummaryFixtures.Micro micro = SummaryFixtures.micro(first, TODAY, true);
        SummaryDocument document = CultureSummaryContent.of(
                heading, micro.figures(), micro.months(), micro.antibiogram(), SummaryFixtures.referenceCodes());
        return withAntibiogram(document, SummaryFixtures.antibiogram(heading, cells, rows, unpanelled, excluded));
    }

    /** The document with {@code antibiogram} (or none). */
    static SummaryDocument withAntibiogram(SummaryDocument document, SummaryDocument.Antibiogram antibiogram) {
        return new SummaryDocument(
                document.title(),
                document.infoTitle(),
                document.subject(),
                document.generatedAt(),
                document.headingLines(),
                document.keyFigures(),
                document.afterKeyFigures(),
                document.notes(),
                document.page2(),
                document.parityOnly(),
                document.charts(),
                antibiogram);
    }

    // ---- helpers ----

    /** The document as U1 drew it: the same content without its charts. */
    static SummaryDocument withoutCharts(SummaryDocument document) {
        return new SummaryDocument(
                document.title(),
                document.infoTitle(),
                document.subject(),
                document.generatedAt(),
                document.headingLines(),
                document.keyFigures(),
                document.afterKeyFigures(),
                document.notes(),
                document.page2(),
                document.parityOnly(),
                List.of(),
                document.antibiogram());
    }

    /** Page 2's strings apart from the footer, the page number and the notes block. */
    private static List<Drawn> page2Tables(Layout layout, SummaryDocument document) {
        java.util.Set<String> notes = new java.util.HashSet<>(document.notes());
        notes.add(SummaryPdf.HOW_COUNTED);
        notes.add(SummaryPdf.FOOTER);
        notes.add(SummaryPdf.pageText(2, layout.pages()));
        return layout.texts().stream()
                .filter(drawn -> drawn.page() == 2 && !notes.contains(drawn.source()))
                .toList();
    }

    static SummaryDocument results(String name, DashboardSummaries.Summary figures) {
        return ResultsSummaryContent.of(name, figures, GENERATED, TODAY);
    }

    static byte[] write(SummaryDocument document) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        WRITER.write(document, out);
        return out.toByteArray();
    }

    /** One page's text, digits in their cells read without spurious spaces. */
    static String pageText(PDDocument document, int page) throws IOException {
        PDFTextStripper stripper = stripper();
        stripper.setStartPage(page);
        stripper.setEndPage(page);
        return stripper.getText(document);
    }

    /**
     * A text stripper that reads the glyphs drawn and ignores marked content, so no {@code /ActualText} replaces them
     * (PDFBox 3.0.8: {@code PDFTextStripper} sets its actual text in {@code beginMarkedContentSequence(COSName,
     * COSDictionary)} and clears it in {@code endMarkedContentSequence()}; both are skipped here). With the raised
     * spacing tolerance of {@link #stripper()}, so the gaps between digit cells are not read as spaces.
     */
    static final class GlyphsOnly extends PDFTextStripper {

        GlyphsOnly() {
            setSpacingTolerance(2f);
            setLineSeparator("\n");
        }

        @Override
        public void beginMarkedContentSequence(COSName tag, COSDictionary properties) {
            // Ignored: no actual text replaces the glyphs.
        }

        @Override
        public void endMarkedContentSequence() {
            // Ignored, as the beginning.
        }
    }

    /**
     * A figure's characters in order, exactly, with at most one extra space between two of them: the gaps between digit
     * cells can still read as a space with the raised tolerance (PDFBox 3.0.8 read "1 ,234,567" for "1,234,567" in the
     * weekly table, a narrow "1" centred in its cell), but no character may be missing, added or different.
     */
    static Pattern drawnGlyphs(String figure) {
        StringBuilder regex = new StringBuilder();
        figure.codePoints().forEach(codePoint -> {
            if (!regex.isEmpty()) {
                regex.append(" ?");
            }
            regex.append(Pattern.quote(Character.toString(codePoint)));
        });
        // Not part of a longer number: no digit, decimal point or thousands separator right before or after, so "0"
        // cannot match the ".0" of "25.0%" and "284" cannot match inside "1,284".
        return Pattern.compile("(?<![0-9.,])" + regex + "(?![0-9.,])");
    }

    /** How often {@code pattern} matches in {@code text}, without overlaps. */
    static long occurrences(String text, Pattern pattern) {
        return pattern.matcher(text).results().count();
    }

    static PDFTextStripper stripper() {
        PDFTextStripper stripper = new PDFTextStripper();
        stripper.setSpacingTolerance(2f);
        stripper.setLineSeparator("\n");
        return stripper;
    }

    /**
     * The fit checks of U1-11 over one layout, as a list of problems (empty when it fits), each with the string and its
     * measurements: both pages used and no other; every line's box inside the content box and inside its cell (full-width
     * lines' cells inside the content width); no two line boxes of a page overlapping (so no wrapped line runs into the
     * next row); figures on one line; headers on at most two lines.
     */
    static List<String> fitProblems(Layout layout, String what) {
        return fitProblems(layout, what, SummaryPdf.RESULTS_PAGES);
    }

    /** {@link #fitProblems(Layout, String)} for a document of {@code pages} pages: every page used and no other. */
    static List<String> fitProblems(Layout layout, String what, int pages) {
        List<String> problems = new ArrayList<>();
        Box content = SummaryPdfWriter.contentBox();
        Box fullWidth = new Box(
                SummaryPdfWriter.LEFT,
                SummaryPdfWriter.BOTTOM,
                SummaryPdfWriter.LEFT + SummaryPdfWriter.CONTENT_WIDTH,
                SummaryPdfWriter.TOP);
        List<Drawn> texts = layout.texts();
        java.util.Set<Integer> expected = new java.util.HashSet<>();
        for (int page = 1; page <= pages; page++) {
            expected.add(page);
        }
        if (!texts.stream()
                .map(Drawn::page)
                .collect(java.util.stream.Collectors.toSet())
                .equals(expected)) {
            problems.add(what + ": not exactly pages 1 to " + pages);
        }
        Function<Drawn, Box> box = drawn -> drawn.box(FONTS);
        for (Drawn drawn : texts) {
            String label = "page %d, [%s] of [%s] at %.1f pt, width %.2f pt"
                    .formatted(drawn.page(), drawn.text(), drawn.source(), drawn.size(), drawn.width());
            if (!content.contains(box.apply(drawn), TOLERANCE)) {
                problems.add("outside the content box: " + label + ", box " + box.apply(drawn));
            }
            if (!drawn.cell().contains(box.apply(drawn), TOLERANCE)) {
                problems.add("outside its cell: %s, room %.2f pt"
                        .formatted(label, drawn.cell().right() - drawn.cell().left()));
            }
            if (drawn.fullWidth() && !fullWidth.contains(drawn.cell(), TOLERANCE)) {
                problems.add("a full-width line wider than the content width: " + label);
            }
            if (drawn.digitCells() && drawn.line() != 0) {
                problems.add("a figure wrapped: " + label);
            }
        }
        for (int i = 0; i < texts.size(); i++) {
            for (int j = i + 1; j < texts.size(); j++) {
                Drawn one = texts.get(i);
                Drawn two = texts.get(j);
                if (one.page() == two.page() && box.apply(one).overlaps(box.apply(two), TOLERANCE)) {
                    problems.add("page %d: [%s] overlaps [%s]".formatted(one.page(), one.text(), two.text()));
                }
            }
        }
        for (SummaryPdfWriter.Header header : layout.headers()) {
            int lines = header.lines();
            if (lines < 1 || lines > SummaryPdfWriter.HEADER_LINES) {
                problems.add("a header on " + lines + " lines: [" + header.text() + "]");
            }
        }
        return problems;
    }

    /** The widest Serology document with the trend column's period line and reason added above its 53 rows. */
    static SummaryDocument fullestTrendColumn() {
        SummaryDocument document =
                results("Serology", SummaryFixtures.serology(TODAY.minusDays(365), TODAY, true, "READY"));
        SummaryDocument.TrendColumn trend = document.page2().trend();
        assertThat(trend.table().rows()).hasSize(53);
        SummaryDocument.TrendColumn fuller = new SummaryDocument.TrendColumn(
                trend.title(),
                List.of(
                        Text.words(SummaryTexts.positivityLine("Dengue IgM positivity", 1.0, 1.0, 1.0, 1_234_567)),
                        Text.words(SummaryTexts.NEEDS_WHOLE_WEEK)),
                trend.table());
        List<Text> under = new ArrayList<>(document.page2().under());
        under.add(Text.words(SummaryTexts.NO_DATA_NOTE));
        under.add(Text.words(SummaryTexts.dataStartsNote(TODAY.minusDays(300))));
        return new SummaryDocument(
                document.title(),
                document.infoTitle(),
                document.subject(),
                document.generatedAt(),
                document.headingLines(),
                document.keyFigures(),
                document.afterKeyFigures(),
                document.notes(),
                new SummaryDocument.Page2(document.page2().side(), fuller, null, under),
                document.parityOnly(),
                document.charts(),
                document.antibiogram());
    }

    /** Haem/Chem at its widest with the longest configured label on every KPI. */
    static SummaryDocument longestLabels() {
        DashboardSummaries.Summary figures = SummaryFixtures.haemChem(TODAY.minusDays(365), TODAY, true, "READY");
        List<DashboardSummaries.Kpi> kpis = new ArrayList<>();
        for (DashboardSummaries.Kpi kpi : figures.kpis()) {
            kpis.add(relabel(kpi, "90th percentile turnaround time"));
        }
        return results("Haematology/Chemistry", withKpis(figures, kpis));
    }

    /** The document with its page-2 side table retitled. */
    static SummaryDocument withSideTitle(SummaryDocument document, String title) {
        SummaryDocument.Page2 page2 = document.page2();
        SummaryDocument.Table side = page2.side();
        return new SummaryDocument(
                document.title(),
                document.infoTitle(),
                document.subject(),
                document.generatedAt(),
                document.headingLines(),
                document.keyFigures(),
                document.afterKeyFigures(),
                document.notes(),
                new SummaryDocument.Page2(
                        new SummaryDocument.Table(title, side.columns(), side.rows(), side.wrapBody()),
                        page2.trend(),
                        page2.below(),
                        page2.under()),
                document.parityOnly(),
                document.charts(),
                document.antibiogram());
    }

    static DashboardSummaries.Kpi relabel(DashboardSummaries.Kpi kpi, String label) {
        return new DashboardSummaries.Kpi(
                kpi.metric(),
                label,
                kpi.test(),
                kpi.compare(),
                kpi.ci(),
                kpi.dataFrom(),
                kpi.value(),
                kpi.previous(),
                kpi.qcState());
    }

    static DashboardSummaries.Summary withKpis(DashboardSummaries.Summary figures, List<DashboardSummaries.Kpi> kpis) {
        return new DashboardSummaries.Summary(
                figures.range(), figures.previousRange(), kpis, figures.volume(), figures.trend());
    }

    private static DashboardSummaries.Summary noRuns(DashboardSummaries.Summary figures) {
        List<DashboardSummaries.Kpi> kpis = new ArrayList<>();
        for (DashboardSummaries.Kpi kpi : figures.kpis()) {
            kpis.add(
                    kpi.metric().equals("qc.status")
                            ? new DashboardSummaries.Kpi(
                                    kpi.metric(),
                                    kpi.label(),
                                    null,
                                    false,
                                    false,
                                    null,
                                    SummaryFixtures.qc(0, 0, 0, 0, 0),
                                    null,
                                    "READY")
                            : kpi);
        }
        return withKpis(figures, kpis);
    }
}
