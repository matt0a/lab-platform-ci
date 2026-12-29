package gy.gov.moh.nphrl.labplatform.exports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The antibiogram's texts for the Microbiology PDF's page 3 (plan S3b.13, U6a, acceptance row 34): every
 * {@code antibiogram} case of the shared case file, which {@code pdfParity.test.tsx} checks against the dashboard's
 * {@code antibiogramView.ts} (the reference), gives the same text here; the conditional sentences and fixed texts as
 * literals; a cell under the minimum prints "Too few" and the number tested only (U3's review: never S, I or R); and
 * no text names a medicine or advises (D51).
 */
class AntibiogramCellsTest {

    @Test
    void everyAntibiogramCaseGivesTheDashboardsText() {
        List<JsonNode> cases = SummaryCases.cases("antibiogram");
        SoftAssertions softly = new SoftAssertions();
        int ran = 0;
        for (JsonNode entry : cases) {
            String id = SummaryCases.id(entry);
            JsonNode input = entry.get("input");
            JsonNode expected = entry.get("expected");
            String fn = SummaryCases.text(input, "fn");
            SummaryCases.assertFields(
                    expected,
                    java.util.Objects.requireNonNull(SummaryCases.ANTIBIOGRAM_FIELDS.get(fn), id + ": fn " + fn),
                    id + ": expected");
            switch (fn) {
                case "cellText" -> {
                    AntibiogramCells.CellText text =
                            AntibiogramCells.cell(SummaryCases.antibiogramCell(input.get("cell")));
                    softly.assertThat(text.lines())
                            .as("case %s lines", id)
                            .isEqualTo(SummaryCases.texts(expected.get("lines")));
                    softly.assertThat(text.muted())
                            .as("case %s muted", id)
                            .isEqualTo(SummaryCases.bool(expected, "muted"));
                }
                case "noteSentences" ->
                    softly.assertThat(AntibiogramCells.noteSentences(
                                    SummaryCases.lng(input, "unpanelledFirstIsolates"),
                                    SummaryCases.lng(input, "excludedNonUrine")))
                            .as("case %s", id)
                            .isEqualTo(SummaryCases.texts(expected.get("sentences")));
                case "shortRangeLine" -> {
                    List<AmrSummaries.AntibiogramCell> cells = new ArrayList<>();
                    input.get("cells").forEach(cell -> cells.add(SummaryCases.antibiogramCell(cell)));
                    softly.assertThat(AntibiogramCells.shortRangeLine(oneRow(cells), SummaryCases.lng(input, "days")))
                            .as("case %s", id)
                            .isEqualTo(SummaryCases.text(expected, "text"));
                }
                case "captionSuffixes" ->
                    softly.assertThat(AntibiogramCells.captionSuffixes(
                                    SummaryCases.lng(input, "antibiotics").intValue()))
                            .as("case %s", id)
                            .isEqualTo(SummaryCases.texts(expected.get("suffixes")));
                case "sourcesLine" ->
                    softly.assertThat(AntibiogramCells.sourcesLine(
                                    SummaryCases.text(input, "breakpoints"), SummaryCases.text(input, "awareEdition")))
                            .as("case %s", id)
                            .isEqualTo(SummaryCases.text(expected, "text"));
                case "emptyText" -> {
                    JsonNode range = input.get("range");
                    softly.assertThat(AntibiogramCells.emptyText(
                                    SummaryCases.date(range, "firstDay"),
                                    SummaryCases.date(range, "lastDay"),
                                    SummaryCases.text(input, "facility") != null))
                            .as("case %s", id)
                            .isEqualTo(SummaryCases.text(expected, "text"));
                }
                case "groupEmptyText" -> {
                    JsonNode range = input.get("range");
                    List<AmrSummaries.AntibiogramLabelPart> parts = new ArrayList<>();
                    input.get("labelParts")
                            .forEach(part -> parts.add(new AmrSummaries.AntibiogramLabelPart(
                                    SummaryCases.text(part, "text"), SummaryCases.bool(part, "italic"))));
                    List<SummaryDocument.Run> runs = new ArrayList<>();
                    expected.get("runs")
                            .forEach(run -> runs.add(new SummaryDocument.Run(
                                    SummaryCases.text(run, "text"), SummaryCases.bool(run, "italic"))));
                    softly.assertThat(AntibiogramCells.groupEmptyText(
                                    parts, SummaryCases.date(range, "firstDay"), SummaryCases.date(range, "lastDay")))
                            .as("case %s", id)
                            .isEqualTo(runs);
                }
                case "organismRuns" ->
                    softly.assertThat(AntibiogramCells.organismRuns(SummaryCases.text(input, "name")))
                            .as("case %s", id)
                            .isEqualTo(runs(expected.get("runs")));
                case "fixedText" ->
                    softly.assertThat(fixedText(SummaryCases.text(input, "name")))
                            .as("case %s", id)
                            .isEqualTo(SummaryCases.text(expected, "text"));
                case "awareWord" ->
                    softly.assertThat(awareWordOrNull(SummaryCases.text(input, "group")))
                            .as("case %s", id)
                            .isEqualTo(SummaryCases.text(expected, "text"));
                case "note" ->
                    softly.assertThat(AntibiogramCells.note(
                                    SummaryCases.lng(input, "unpanelledFirstIsolates"),
                                    SummaryCases.lng(input, "excludedNonUrine")))
                            .as("case %s", id)
                            .isEqualTo(SummaryCases.text(expected, "text"));
                default -> throw new IllegalStateException(id + ": an antibiogram text the cases do not use: " + fn);
            }
            ran++;
        }
        softly.assertAll();
        // Guard: every case of the kind ran, and the file holds the planned number of them.
        assertThat(ran).as("antibiogram cases run").isEqualTo(cases.size());
        assertThat(cases).hasSize(SummaryCases.PLANNED_COUNTS.get("antibiogram"));
    }

    /**
     * Every text function is reached by the case file, every cell state and both tones, and each sentence of the note
     * in its singular and plural forms.
     */
    @Test
    void theCasesReachEveryTextAndState() {
        List<JsonNode> cases = SummaryCases.cases("antibiogram");
        assertThat(cases.stream()
                        .map(entry -> SummaryCases.text(entry.get("input"), "fn"))
                        .distinct())
                .containsExactlyInAnyOrderElementsOf(SummaryCases.ANTIBIOGRAM_FIELDS.keySet());
        assertThat(cases.stream()
                        .filter(entry -> "cellText".equals(SummaryCases.text(entry.get("input"), "fn")))
                        .map(entry -> SummaryCases.text(entry.get("input").get("cell"), "state"))
                        .distinct())
                .containsExactlyInAnyOrder("PERCENT", "TOO_FEW_ISOLATES", "NO_RESULTS", "NOT_ON_PANEL");
        // The tested counts the plan names: 0, 1, 29, 30 and 9,999.
        assertThat(cases.stream()
                        .filter(entry -> "cellText".equals(SummaryCases.text(entry.get("input"), "fn")))
                        .map(entry -> SummaryCases.lng(entry.get("input").get("cell"), "tested")))
                .contains(0L, 1L, 29L, 30L, 9_999L);
        // excludedNonUrine 0, 1 and 2, and unpanelledFirstIsolates above 0.
        List<JsonNode> notes = cases.stream()
                .filter(entry -> "noteSentences".equals(SummaryCases.text(entry.get("input"), "fn")))
                .toList();
        assertThat(notes.stream().map(entry -> SummaryCases.lng(entry.get("input"), "excludedNonUrine")))
                .contains(0L, 1L, 2L);
        assertThat(notes.stream().map(entry -> SummaryCases.lng(entry.get("input"), "unpanelledFirstIsolates")))
                .anyMatch(count -> count > 0);
    }

    /**
     * U3's review, settled by the main session: below the minimum the page prints "Too few" and the number tested,
     * never a share and never the S, I or R counts the record keeps, for every count from 1 to 29.
     */
    @Test
    void aCellUnderTheMinimumPrintsTooFewAndTheNumberTestedOnly() {
        for (long tested = 1; tested < AmrSummaries.MIN_ISOLATES; tested++) {
            long susceptible = tested / 2;
            long intermediate = tested > 2 ? 1 : 0;
            long resistant = tested - susceptible - intermediate;
            AntibiogramCells.CellText text = AntibiogramCells.cell(new AmrSummaries.AntibiogramCell(
                    "CIP", "TOO_FEW_ISOLATES", tested, susceptible, intermediate, resistant, null));
            assertThat(text.lines()).containsExactly("Too few", NumberText.count(tested));
            assertThat(text.muted()).isTrue();
            assertThat(String.join(" ", text.lines())).doesNotContain("%").doesNotContainPattern("\\b[SIR]\\b");
        }
    }

    /**
     * Privacy review of U6: the page itself refuses a percentage under the minimum (29 tested refused, 30 printed) or
     * without a share, with a fixed message, whatever the figures upstream say.
     */
    @Test
    void aPercentageUnderTheMinimumIsRefusedByThePageItself() {
        assertThatThrownBy(() -> AntibiogramCells.cell(
                        new AmrSummaries.AntibiogramCell("CIP", "PERCENT", 29, 20, 4, 5, 20 / 29.0)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(AntibiogramCells.SHARE_UNDER_THE_MINIMUM)
                .message()
                .doesNotContain("29")
                .doesNotContain("20");
        assertThat(AntibiogramCells.cell(new AmrSummaries.AntibiogramCell("CIP", "PERCENT", 30, 20, 4, 6, 20 / 30.0))
                        .lines())
                .containsExactly("66.7%", "30");
        // A PERCENT cell without a share: the record already refuses it (a share exactly in a PERCENT cell), so it can
        // never reach the page; the page would refuse it too (cell() checks the share before formatting it).
        assertThatThrownBy(() ->
                        AntibiogramCells.cell(new AmrSummaries.AntibiogramCell("CIP", "PERCENT", 30, 20, 4, 6, null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** The cell texts as literals (the plan's "86.2%" over "146"; "Too few" over "12"; "No results"; the dash). */
    @Test
    void theCellTextsAsLiterals() {
        assertThat(AntibiogramCells.cell(
                                new AmrSummaries.AntibiogramCell("CIP", "PERCENT", 146, 126, 5, 15, 126 / 146.0))
                        .lines())
                .containsExactly("86.3%", "146");
        assertThat(AntibiogramCells.cell(new AmrSummaries.AntibiogramCell("CIP", "TOO_FEW_ISOLATES", 12, 9, 1, 2, null))
                        .lines())
                .containsExactly("Too few", "12");
        assertThat(AntibiogramCells.cell(new AmrSummaries.AntibiogramCell("CIP", "NO_RESULTS", 0, 0, 0, 0, null))
                        .lines())
                .containsExactly("No results");
        assertThat(AntibiogramCells.cell(new AmrSummaries.AntibiogramCell("AMP", "NOT_ON_PANEL", 2, 1, 0, 1, null))
                        .lines())
                .containsExactly("–");
        assertThatThrownBy(() -> AntibiogramCells.cell(
                        new AmrSummaries.AntibiogramCell("CIP", "SOMETHING_ELSE", 1, 1, 0, 0, null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** The note's conditional sentences as literals (row 26's wording on screen; the singular of U5b). */
    @Test
    void theNotesConditionalSentencesAsLiterals() {
        assertThat(AntibiogramCells.noteSentences(0, 0)).isEmpty();
        assertThat(AntibiogramCells.noteSentences(3, 0))
                .containsExactly("3 first isolates of organisms without a panel (for example streptococci and yeasts)"
                        + " are not listed.");
        assertThat(AntibiogramCells.noteSentences(1, 0))
                .containsExactly("1 first isolate of an organism without a panel (for example streptococci and yeasts)"
                        + " is not listed.");
        assertThat(AntibiogramCells.noteSentences(0, 1))
                .containsExactly("1 result for NIT, NOR or FOS on isolates other than urine is not counted.");
        assertThat(AntibiogramCells.noteSentences(0, 2))
                .containsExactly("2 results for NIT, NOR or FOS on isolates other than urine are not counted.");
        assertThat(AntibiogramCells.note(3, 2))
                .isEqualTo("A cell's tested count can be lower than the first isolates: some had no result for that"
                        + " antibiotic, and NIT, NOR and FOS count urine isolates only. 3 first isolates of organisms"
                        + " without a panel (for example streptococci and yeasts) are not listed. 2 results for NIT, NOR"
                        + " or FOS on isolates other than urine are not counted.");
        assertThat(AntibiogramCells.note(0, 0)).isEqualTo(AntibiogramCells.NOTE);
    }

    /** The fixed texts as the dashboard pins them (antibiogramView.ts and its tests). */
    @Test
    void theFixedTextsAsTheDashboardWritesThem() {
        assertThat(AntibiogramCells.HEADING).isEqualTo("Antibiogram");
        // PDF only (D118): the heading of each antibiogram page after the first; the screen has no equivalent.
        assertThat(AntibiogramCells.CONTINUED).isEqualTo("Antibiogram, continued");
        assertThat(AntibiogramCells.fixedTexts()).contains(AntibiogramCells.CONTINUED);
        assertThat(AntibiogramCells.DESCRIPTION)
                .isEqualTo("Percent susceptible: of each organism's first isolates tested against an antibiotic, the"
                        + " share recorded S. Each patient's first isolate of an organism in the period counts once,"
                        + " across all specimens (CLSI M39). Intermediate (I) and resistant (R) results are not"
                        + " counted as susceptible. Each cell shows the percentage and, under it, the number of first"
                        + " isolates tested. A percentage needs at least 30 tested first isolates; below that the cell"
                        + " says Too few. Antibiotics are listed in a fixed order by class, not by their figures.");
        assertThat(AntibiogramCells.ILLUSTRATIVE_PANEL_LINE)
                .isEqualTo("Illustrative antibiotic panel: made up from the antibiotics NPHRL Microbiology was seen to"
                        + " test, until Microbiology supplies its panels.");
        assertThat(AntibiogramCells.URINE_ONLY).isEqualTo("(urine isolates)");
        assertThat(List.of("ACCESS", "WATCH", "RESERVE").stream().map(AntibiogramCells::awareWord))
                .containsExactly("Access", "Watch", "Reserve");
        assertThatThrownBy(() -> AntibiogramCells.awareWord("OTHER")).isInstanceOf(IllegalArgumentException.class);
        // 11 since the U5 browser review (the plan's first figure was 12), as on screen.
        assertThat(AntibiogramCells.MAX_ANTIBIOTIC_COLUMNS).isEqualTo(11);
    }

    /** Column parts in panel order, never reordered: 14 is 11 then 3, 11 and fewer one part. */
    @Test
    void columnPartsKeepThePanelOrder() {
        assertThat(AntibiogramCells.columnParts(14))
                .containsExactly(new AntibiogramCells.Part(0, 11), new AntibiogramCells.Part(11, 14));
        assertThat(AntibiogramCells.columnParts(11)).containsExactly(new AntibiogramCells.Part(0, 11));
        assertThat(AntibiogramCells.columnParts(1)).containsExactly(new AntibiogramCells.Part(0, 1));
        assertThat(AntibiogramCells.columnParts(0)).isEmpty();
    }

    /** No fixed or built text of the page names a medicine or gives advice (D51, all three lists). */
    @Test
    void noTextNamesAMedicineOrAdvises() {
        List<String> texts = new ArrayList<>(AntibiogramCells.fixedTexts());
        texts.add(AntibiogramCells.note(1284, 2));
        texts.add(AntibiogramCells.note(1, 1));
        texts.add(AntibiogramCells.sourcesLine("CLSI M100, 36th edition", "WHO AWaRe classification, 2025"));
        texts.add(AntibiogramCells.sourcesLine(null, "WHO AWaRe classification, 2025"));
        LocalDate first = LocalDate.of(2026, 5, 27);
        LocalDate last = LocalDate.of(2026, 11, 22);
        texts.add(AntibiogramCells.emptyText(first, last, true));
        texts.add(AntibiogramCells.emptyText(first, last, false));
        for (long days : List.of(1L, 89L, 90L, 366L)) {
            texts.add(AntibiogramCells.shortRangeLine(
                    oneRow(List.of(new AmrSummaries.AntibiogramCell("CIP", "TOO_FEW_ISOLATES", 3, 3, 0, 0, null))),
                    days));
        }
        texts.addAll(AntibiogramCells.captionSuffixes(23));
        List<Pattern> lists = List.of(
                D51Lists.pattern(D51Lists.BANNED_WORDS),
                D51Lists.pattern(D51Lists.TREATMENT_WORDS),
                D51Lists.EXPORT_ONLY);
        for (String text : texts) {
            for (Pattern list : lists) {
                assertThat(list.matcher(text).find())
                        .as("[%s] against %s", text, list)
                        .isFalse();
            }
        }
    }

    /** The organism names of the current culture form as the page sets them: genus and species in italics. */
    @Test
    void organismNamesAreSetAsTheScreenSetsThem() {
        assertThat(AntibiogramCells.organismRuns("Acinetobacter baumannii complex"))
                .containsExactly(
                        new SummaryDocument.Run("Acinetobacter baumannii", true),
                        new SummaryDocument.Run(" complex", false));
        assertThat(AntibiogramCells.organismRuns("Staphylococcus aureus"))
                .containsExactly(new SummaryDocument.Run("Staphylococcus aureus", true));
        assertThat(AntibiogramCells.organismRuns("Shigella species"))
                .containsExactly(new SummaryDocument.Run("Shigella", true), new SummaryDocument.Run(" species", false));
        assertThat(AntibiogramCells.organismRuns("Candida")).containsExactly(new SummaryDocument.Run("Candida", true));
        assertThat(AntibiogramCells.organismRuns("coliform"))
                .containsExactly(new SummaryDocument.Run("coliform", false));
    }

    /** The PDF's constant for a shared fixed text, by the case file's name for it. */
    private static String fixedText(String name) {
        return switch (name) {
            case "heading" -> AntibiogramCells.HEADING;
            case "description" -> AntibiogramCells.DESCRIPTION;
            case "illustrativeLine" -> AntibiogramCells.ILLUSTRATIVE_PANEL_LINE;
            case "baseNote" -> AntibiogramCells.NOTE;
            case "organismHeader" -> AntibiogramCells.ORGANISM;
            case "firstIsolatesHeader" -> AntibiogramCells.FIRST_ISOLATES;
            case "urineOnly" -> AntibiogramCells.URINE_ONLY;
            default -> throw new IllegalStateException("a fixed text the cases do not use: " + name);
        };
    }

    /** The AWaRe word, or null where the PDF refuses the group (the screen has no word for it either). */
    private static String awareWordOrNull(String group) {
        try {
            return AntibiogramCells.awareWord(group);
        } catch (IllegalArgumentException refused) {
            return null;
        }
    }

    private static List<SummaryDocument.Run> runs(JsonNode list) {
        List<SummaryDocument.Run> runs = new ArrayList<>();
        list.forEach(run ->
                runs.add(new SummaryDocument.Run(SummaryCases.text(run, "text"), SummaryCases.bool(run, "italic"))));
        return runs;
    }

    /** An antibiogram of one panel with one organism holding {@code cells}. */
    static AmrSummaries.Antibiogram oneRow(List<AmrSummaries.AntibiogramCell> cells) {
        List<AmrSummaries.AntibiogramRow> rows = cells.isEmpty()
                ? List.of()
                : List.of(new AmrSummaries.AntibiogramRow("ESCHERICHIA_COLI", "Escherichia coli", 400, cells));
        return new AmrSummaries.Antibiogram(
                AmrSummaries.MIN_ISOLATES,
                "CLSI M100, 36th edition",
                "WHO AWaRe classification, 2025",
                true,
                0,
                0,
                List.of(new AmrSummaries.AntibiogramPanel(
                        "ENTEROBACTERALES",
                        "Enterobacterales",
                        List.of(new AmrSummaries.AntibiogramLabelPart("Enterobacterales", false)),
                        List.of(),
                        rows)));
    }
}
