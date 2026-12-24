package gy.gov.moh.nphrl.labplatform.exports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryDocument.Cell;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryDocument.Run;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryDocument.Table;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryDocument.Text;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryPdfWriter.Drawn;
import java.io.InputStream;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Microbiology's PDF summary content (plan S3.10, U1-7 unit part, U1-14): the key-figure rows are the dashboard's tiles
 * (labels from constants, phenotype states "No isolates", "Too few isolates" from 0 screened with some not screened and
 * from 1 to 29 screened, a share at 30), the facility's own figures only, the cultures by month with part months and
 * their key line, the resistance table, the notes, and no D51 word anywhere. From S3b.13 U6c also the antibiogram pages
 * (rows 32, 34 and 35): their content as the dashboard shows it, the note's sentences equal to the shared cases, the
 * captions as runs, the key in the reference list's order, the Subject, and the D51 scans with their one exception.
 */
class CultureSummaryContentTest {

    private static final LocalDate FIRST = LocalDate.of(2026, 8, 24);
    private static final LocalDate LAST = LocalDate.of(2026, 11, 21);
    private static final Instant GENERATED = Instant.parse("2026-11-22T18:32:00Z");
    private static final CultureExportSummary.FacilityName FACILITY =
            new CultureExportSummary.FacilityName("GPH", "Demo Hospital B (made-up)");

    @Test
    void theKeyFiguresAreTheDashboardsTilesAtTheirWidest() {
        SummaryDocument document = document(SummaryFixtures.micro(FIRST, LAST, true), null);

        Table table = document.keyFigures();
        assertThat(table.columns())
                .extracting(SummaryDocument.Column::header)
                .containsExactly("Figure", "This period", "95% CI", "Counts", "Note");
        assertThat(table.columns())
                .extracting(SummaryDocument.Column::width)
                .containsExactly(130f, 80f, 82f, 120f, 98f);
        assertThat(column(table, 0))
                .containsExactly(
                        "Cultures received",
                        "Cultures positive",
                        "Blood cultures positive",
                        "Blood cultures possibly contaminated",
                        "ESBL among Enterobacterales",
                        "CRE among Enterobacterales",
                        "MRSA among Staphylococcus aureus");
        assertThat(column(table, 1))
                .containsExactly("1,234,567", "100.0%", "100.0%", "3.1%", "100.0%", "Too few isolates", "No isolates");
        String dash = NumberText.NO_VALUE;
        assertThat(column(table, 2))
                .containsExactly(
                        dash, "100.0% to 100.0%", "100.0% to 100.0%", "1.8% to 5.3%", "100.0% to 100.0%", dash, dash);
        assertThat(column(table, 3))
                .containsExactly(
                        "1,234,533 performed, 34 rejected",
                        "29 of 29 performed cultures",
                        "29 of 29 performed blood cultures",
                        "12 of 390 performed blood cultures",
                        "30 of 30 screened, 1,234,567 not screened",
                        "29 of 29 screened, 1,234,567 not screened",
                        dash);
        assertThat(column(table, 4))
                .containsExactly(
                        "",
                        "Low confidence: based on 29 cultures.",
                        "Low confidence: based on 29 blood cultures.",
                        "",
                        "",
                        "",
                        "");
        assertThat(row(table, "Blood cultures positive")
                        .get(4)
                        .texts()
                        .getFirst()
                        .tone())
                .isEqualTo(SummaryDocument.Tone.WARNING);
        assertThat(row(table, "Cultures positive").get(4).texts().getFirst().tone())
                .isEqualTo(SummaryDocument.Tone.WARNING);
    }

    /**
     * S3b.15 (U1b): {@link SummaryFixtures#micro}'s KPIs are {@code micro.json}'s, with the same metric, label and
     * specimen in the same order, so the fit and drawn-digits tests of {@code SummaryPdfWriterTest} cover every
     * Microbiology key-figure row the dashboard has. A later {@code micro.json} change fails here until the fixture
     * follows.
     */
    @Test
    void fixtureKpisMatchMicroJson() throws Exception {
        JsonNode file;
        try (InputStream in = getClass().getResourceAsStream("/config/departments/micro.json")) {
            assertThat(in).as("micro.json on the classpath").isNotNull();
            file = JsonMapper.builder().build().readTree(in);
        }
        List<String> configured = new ArrayList<>();
        for (JsonNode kpi : file.at("/dashboard/kpis")) {
            JsonNode specimen = kpi.get("specimen");
            configured.add(
                    kpi.get("metric").asString() + " | " + kpi.get("label").asString() + " | "
                            + (specimen == null || specimen.isNull() ? null : specimen.asString()));
        }
        assertThat(configured).as("the file's KPI row").hasSize(5);
        for (boolean widest : List.of(true, false)) {
            List<String> fixture = SummaryFixtures.micro(FIRST, LAST, widest).figures().kpis().stream()
                    .map(kpi -> kpi.metric() + " | " + kpi.label() + " | " + kpi.specimen())
                    .toList();
            assertThat(fixture).as("widest %s", widest).containsExactlyElementsOf(configured);
        }
    }

    @Test
    void phenotypeStatesFollowTheTiles() {
        List<AmrSummaries.Phenotype> shares = List.of(
                SummaryFixtures.phenotype("ESBL", 0, 0, 4, 0, 0, 0),
                SummaryFixtures.phenotype("CRE", 1, 1, 0, 0, 0, 0),
                SummaryFixtures.phenotype("MRSA", 11, 30, 0, 11 / 30.0, 0.2, 0.55));
        AmrSummaries.Summary figures = new AmrSummaries.Summary(List.of(
                new AmrSummaries.Kpi("amr.priority_resistance", "Priority resistance", null, null, null, shares)));
        SummaryDocument document = CultureSummaryContent.of(
                SummaryFixtures.microHeading(FIRST, LAST, null, GENERATED),
                figures,
                months(FIRST, LAST),
                antibiogram(),
                SummaryFixtures.referenceCodes());
        assertThat(column(document.keyFigures(), 1)).containsExactly("Too few isolates", "Too few isolates", "36.7%");
        assertThat(column(document.keyFigures(), 3))
                .containsExactly(
                        "None screened, 4 not screened",
                        "1 of 1 screened, 0 not screened",
                        "11 of 30 screened, 0 not screened");

        List<AmrSummaries.Phenotype> twentyNine = List.of(SummaryFixtures.phenotype("ESBL", 3, 29, 1, 0, 0, 0));
        SummaryDocument tooFew = CultureSummaryContent.of(
                SummaryFixtures.microHeading(FIRST, LAST, null, GENERATED),
                new AmrSummaries.Summary(List.of(new AmrSummaries.Kpi(
                        "amr.priority_resistance", "Priority resistance", null, null, null, twentyNine))),
                months(FIRST, LAST),
                antibiogram(),
                SummaryFixtures.referenceCodes());
        assertThat(column(tooFew.keyFigures(), 1)).containsExactly("Too few isolates");

        Table resistance = document.page2().below();
        assertThat(column(resistance, 0))
                .containsExactly(
                        "ESBL among Enterobacterales",
                        "CRE among Enterobacterales",
                        "MRSA among Staphylococcus aureus");
        assertThat(column(resistance, 1)).containsExactly("0", "1", "30");
        assertThat(column(resistance, 2)).containsExactly("0", "1", "11");
        assertThat(column(resistance, 3)).containsExactly("4", "0", "0");
        assertThat(column(resistance, 4)).containsExactly("Too few isolates", "Too few isolates", "36.7");
        assertThat(column(resistance, 5)).containsExactly(NumberText.NO_VALUE, NumberText.NO_VALUE, "20.0 to 55.0");
    }

    @Test
    void organismGroupsAreItalic() {
        Text label = Text.organismLabel("MRSA among Staphylococcus aureus");
        assertThat(label.runs()).containsExactly(new Run("MRSA among ", false), new Run("Staphylococcus aureus", true));
        assertThat(Text.organismLabel("Blood cultures possibly contaminated").runs())
                .containsExactly(new Run("Blood cultures possibly contaminated", false));
    }

    /** With a facility: its own figures only, its code in the titles, the facility population note. */
    @Test
    void aFacilitysSummaryNamesItAndHoldsOnlyItsFigures() {
        SummaryDocument document = document(SummaryFixtures.micro(FIRST, LAST, false), FACILITY);
        assertThat(document.title()).isEqualTo("Microbiology summary");
        assertThat(document.infoTitle()).isEqualTo("Microbiology summary, GPH, 24 Aug 2026 to 21 Nov 2026");
        assertThat(document.headingLines())
                .containsExactly(
                        "Period: 24 Aug" + NumberText.RANGE_DASH + "21 Nov 2026 (90 days, Guyana time)",
                        "Facility: GPH" + NumberText.RANGE_DASH + "Demo Hospital B (made-up)",
                        "Generated: 22 Nov 2026, 14:32 GYT");
        assertThat(document.keyFigures().rows()).hasSize(7);
        assertThat(document.page2().side().title()).isEqualTo("Cultures received by month, GPH");
        assertThat(document.page2().below().title()).isEqualTo("Priority resistance in the period, GPH");
        assertThat(document.notes().getFirst()).isEqualTo(CultureExportSummary.POPULATION_FACILITY + ".");
        // No all-facilities figure or title: only the resistance note says how the first isolate is counted nationally.
        List<String> notNotes = allTexts(document);
        notNotes.removeAll(document.notes());
        assertThat(notNotes).noneMatch(text -> text.contains("all facilities") || text.contains("All facilities"));

        SummaryDocument national = document(SummaryFixtures.micro(FIRST, LAST, false), null);
        assertThat(national.infoTitle()).isEqualTo("Microbiology summary, all facilities, 24 Aug 2026 to 21 Nov 2026");
        assertThat(national.headingLines()).contains("Facility: All facilities");
        assertThat(national.page2().side().title()).isEqualTo("Cultures received by month, all facilities");
        assertThat(national.notes())
                .containsExactly(
                        CultureExportSummary.POPULATION_ALL + ".",
                        "Resistance figures count each patient's first isolate of each organism in the period once,"
                                + " across all facilities, as on the dashboard; it counts at the facility and in the"
                                + " month of its own sample.",
                        CultureExportSummary.MINIMUM,
                        "95% CI: the 95% confidence interval (Wilson score). Below 30 performed cultures (blood"
                                + " cultures for the blood figures) a figure is marked low confidence.",
                        "A month at either end of the period may be a part month; its days are given in the table.",
                        "The dashboard shows these figures as tiles; the tables and charts here give the same figures"
                                + " by month and by phenotype.",
                        "These are the dashboard's figures for the same period, read at the time shown above. This"
                                + " file holds no patient-level data.");
        // S3b.13 U6c: Microbiology's own Subject, with the antibiogram and no page count.
        assertThat(national.subject())
                .isEqualTo(SummaryPdf.MICRO_SUBJECT)
                .isEqualTo("Key figures, two charts, the tables behind them and the antibiogram from the NPHRL Lab"
                        + " Data Platform dashboard. Synthetic data, not for clinical use.");
    }

    @Test
    void theCulturesByMonthMarkPartMonthsWithTheirKeyLine() {
        SummaryDocument document = document(SummaryFixtures.micro(FIRST, LAST, false), null);
        Table cultures = document.page2().side();
        assertThat(cultures.columns())
                .extracting(SummaryDocument.Column::header)
                .containsExactly("Month", "Days", "Cultures received");
        assertThat(column(cultures, 0)).containsExactly("Aug 2026", "Sep 2026", "Oct 2026", "Nov 2026");
        assertThat(column(cultures, 1)).containsExactly("8/31", "", "", "21/30");
        assertThat(column(cultures, 2)).containsExactly("40", "40", "40", "40");
        assertThat(document.page2().under()).extracting(Text::full).containsExactly(SummaryTexts.MICRO_KEY_LINE);

        SummaryDocument whole =
                document(SummaryFixtures.micro(LocalDate.of(2026, 9, 1), LocalDate.of(2026, 10, 31), false), null);
        assertThat(column(whole.page2().side(), 1)).containsExactly("", "");
        assertThat(whole.page2().under()).isEmpty();
    }

    /**
     * D51: neither shared list nor the export-only list matches any text of the summary. One stated exception (plan
     * S3b.13, D51 scans): the antibiotic reference names in the antibiogram key's name cells. The drawn strings are read
     * through {@link D51Lists#outsideAgentNames}, which leaves out only a string of the key-name painter whose text is
     * exactly a reference name (read from {@code antibiotics.json}, never from the document); the pre-layout texts leave
     * out the key entries' name field only, and only when it is exactly a reference name. Over the plain and widest
     * documents and the fullest antibiogram with {@code excludedNonUrine} 1 and 2.
     */
    @Test
    void noTextNamesAMedicine() {
        List<Pattern> patterns = List.of(
                D51Lists.pattern(D51Lists.BANNED_WORDS),
                D51Lists.pattern(D51Lists.TREATMENT_WORDS),
                D51Lists.EXPORT_ONLY);
        List<String> names = SummaryFixtures.referenceNames();
        List<SummaryDocument> documents = new ArrayList<>();
        for (CultureExportSummary.FacilityName facility : java.util.Arrays.asList(null, FACILITY)) {
            for (boolean widest : List.of(true, false)) {
                documents.add(document(SummaryFixtures.micro(FIRST, LAST, widest), facility));
            }
            for (long excluded : List.of(1L, 2L)) {
                SummaryFixtures.Micro micro = SummaryFixtures.micro(FIRST, LAST, true);
                documents.add(CultureSummaryContent.of(
                        SummaryFixtures.microHeading(FIRST, LAST, facility, GENERATED),
                        micro.figures(),
                        micro.months(),
                        SummaryFixtures.amrAntibiogram(
                                SummaryFixtures.Rows.EVERY_ORGANISM,
                                SummaryFixtures.Cells.EVERY_STATE,
                                1_284,
                                excluded),
                        SummaryFixtures.referenceCodes()));
            }
        }
        int keyNamesLeftOut = 0;
        for (SummaryDocument document : documents) {
            List<String> texts = allTexts(document);
            List<Drawn> drawn = SummaryPdfWriterTest.WRITER.layout(document).texts();
            List<String> outside = D51Lists.outsideAgentNames(drawn, names);
            keyNamesLeftOut += drawn.size() - outside.size();
            texts.addAll(outside);
            for (String text : texts) {
                for (Pattern pattern : patterns) {
                    assertThat(pattern.matcher(text).find())
                            .as("%s in [%s]", pattern, text)
                            .isFalse();
                }
            }
        }
        // Exactly the key names were left out: one per key entry of every document, nothing else.
        assertThat(keyNamesLeftOut)
                .isEqualTo(documents.stream()
                        .mapToInt(document -> document.antibiogram().key().size())
                        .sum());
    }

    /** Plan S3b.13 (U6c, row 35): every fixed text of the summary, drawn or not, names no medicine and gives no advice. */
    @Test
    void fixedTextsNameNoMedicine() {
        List<Pattern> patterns = List.of(
                D51Lists.pattern(D51Lists.BANNED_WORDS),
                D51Lists.pattern(D51Lists.TREATMENT_WORDS),
                D51Lists.EXPORT_ONLY);
        assertThat(SummaryPdf.fixedTexts())
                .contains(
                        SummaryPdf.MICRO_SUBJECT,
                        AntibiogramCells.HEADING,
                        AntibiogramCells.CONTINUED,
                        AntibiogramCells.DESCRIPTION,
                        AntibiogramCells.ILLUSTRATIVE_PANEL_LINE,
                        AntibiogramCells.NOTE);
        for (String text : SummaryPdf.fixedTexts()) {
            for (Pattern pattern : patterns) {
                assertThat(pattern.matcher(text).find())
                        .as("%s in [%s]", pattern, text)
                        .isFalse();
            }
        }
    }

    // ---- S3b.13 U6c: the antibiogram pages ----

    /**
     * The antibiogram's content for the period and facility, as the dashboard shows it: the period and facility lines,
     * the description, the illustrative line and the sources line, the tables in panel order with the form's organism
     * order, the captions as the label's runs (Enterobacterales upright, the Enterococcus caption with " and " upright,
     * the Acinetobacter caption with " complex" upright), code over AWaRe word in the headers, the cells' texts, the
     * combined key in the reference list's order with "(urine isolates)" after NIT, NOR and FOS, and the note.
     */
    @Test
    void theAntibiogramIsTheDashboardsForThePeriodAndFacility() {
        SummaryDocument document = document(SummaryFixtures.micro(FIRST, LAST, true), FACILITY);
        SummaryDocument.Antibiogram antibiogram = document.antibiogram();
        assertThat(antibiogram.headingLines())
                .containsExactly(
                        "Period: 24 Aug" + NumberText.RANGE_DASH + "21 Nov 2026 (90 days, Guyana time)",
                        "Facility: GPH" + NumberText.RANGE_DASH + "Demo Hospital B (made-up)");
        assertThat(antibiogram.intro())
                .extracting(Text::full)
                .containsExactly(
                        AntibiogramCells.DESCRIPTION,
                        AntibiogramCells.ILLUSTRATIVE_PANEL_LINE,
                        "Results as recorded, CLSI M100, 36th edition. AWaRe: the WHO grouping of antibiotics into"
                                + " Access, Watch and Reserve (WHO AWaRe classification, 2025), shown as a label.");
        assertThat(antibiogram.empty()).isNull();
        assertThat(antibiogram.tables()).hasSize(5);
        assertThat(antibiogram.tables().get(0).caption()).containsExactly(new Run("Enterobacterales", false));
        assertThat(antibiogram.tables().get(2).caption())
                .containsExactly(new Run("Acinetobacter baumannii", true), new Run(" complex", false));
        assertThat(antibiogram.tables().get(4).caption())
                .containsExactly(
                        new Run("Enterococcus faecalis", true), new Run(" and ", false), new Run("E. faecium", true));
        SummaryDocument.AntibiogramTable enterobacterales = antibiogram.tables().getFirst();
        assertThat(enterobacterales.antibiotics())
                .extracting(SummaryDocument.AntibioticColumn::code)
                .containsExactly("AMP", "CXM", "CAZ", "IPM", "GEN", "AMK", "CIP", "NOR", "SXT", "NIT", "FOS");
        assertThat(enterobacterales.antibiotics().getFirst().aware()).isEqualTo("Access");
        assertThat(enterobacterales.rows()).hasSize(10);
        assertThat(enterobacterales.rows().get(3).name())
                .containsExactly(new Run("Enterobacter cloacae", true), new Run(" complex", false));
        assertThat(enterobacterales.rows().getFirst().firstIsolates()).isEqualTo("9,999");
        assertThat(enterobacterales.rows().getFirst().cells().getFirst().lines())
                .containsExactly("100.0%", "9,999");
        // The key: every antibiotic of a table once, in the reference list's order (not the panels' order).
        assertThat(antibiogram.key())
                .extracting(SummaryDocument.KeyEntry::code)
                .containsExactlyElementsOf(SummaryFixtures.referenceCodes());
        assertThat(antibiogram.key())
                .extracting(SummaryDocument.KeyEntry::name)
                .containsExactlyElementsOf(SummaryFixtures.referenceNames());
        assertThat(antibiogram.key().stream().filter(SummaryDocument.KeyEntry::urineOnly))
                .extracting(SummaryDocument.KeyEntry::code)
                .containsExactly("NOR", "NIT", "FOS");
        assertThat(antibiogram.note().full())
                .isEqualTo(AntibiogramCells.NOTE + " 1,284 first isolates of organisms without a panel (for example"
                        + " streptococci and yeasts) are not listed. 2 results for NIT, NOR or FOS on isolates other"
                        + " than urine are not counted.");
        // All cells "100.0%": no short-range line.
        assertThat(antibiogram.shortRange()).isNull();
    }

    /** Row 34: the note's conditional sentences on the PDF equal the shared cases (pinned against the dashboard). */
    @Test
    void theNotesSentencesEqualTheSharedCases() {
        int ran = 0;
        for (JsonNode entry : SummaryCases.cases("antibiogram")) {
            JsonNode input = entry.get("input");
            if (!"noteSentences".equals(SummaryCases.text(input, "fn"))) {
                continue;
            }
            long unpanelled = SummaryCases.lng(input, "unpanelledFirstIsolates");
            long excluded = SummaryCases.lng(input, "excludedNonUrine");
            SummaryFixtures.Micro micro = SummaryFixtures.micro(FIRST, LAST, false);
            SummaryDocument document = CultureSummaryContent.of(
                    SummaryFixtures.microHeading(FIRST, LAST, null, GENERATED),
                    micro.figures(),
                    micro.months(),
                    SummaryFixtures.amrAntibiogram(
                            SummaryFixtures.Rows.FIRST_OF_EACH,
                            SummaryFixtures.Cells.EVERY_STATE,
                            unpanelled,
                            excluded),
                    SummaryFixtures.referenceCodes());
            List<String> sentences = new ArrayList<>();
            sentences.add(AntibiogramCells.NOTE);
            sentences.addAll(SummaryCases.texts(entry.get("expected").get("sentences")));
            assertThat(document.antibiogram().note().full())
                    .as(SummaryCases.id(entry))
                    .isEqualTo(String.join(" ", sentences));
            ran++;
        }
        assertThat(ran).isEqualTo(7);
    }

    /**
     * A cell under the minimum: "Too few" over the number tested, never S, I or R; the short-range line when most cells
     * on the panel are under the minimum (cells not on the panel left out of both counts); "No results" and the dash.
     */
    @Test
    void cellsUnderTheMinimumAndTheShortRangeLine() {
        SummaryDocument document = document(SummaryFixtures.micro(FIRST, LAST, false), null);
        SummaryDocument.Antibiogram antibiogram = document.antibiogram();
        List<AntibiogramCells.CellText> cells = antibiogram.tables().stream()
                .flatMap(table -> table.rows().stream())
                .flatMap(row -> row.cells().stream())
                .toList();
        assertThat(cells)
                .extracting(AntibiogramCells.CellText::lines)
                .contains(List.of("Too few", "29"), List.of("No results"), List.of(NumberText.NO_VALUE))
                .allMatch(lines -> !lines.contains("17") && !lines.contains("5") && !lines.contains("7"));
        // Every-state cells: of the cells on the panel with something tested, half are under 30 or fewer: the line
        // follows the shared rule exactly.
        assertThat(
                        antibiogram.shortRange() == null
                                ? null
                                : antibiogram.shortRange().full())
                .isEqualTo(AntibiogramCells.shortRangeLine(
                        SummaryFixtures.micro(FIRST, LAST, false).antibiogram(),
                        NumberText.inclusiveDays(FIRST, LAST)));
    }

    /**
     * No organism in any panel: one text (the empty sentence and the note's conditional sentences, as on screen), no
     * table, key, short-range line or note; a panel without organisms keeps its caption, header and key with its empty
     * sentence; a panel of 14 antibiotics is split 11 + 3 with its captions.
     */
    @Test
    void theEmptyStatesAndTheSplit() {
        SummaryFixtures.Micro micro = SummaryFixtures.micro(FIRST, LAST, false);
        AmrSummaries.Antibiogram full = micro.antibiogram();
        List<AmrSummaries.AntibiogramPanel> noRows = full.panels().stream()
                .map(panel -> new AmrSummaries.AntibiogramPanel(
                        panel.group(), panel.label(), panel.labelParts(), panel.antibiotics(), List.of()))
                .toList();
        AmrSummaries.Antibiogram none = new AmrSummaries.Antibiogram(
                full.minimumTested(), full.breakpoints(), full.awareEdition(), true, 1, 0, noRows);
        SummaryDocument.Antibiogram empty = CultureSummaryContent.of(
                        SummaryFixtures.microHeading(FIRST, LAST, FACILITY, GENERATED),
                        micro.figures(),
                        micro.months(),
                        none,
                        SummaryFixtures.referenceCodes())
                .antibiogram();
        assertThat(empty.tables()).isEmpty();
        assertThat(empty.key()).isEmpty();
        assertThat(empty.note()).isNull();
        assertThat(empty.shortRange()).isNull();
        assertThat(empty.empty().full())
                .isEqualTo("No first isolates of organisms with an antibiotic panel in 24 Aug" + NumberText.RANGE_DASH
                        + "21 Nov 2026. Choose another time range or facility. 1 first isolate of an organism without"
                        + " a panel (for example streptococci and yeasts) is not listed.");

        List<AmrSummaries.AntibiogramPanel> oneEmpty = new ArrayList<>(full.panels());
        oneEmpty.set(1, noRows.get(1));
        SummaryDocument.Antibiogram partly = CultureSummaryContent.of(
                        SummaryFixtures.microHeading(FIRST, LAST, null, GENERATED),
                        micro.figures(),
                        micro.months(),
                        new AmrSummaries.Antibiogram(
                                full.minimumTested(), full.breakpoints(), full.awareEdition(), true, 0, 0, oneEmpty),
                        SummaryFixtures.referenceCodes())
                .antibiogram();
        SummaryDocument.AntibiogramTable pseudomonas = partly.tables().get(1);
        assertThat(pseudomonas.rows()).isEmpty();
        assertThat(pseudomonas.antibiotics())
                .extracting(SummaryDocument.AntibioticColumn::code)
                .containsExactly("TZP", "CAZ", "IPM", "CIP");
        assertThat(pseudomonas.empty().runs())
                .containsExactly(
                        new Run("No first isolates of ", false),
                        new Run("Pseudomonas aeruginosa", true),
                        new Run(" in 24 Aug" + NumberText.RANGE_DASH + "21 Nov 2026.", false));
        assertThat(partly.key()).extracting(SummaryDocument.KeyEntry::code).contains("TZP");

        AmrSummaries.AntibiogramPanel enterobacterales = full.panels().getFirst();
        List<AmrSummaries.AntibiogramAntibiotic> fourteen = new ArrayList<>(enterobacterales.antibiotics());
        for (String code : List.of("OXA", "ERY", "VAN")) {
            fourteen.add(new AmrSummaries.AntibiogramAntibiotic(code, code + " name", "WATCH", false));
        }
        AmrSummaries.AntibiogramPanel wide = new AmrSummaries.AntibiogramPanel(
                enterobacterales.group(),
                enterobacterales.label(),
                enterobacterales.labelParts(),
                fourteen,
                enterobacterales.organisms());
        SummaryDocument.Antibiogram split = CultureSummaryContent.of(
                        SummaryFixtures.microHeading(FIRST, LAST, null, GENERATED),
                        micro.figures(),
                        micro.months(),
                        new AmrSummaries.Antibiogram(
                                full.minimumTested(),
                                full.breakpoints(),
                                full.awareEdition(),
                                true,
                                0,
                                0,
                                List.of(wide)),
                        SummaryFixtures.referenceCodes())
                .antibiogram();
        assertThat(split.tables()).hasSize(2);
        assertThat(split.tables().get(0).caption())
                .containsExactly(new Run("Enterobacterales", false), new Run(", antibiotics 1 to 11 of 14", false));
        assertThat(split.tables().get(1).caption())
                .containsExactly(new Run("Enterobacterales", false), new Run(", antibiotics 12 to 14 of 14", false));
        assertThat(split.tables().get(1).antibiotics())
                .extracting(SummaryDocument.AntibioticColumn::code)
                .containsExactly("OXA", "ERY", "VAN");
        // A cell the answer does not give reads "No results", as on screen.
        assertThat(split.tables().get(1).rows().getFirst().cells())
                .extracting(AntibiogramCells.CellText::lines)
                .containsOnly(List.of(AntibiogramCells.NO_RESULTS));
        // The key keeps the reference list's order whatever the panel's.
        assertThat(split.key())
                .extracting(SummaryDocument.KeyEntry::code)
                .containsExactly(
                        "AMP", "OXA", "CXM", "CAZ", "IPM", "GEN", "AMK", "CIP", "NOR", "SXT", "NIT", "FOS", "ERY",
                        "VAN");
    }

    // ---- helpers ----

    private static SummaryDocument document(SummaryFixtures.Micro micro, CultureExportSummary.FacilityName facility) {
        return CultureSummaryContent.of(
                SummaryFixtures.microHeading(FIRST, LAST, facility, GENERATED),
                micro.figures(),
                micro.months(),
                micro.antibiogram(),
                SummaryFixtures.referenceCodes());
    }

    private static AmrSummaries.Antibiogram antibiogram() {
        return SummaryFixtures.micro(FIRST, LAST, false).antibiogram();
    }

    private static List<AmrSummaries.Month> months(LocalDate first, LocalDate last) {
        return SummaryFixtures.micro(first, last, false).months();
    }

    /** The one row whose first cell reads {@code label}. */
    private static List<Cell> row(Table table, String label) {
        List<List<Cell>> rows = table.rows().stream()
                .filter(row -> row.getFirst().texts().stream()
                        .map(Text::full)
                        .collect(java.util.stream.Collectors.joining(" / "))
                        .equals(label))
                .toList();
        assertThat(rows).as(label).hasSize(1);
        return rows.getFirst();
    }

    /** One column's cell texts, the texts of a cell joined by " / " (empty for an empty cell). */
    static List<String> column(Table table, int index) {
        List<String> texts = new ArrayList<>();
        for (List<Cell> row : table.rows()) {
            List<String> parts = row.get(index).texts().stream().map(Text::full).toList();
            texts.add(String.join(" / ", parts));
        }
        return texts;
    }

    /**
     * Every text of a document, before layout; for the antibiogram every text but the key entries' names, which are
     * left out by their field and only when exactly a reference name (D51's one exception; plan S3b.13).
     */
    static List<String> allTexts(SummaryDocument document) {
        List<String> texts = new ArrayList<>(List.of(document.title(), document.infoTitle(), document.subject()));
        texts.addAll(document.headingLines());
        texts.addAll(document.notes());
        document.afterKeyFigures().forEach(text -> texts.add(text.full()));
        document.page2().under().forEach(text -> texts.add(text.full()));
        List<Table> tables =
                new ArrayList<>(List.of(document.keyFigures(), document.page2().side()));
        if (document.page2().below() != null) {
            tables.add(document.page2().below());
        }
        if (document.page2().trend() != null) {
            texts.add(document.page2().trend().title());
            document.page2().trend().lines().forEach(text -> texts.add(text.full()));
            if (document.page2().trend().table() != null) {
                tables.add(document.page2().trend().table());
            }
        }
        // The charts (U2): titles, periods, notes and every text of what they draw.
        for (ChartLayout.Chart chart : document.charts()) {
            texts.add(chart.title());
            texts.add(chart.period());
            texts.addAll(chart.notes());
            switch (chart.spec()) {
                case ChartLayout.Line line -> {
                    texts.add(line.xTitle());
                    texts.add(line.yTitle());
                    line.series().forEach(series -> texts.add(series.name()));
                }
                case ChartLayout.Bars bars -> {
                    texts.add(bars.xTitle());
                    texts.add(bars.yTitle());
                    bars.series().forEach(series -> texts.add(series.name()));
                    for (ChartLayout.Bar bar : bars.bars()) {
                        texts.add(bar.category());
                        if (bar.label() != null) {
                            texts.add(bar.label());
                        }
                    }
                }
                case ChartLayout.TextOnly text -> texts.addAll(text.lines());
            }
        }
        if (document.antibiogram() != null) {
            texts.addAll(antibiogramTexts(document.antibiogram(), SummaryFixtures.referenceNames()));
        }
        for (Table table : tables) {
            if (table.title() != null) {
                texts.add(table.title());
            }
            table.columns().forEach(column -> texts.add(column.header()));
            for (int index = 0; index < table.columns().size(); index++) {
                texts.addAll(column(table, index));
            }
        }
        return texts;
    }

    /** The antibiogram's pre-layout texts; a key entry's name only when it is not exactly one of {@code names}. */
    static List<String> antibiogramTexts(SummaryDocument.Antibiogram antibiogram, List<String> names) {
        List<String> texts = new ArrayList<>(antibiogram.headingLines());
        antibiogram.intro().forEach(text -> texts.add(text.full()));
        if (antibiogram.shortRange() != null) {
            texts.add(antibiogram.shortRange().full());
        }
        if (antibiogram.empty() != null) {
            texts.add(antibiogram.empty().full());
        }
        if (antibiogram.note() != null) {
            texts.add(antibiogram.note().full());
        }
        for (SummaryDocument.AntibiogramTable table : antibiogram.tables()) {
            table.caption().forEach(run -> texts.add(run.text()));
            if (table.empty() != null) {
                texts.add(table.empty().full());
            }
            for (SummaryDocument.AntibioticColumn column : table.antibiotics()) {
                texts.add(column.code());
                texts.add(column.aware());
            }
            for (SummaryDocument.OrganismRow row : table.rows()) {
                row.name().forEach(run -> texts.add(run.text()));
                texts.add(row.firstIsolates());
                row.cells().forEach(cell -> texts.addAll(cell.lines()));
            }
        }
        for (SummaryDocument.KeyEntry entry : antibiogram.key()) {
            texts.add(entry.code());
            texts.add(entry.aware());
            if (!names.contains(entry.name())) {
                texts.add(entry.name());
            }
        }
        return texts;
    }
}
