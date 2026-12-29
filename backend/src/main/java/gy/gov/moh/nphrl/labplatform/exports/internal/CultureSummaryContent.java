package gy.gov.moh.nphrl.labplatform.exports.internal;

import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryDocument.Cell;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryDocument.Column;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryDocument.Table;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryDocument.Text;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The PDF summary of Microbiology (plan S3.10, "Key figures, Microbiology" and page 2), built from the Microbiology
 * dashboard's own figures ({@link AmrSummaries}) for the period and facility through the dashboard's tile rules
 * ({@link KpiStates#amr}), and the cultures received by month. Every label is a constant of this module
 * ({@link KpiStates}, {@link CultureExportSummary#PHENOTYPE_LABELS}): no text of the department file reaches a
 * Microbiology file (the S3b.12 rule). With a facility, every figure is that facility's own; the dashboard's
 * all-facilities reference is not in the file. Figures only: phenotypes by code and the standard labels, no antibiotic
 * named, ranked or recommended (D51).
 *
 * <p>From page 3 on, the antibiogram (plan S3b.13, D101, D118) of {@link AmrSummaries#antibiogram} for the same period
 * and facility, worded by {@link AntibiogramCells} as the dashboard words it. Two named exceptions to "every label is a
 * constant": the antibiotic names, which come from the reference list through {@link AmrSummaries#antibiogram} and are
 * drawn only in the key's name cells, and the organism names and panel captions, which are the form's own labels as
 * the dashboard shows them. Tables keep the form's panel and organism order, columns the panel order, the key the
 * reference list's order; nothing is ordered or marked by a figure.
 */
final class CultureSummaryContent {

    /**
     * Page-1 column widths (Figure, This period, 95% CI, Counts, Note): 510 pt. The 95% CI cell is 82 pt (the plan's
     * first pin was 80, too narrow for "100.0% to 100.0%"), taken from Note (was 100).
     */
    static final float[] KEY_FIGURES = {130, 80, 82, 120, 98};

    /** The cultures-by-month table (Month, Days, Cultures received): about 170 pt. */
    static final float[] CULTURES = {62, 54, 54};

    /** The resistance table (Phenotype, Screened, With the phenotype, Not screened, Share, 95% CI): 510 pt. */
    static final float[] RESISTANCE = {175, 60, 70, 60, 75, 70};

    private CultureSummaryContent() {}

    /**
     * The document.
     *
     * @param heading department, facility (or all), period and generation time
     * @param figures the dashboard's KPI row for the period and facility
     * @param months the cultures received by month for the period and facility
     * @param antibiogram the antibiogram for the period and facility
     * @param referenceOrder the antibiotic codes in the reference list's fixed order ({@code antibiotics.json}), for
     *     the order of the key only
     */
    static SummaryDocument of(
            CultureExportSummary.Heading heading,
            AmrSummaries.Summary figures,
            List<AmrSummaries.Month> months,
            AmrSummaries.Antibiogram antibiogram,
            List<String> referenceOrder) {
        Objects.requireNonNull(antibiogram, "antibiogram");
        Objects.requireNonNull(referenceOrder, "referenceOrder");
        boolean facilityChosen = heading.facility() != null;
        List<KpiStates.AmrTile> tiles = new ArrayList<>();
        Map<String, AmrSummaries.Phenotype> phenotypes = new HashMap<>();
        for (AmrSummaries.Kpi kpi : figures.kpis()) {
            tiles.addAll(KpiStates.amr(kpi, facilityChosen));
            if ("amr.priority_resistance".equals(kpi.metric()) && kpi.phenotypes() != null) {
                kpi.phenotypes().forEach(entry -> phenotypes.put(entry.phenotype(), entry));
            }
        }
        List<String> parityOnly = new ArrayList<>();
        tiles.forEach(tile -> parityOnly.addAll(tile.parityOnly()));

        List<Column> columns = List.of(
                new Column(SummaryPdf.FIGURE, KEY_FIGURES[0], false),
                new Column(SummaryPdf.THIS_PERIOD, KEY_FIGURES[1], true),
                new Column(SummaryPdf.CI, KEY_FIGURES[2], true),
                new Column(SummaryPdf.COUNTS, KEY_FIGURES[3], false),
                new Column(SummaryPdf.NOTE, KEY_FIGURES[4], false));
        List<List<Cell>> rows = new ArrayList<>();
        for (KpiStates.AmrTile tile : tiles) {
            rows.add(row(tile));
        }

        String scope = facilityChosen ? heading.facility().code() : SummaryPdf.ALL_FACILITIES;
        List<String> notes = List.of(
                (facilityChosen ? CultureExportSummary.POPULATION_FACILITY : CultureExportSummary.POPULATION_ALL) + ".",
                SummaryPdf.MICRO_NOTE_RESISTANCE,
                CultureExportSummary.MINIMUM,
                SummaryPdf.MICRO_NOTE_CI,
                SummaryPdf.MICRO_NOTE_MONTHS,
                SummaryPdf.MICRO_NOTE_TILES,
                SummaryPdf.NOTE_SAME_FIGURES);

        Table cultures = culturesTable(months, scope);
        boolean partMonth = months.stream().anyMatch(month -> !monthDays(month).isEmpty());
        List<Text> under = partMonth ? List.of(Text.words(SummaryTexts.MICRO_KEY_LINE)) : List.of();

        return new SummaryDocument(
                SummaryPdf.title(heading.departmentName()),
                SummaryPdf.infoTitle(heading.departmentName(), scope, heading.firstDay(), heading.lastDay()),
                SummaryPdf.MICRO_SUBJECT,
                heading.generatedAt(),
                List.of(
                        SummaryPdf.periodLine(heading.firstDay(), heading.lastDay()),
                        SummaryPdf.facilityLine(heading),
                        SummaryPdf.generatedLine(heading.generatedAt())),
                new Table(null, columns, rows, true),
                List.of(),
                notes,
                new SummaryDocument.Page2(cultures, null, resistanceTable(tiles, phenotypes, scope), under),
                parityOnly,
                SummaryCharts.micro(months, tiles, phenotypes, scope, heading.firstDay(), heading.lastDay()),
                antibiogram(heading, antibiogram, referenceOrder));
    }

    /**
     * The antibiogram pages' content, as the dashboard's section shows it: the period and facility lines; the
     * description, the illustrative-panel line while the panel is marked invented, and the sources line; then either
     * one text when no panel has an organism (the empty sentence followed by the note's conditional sentences, no table,
     * key or note), or the short-range line, one table per panel (split above
     * {@value AntibiogramCells#MAX_ANTIBIOTIC_COLUMNS} columns, a panel without organisms as its caption, header and
     * empty sentence), the combined key and the note.
     */
    static SummaryDocument.Antibiogram antibiogram(
            CultureExportSummary.Heading heading, AmrSummaries.Antibiogram figures, List<String> referenceOrder) {
        boolean facilityChosen = heading.facility() != null;
        List<String> headingLines =
                List.of(SummaryPdf.periodLine(heading.firstDay(), heading.lastDay()), SummaryPdf.facilityLine(heading));
        List<Text> intro = new ArrayList<>();
        intro.add(Text.words(AntibiogramCells.DESCRIPTION));
        if (figures.illustrativePanel()) {
            intro.add(Text.words(AntibiogramCells.ILLUSTRATIVE_PANEL_LINE));
        }
        intro.add(Text.words(AntibiogramCells.sourcesLine(figures.breakpoints(), figures.awareEdition())));
        List<String> conditional =
                AntibiogramCells.noteSentences(figures.unpanelledFirstIsolates(), figures.excludedNonUrine());
        if (AntibiogramCells.noOrganismsAtAll(figures)) {
            List<String> sentences = new ArrayList<>();
            sentences.add(AntibiogramCells.emptyText(heading.firstDay(), heading.lastDay(), facilityChosen));
            sentences.addAll(conditional);
            return new SummaryDocument.Antibiogram(
                    headingLines, intro, null, List.of(), Text.words(String.join(" ", sentences)), List.of(), null);
        }
        String shortRange = AntibiogramCells.shortRangeLine(
                figures, NumberText.inclusiveDays(heading.firstDay(), heading.lastDay()));
        List<SummaryDocument.AntibiogramTable> tables = new ArrayList<>();
        Map<String, AmrSummaries.AntibiogramAntibiotic> inTables = new LinkedHashMap<>();
        Map<String, Boolean> urineOnly = new HashMap<>();
        for (AmrSummaries.AntibiogramPanel panel : figures.panels()) {
            for (AmrSummaries.AntibiogramAntibiotic antibiotic : panel.antibiotics()) {
                inTables.putIfAbsent(antibiotic.code(), antibiotic);
                urineOnly.merge(antibiotic.code(), antibiotic.urineOnly(), Boolean::logicalOr);
            }
            tables.addAll(panelTables(panel, heading));
        }
        return new SummaryDocument.Antibiogram(
                headingLines,
                intro,
                shortRange == null ? null : Text.words(shortRange),
                tables,
                null,
                key(inTables, urineOnly, referenceOrder),
                Text.words(AntibiogramCells.note(figures.unpanelledFirstIsolates(), figures.excludedNonUrine())));
    }

    /** One panel's tables: one, or consecutive parts in panel order when it has too many antibiotics for one. */
    private static List<SummaryDocument.AntibiogramTable> panelTables(
            AmrSummaries.AntibiogramPanel panel, CultureExportSummary.Heading heading) {
        List<SummaryDocument.Run> caption = new ArrayList<>();
        for (AmrSummaries.AntibiogramLabelPart part : panel.labelParts()) {
            caption.add(new SummaryDocument.Run(part.text(), part.italic()));
        }
        List<SummaryDocument.AntibiogramTable> tables = new ArrayList<>();
        if (panel.organisms().isEmpty()) {
            // No rows: the caption, the header and the key stay; the body says there is nothing (no split, as on
            // screen).
            tables.add(new SummaryDocument.AntibiogramTable(
                    caption,
                    columns(panel.antibiotics()),
                    List.of(),
                    new Text(
                            AntibiogramCells.groupEmptyText(panel.labelParts(), heading.firstDay(), heading.lastDay()),
                            SummaryDocument.Tone.TEXT,
                            false)));
            return tables;
        }
        List<AntibiogramCells.Part> parts =
                AntibiogramCells.columnParts(panel.antibiotics().size());
        List<String> suffixes =
                AntibiogramCells.captionSuffixes(panel.antibiotics().size());
        for (int index = 0; index < parts.size(); index++) {
            AntibiogramCells.Part part = parts.get(index);
            List<AmrSummaries.AntibiogramAntibiotic> antibiotics =
                    panel.antibiotics().subList(part.start(), part.end());
            List<SummaryDocument.Run> partCaption = new ArrayList<>(caption);
            if (suffixes.get(index) != null) {
                partCaption.add(new SummaryDocument.Run(suffixes.get(index), false));
            }
            List<SummaryDocument.OrganismRow> rows = new ArrayList<>();
            for (AmrSummaries.AntibiogramRow organism : panel.organisms()) {
                List<AntibiogramCells.CellText> cells = new ArrayList<>();
                for (AmrSummaries.AntibiogramAntibiotic antibiotic : antibiotics) {
                    cells.add(AntibiogramCells.cell(cellFor(organism.cells(), antibiotic.code())));
                }
                rows.add(new SummaryDocument.OrganismRow(
                        AntibiogramCells.organismRuns(organism.name()),
                        NumberText.count(organism.firstIsolates()),
                        cells));
            }
            tables.add(new SummaryDocument.AntibiogramTable(partCaption, columns(antibiotics), rows, null));
        }
        return tables;
    }

    private static List<SummaryDocument.AntibioticColumn> columns(
            List<AmrSummaries.AntibiogramAntibiotic> antibiotics) {
        return antibiotics.stream()
                .map(antibiotic -> new SummaryDocument.AntibioticColumn(
                        antibiotic.code(), AntibiogramCells.awareWord(antibiotic.awareGroup())))
                .toList();
    }

    /** A row's cell for {@code code}; a column the answer gives no cell for reads "No results" (as on screen). */
    private static AmrSummaries.AntibiogramCell cellFor(List<AmrSummaries.AntibiogramCell> cells, String code) {
        return cells.stream()
                .filter(cell -> cell.antibiotic().equals(code))
                .findFirst()
                .orElseGet(() -> new AmrSummaries.AntibiogramCell(code, "NO_RESULTS", 0, 0, 0, 0, null));
    }

    /**
     * The combined key: each antibiotic of a table once, in the reference list's order (which never depends on a
     * figure); a code the order does not hold (none today: the loader requires every panel code in the list) after
     * them, in the order the tables first show it. Names are the reference list's, from the answer.
     */
    private static List<SummaryDocument.KeyEntry> key(
            Map<String, AmrSummaries.AntibiogramAntibiotic> inTables,
            Map<String, Boolean> urineOnly,
            List<String> referenceOrder) {
        List<String> codes = new ArrayList<>();
        for (String code : referenceOrder) {
            if (inTables.containsKey(code)) {
                codes.add(code);
            }
        }
        for (String code : inTables.keySet()) {
            if (!codes.contains(code)) {
                codes.add(code);
            }
        }
        List<SummaryDocument.KeyEntry> key = new ArrayList<>();
        for (String code : codes) {
            AmrSummaries.AntibiogramAntibiotic antibiotic = inTables.get(code);
            key.add(new SummaryDocument.KeyEntry(
                    code,
                    antibiotic.name(),
                    AntibiogramCells.awareWord(antibiotic.awareGroup()),
                    urineOnly.getOrDefault(code, false)));
        }
        return key;
    }

    /** One key-figures row: Figure, This period, 95% CI, Counts, Note. */
    static List<Cell> row(KpiStates.AmrTile tile) {
        List<Cell> cells = new ArrayList<>();
        cells.add(Cell.of(Text.organismLabel(tile.label())));
        cells.add(Cell.of(
                tile.state() == KpiStates.AmrState.SHOWN ? Text.figure(tile.headline()) : Text.words(tile.headline())));
        cells.add(Cell.of(Text.figure(SummaryTexts.ciCell(tile.interval()))));
        cells.add(Cell.of(Text.words(tile.counts())));
        cells.add(tile.lowConfidenceNote() == null ? Cell.empty() : Cell.of(Text.warning(tile.lowConfidenceNote())));
        return cells;
    }

    /** "12/31" for a part month, else empty. */
    static String monthDays(AmrSummaries.Month month) {
        int days = (int) NumberText.inclusiveDays(month.firstDay(), month.lastDay());
        int length = month.firstDay().lengthOfMonth();
        return days < length ? SummaryPdf.monthDays(days, length) : "";
    }

    static Table culturesTable(List<AmrSummaries.Month> months, String scope) {
        List<Column> columns = List.of(
                new Column(SummaryPdf.MONTH, CULTURES[0], false),
                new Column(SummaryPdf.DAYS, CULTURES[1], false),
                new Column(SummaryPdf.CULTURES_RECEIVED, CULTURES[2], true));
        List<List<Cell>> rows = new ArrayList<>();
        for (AmrSummaries.Month month : months) {
            rows.add(List.of(
                    Cell.of(Text.words(SummaryPdf.month(month.firstDay()))),
                    Cell.of(Text.words(monthDays(month))),
                    Cell.of(Text.figure(NumberText.count(month.count())))));
        }
        return new Table(SummaryPdf.CULTURES_BY_MONTH + ", " + scope, columns, rows, false);
    }

    /**
     * The phenotype tiles' figures by phenotype, in the dashboard's order: the counts, and the share and its interval by
     * the tile rule (the header carries the "%"), or the tile's "Too few isolates" or "No isolates".
     */
    static Table resistanceTable(
            List<KpiStates.AmrTile> tiles, Map<String, AmrSummaries.Phenotype> phenotypes, String scope) {
        String[] headers = {
            SummaryPdf.PHENOTYPE,
            SummaryPdf.SCREENED,
            SummaryPdf.WITH_THE_PHENOTYPE,
            SummaryPdf.NOT_SCREENED,
            SummaryPdf.SHARE_PERCENT,
            SummaryPdf.CI_PERCENT
        };
        List<Column> columns = new ArrayList<>();
        for (int index = 0; index < headers.length; index++) {
            columns.add(new Column(headers[index], RESISTANCE[index], index > 0));
        }
        List<List<Cell>> rows = new ArrayList<>();
        for (String code : CultureExportSummary.PHENOTYPE_ORDER) {
            AmrSummaries.Phenotype entry = phenotypes.get(code);
            String label = CultureExportSummary.PHENOTYPE_LABELS.get(code);
            KpiStates.AmrTile tile = tiles.stream()
                    .filter(candidate -> candidate.label().equals(label))
                    .findFirst()
                    .orElse(null);
            if (entry == null || tile == null) {
                continue;
            }
            boolean shown = tile.state() == KpiStates.AmrState.SHOWN;
            rows.add(List.of(
                    Cell.of(Text.organismLabel(label)),
                    Cell.of(Text.figure(NumberText.count(entry.screened()))),
                    Cell.of(Text.figure(NumberText.count(entry.resistant()))),
                    Cell.of(Text.figure(NumberText.count(entry.notScreened()))),
                    Cell.of(shown ? Text.figure(withoutPercent(tile.headline())) : Text.words(tile.headline())),
                    Cell.of(Text.figure(
                            shown && tile.interval() != null
                                    ? withoutPercent(tile.interval().lower()) + " to "
                                            + withoutPercent(tile.interval().upper())
                                    : NumberText.NO_VALUE))));
        }
        return new Table(SummaryPdf.RESISTANCE_IN_PERIOD + ", " + scope, columns, rows, false);
    }

    /** "31.4%" as "31.4": the column header carries the unit. */
    private static String withoutPercent(String percent) {
        return percent.endsWith("%") ? percent.substring(0, percent.length() - 1) : percent;
    }
}
