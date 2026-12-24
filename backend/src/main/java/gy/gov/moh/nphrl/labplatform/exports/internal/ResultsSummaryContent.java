package gy.gov.moh.nphrl.labplatform.exports.internal;

import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryDocument.Cell;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryDocument.Column;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryDocument.Table;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryDocument.Text;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryDocument.TrendColumn;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The PDF summary of a results department (Haem/Chem, Serology; plan S3.10, "Content and layout"), built from the
 * dashboard's own figures ({@link DashboardSummaries.Summary}) through U1b's rules: {@link KpiStates} for each KPI row,
 * {@link VolumeTable} and {@link TrendTable} for page 2, {@link SummaryTexts} and {@link SummaryPdf} for every word.
 * Labels and titles come from the department file, as the dashboard shows them; nothing else is configured text.
 */
final class ResultsSummaryContent {

    /**
     * Page-1 column widths with the "95% CI" column (Serology): 510 pt. Widened from the plan's first pins (105, 80, 80,
     * 65, 75, 105), which the fit test showed too narrow: "100.0% to 100.0%" needs 75.5 pt inside the 95% CI cell (82
     * gives 76), and "Previous period, 30 May 2024 – 10 Jan 2025" needs 97 pt of inner width to take two lines (106
     * gives 100; {@code SummaryPdfWriterTest.everyPreviousPeriodHeaderTakesAtMostTwoLines}).
     */
    static final float[] WITH_CI = {100, 72, 82, 106, 70, 80};

    /** Page-1 column widths without it (Haem/Chem): 510 pt; "Previous period" widened as above (was 70). */
    static final float[] WITHOUT_CI = {120, 90, 106, 90, 104};

    /** The volume table's columns (Date or Week starting, Days, Tests): about 170 pt. */
    static final float[] VOLUME = {62, 54, 54};

    /** The positivity table's six columns: the rest of the content width, about 330 pt. */
    static final float[] POSITIVITY = {60, 50, 54, 50, 50, 66};

    /** The turnaround table's five columns: about 330 pt. */
    static final float[] TURNAROUND = {60, 50, 70, 75, 75};

    private ResultsSummaryContent() {}

    /**
     * The document.
     *
     * @param departmentName the department's name ("Haematology/Chemistry")
     * @param summary the dashboard's figures for the period
     * @param generatedAt when they were read
     * @param today today in Guyana
     */
    static SummaryDocument of(
            String departmentName, DashboardSummaries.Summary summary, Instant generatedAt, LocalDate today) {
        DashboardSummaries.Range range = summary.range();
        DashboardSummaries.Range previous = summary.previousRange();
        List<KpiStates.State> states = new ArrayList<>();
        for (DashboardSummaries.Kpi kpi : summary.kpis()) {
            KpiStates.of(kpi, range, previous).ifPresent(states::add);
        }
        boolean ciColumn = states.stream().anyMatch(state -> state instanceof KpiStates.Figure figure && figure.ci());
        Table keyFigures = keyFigures(states, ciColumn, previous);
        List<String> parityOnly = new ArrayList<>();
        states.forEach(state -> {
            if (state instanceof KpiStates.Qc qc) {
                parityOnly.addAll(qc.parityOnly());
            }
        });

        List<Text> after = new ArrayList<>();
        if (range.lastDay().equals(today)) {
            after.add(Text.words(SummaryTexts.TODAY_COUNTS_NOTE));
        }

        VolumeTable volume = VolumeTable.of(range, summary.volume(), today);
        Optional<TrendTable> trend = TrendTable.of(summary.trend(), range, today);
        boolean positivityTable =
                trend.map(table -> table.kind() == TrendTable.Kind.POSITIVITY).orElse(false);

        List<String> notes = new ArrayList<>();
        notes.add(SummaryPdf.RESULTS_NOTE_DAY);
        notes.add(SummaryPdf.RESULTS_NOTE_TURNAROUND);
        notes.add(SummaryPdf.RESULTS_NOTE_CHANGES);
        if (ciColumn || positivityTable) {
            notes.add(SummaryPdf.NOTE_CI);
        }
        notes.add(SummaryPdf.RESULTS_NOTE_LOW_CONFIDENCE);
        notes.add(SummaryPdf.RESULTS_NOTE_WEEKS);
        if (summary.volume().chartTitle() == null) {
            notes.add(SummaryPdf.RESULTS_NOTE_VOLUME);
        }
        notes.add(SummaryPdf.NOTE_SAME_FIGURES);

        List<Text> under = new ArrayList<>();
        // With the charts (U2, decision 4) "Data starts ..." is printed once, under the chart; "No data in this range."
        // stays under the table (the empty chart states it too).
        volume.notesWithoutCharts().stream()
                .filter(note -> note.kind() == VolumeTable.NoteKind.NO_DATA)
                .forEach(note -> under.add(Text.words(note.text())));
        boolean shortTexts = volume.rows().stream()
                        .anyMatch(row -> !SummaryTexts.daysText(row).isEmpty())
                || trend.map(table -> table.rows().stream()
                                .anyMatch(row -> !SummaryTexts.daysText(row).isEmpty()))
                        .orElse(false);
        if (shortTexts) {
            under.add(Text.words(SummaryTexts.KEY_LINE));
        }
        if (trend.map(table -> table.rows().stream().anyMatch(TrendTable.Row::lowConfidence))
                .orElse(false)) {
            under.add(Text.words(SummaryTexts.ASTERISK_LINE));
        }

        return new SummaryDocument(
                SummaryPdf.title(departmentName),
                SummaryPdf.infoTitle(departmentName, null, range.firstDay(), range.lastDay()),
                SummaryPdf.SUBJECT,
                generatedAt,
                List.of(
                        SummaryPdf.periodLine(range.firstDay(), range.lastDay()),
                        SummaryPdf.generatedLine(generatedAt)),
                keyFigures,
                after,
                notes,
                new SummaryDocument.Page2(
                        volumeTable(volume, summary.volume().chartTitle()),
                        trend.map(ResultsSummaryContent::trendColumn).orElse(null),
                        null,
                        under),
                parityOnly,
                SummaryCharts.results(
                        volume,
                        summary.volume().chartTitle(),
                        trend.orElse(null),
                        summary.trend() == null ? null : summary.trend().p90SeriesName(),
                        range.firstDay(),
                        range.lastDay()),
                null);
    }

    // ---------------------------------------------------------------- page 1

    static Table keyFigures(List<KpiStates.State> states, boolean ciColumn, DashboardSummaries.Range previous) {
        float[] widths = ciColumn ? WITH_CI : WITHOUT_CI;
        List<Column> columns = new ArrayList<>();
        int index = 0;
        columns.add(new Column(SummaryPdf.FIGURE, widths[index++], false));
        columns.add(new Column(SummaryPdf.THIS_PERIOD, widths[index++], true));
        if (ciColumn) {
            columns.add(new Column(SummaryPdf.CI, widths[index++], true));
        }
        columns.add(
                new Column(SummaryPdf.previousHeader(previous.firstDay(), previous.lastDay()), widths[index++], true));
        columns.add(new Column(SummaryPdf.CHANGE, widths[index++], false));
        columns.add(new Column(SummaryPdf.NOTE, widths[index], false));
        List<List<Cell>> rows = new ArrayList<>();
        for (KpiStates.State state : states) {
            rows.add(row(state, ciColumn));
        }
        return new Table(null, columns, rows, true);
    }

    /** One key-figures row: Figure, This period, [95% CI], Previous period, Change, Note. */
    static List<Cell> row(KpiStates.State state, boolean ciColumn) {
        List<Cell> cells = new ArrayList<>();
        cells.add(Cell.of(Text.words(state.label())));
        switch (state) {
            case KpiStates.Figure figure -> {
                cells.add(Cell.of(
                        figure.value() == KpiStates.ValueState.SHOWN
                                ? Text.figure(SummaryTexts.thisPeriod(figure))
                                : Text.words(SummaryTexts.thisPeriod(figure))));
                if (ciColumn) {
                    cells.add(Cell.of(Text.figure(figure.ci() ? SummaryTexts.ciCell(figure) : NumberText.NO_VALUE)));
                }
                cells.add(Cell.of(Text.figure(SummaryTexts.previousCell(figure))));
                cells.add(Cell.of(Text.words(SummaryTexts.changeCell(figure))));
                List<Text> note = new ArrayList<>();
                String data = SummaryTexts.dataNote(figure);
                if (data != null) {
                    note.add(Text.words(data));
                }
                if (figure.lowConfidenceNote() != null) {
                    note.add(Text.warning(figure.lowConfidenceNote()));
                }
                cells.add(new Cell(note));
            }
            case KpiStates.Qc qc -> {
                cells.add(Cell.of(Text.words(SummaryTexts.qcThisPeriod(qc))));
                if (ciColumn) {
                    cells.add(Cell.of(Text.figure(NumberText.NO_VALUE)));
                }
                cells.add(Cell.of(Text.figure(NumberText.NO_VALUE)));
                cells.add(Cell.of(Text.words(NumberText.NO_VALUE)));
                cells.add(Cell.of(Text.words(SummaryTexts.qcNote(qc))));
            }
        }
        return cells;
    }

    // ---------------------------------------------------------------- page 2

    /** "Tests completed per day", or " per week" beyond 31 days. */
    static String volumeTitle(String chartTitle, boolean daily) {
        String title = chartTitle == null ? SummaryPdf.VOLUME_TITLE : chartTitle;
        return daily ? title : title.replace(SummaryPdf.PER_DAY, SummaryPdf.PER_WEEK);
    }

    static Table volumeTable(VolumeTable volume, String chartTitle) {
        List<Column> columns = List.of(
                new Column(volume.daily() ? SummaryPdf.DATE : SummaryPdf.WEEK_STARTING, VOLUME[0], false),
                new Column(SummaryPdf.DAYS, VOLUME[1], false),
                new Column(SummaryPdf.TESTS, VOLUME[2], true));
        List<List<Cell>> rows = new ArrayList<>();
        for (VolumeTable.Row row : volume.rows()) {
            rows.add(List.of(
                    Cell.of(Text.words(NumberText.date(row.first()))),
                    Cell.of(Text.words(SummaryTexts.daysText(row))),
                    Cell.of(Text.figure(SummaryTexts.countCell(row.count())))));
        }
        return new Table(volumeTitle(chartTitle, volume.daily()), columns, rows, false);
    }

    static TrendColumn trendColumn(TrendTable trend) {
        List<Text> lines = new ArrayList<>();
        if (trend.state() == TrendTable.State.NO_DATA) {
            lines.add(Text.words(trend.noDataLine()));
            return new TrendColumn(trend.title(), lines, null);
        }
        if (trend.state() == TrendTable.State.TEXT_ONLY) {
            lines.add(Text.words(trend.periodLine()));
            lines.add(Text.words(SummaryTexts.reason(trend.reason())));
        }
        boolean positivity = trend.kind() == TrendTable.Kind.POSITIVITY;
        List<Column> columns = new ArrayList<>();
        List<List<Cell>> rows = new ArrayList<>();
        if (positivity) {
            String[] headers = {
                SummaryPdf.WEEK_STARTING,
                SummaryPdf.DAYS,
                SummaryPdf.ELIGIBLE_RESULTS,
                SummaryPdf.POSITIVE,
                SummaryPdf.POSITIVITY_PERCENT,
                SummaryPdf.CI_PERCENT
            };
            for (int index = 0; index < headers.length; index++) {
                columns.add(new Column(headers[index], POSITIVITY[index], index >= 2));
            }
            for (TrendTable.Row row : trend.rows()) {
                rows.add(List.of(
                        Cell.of(Text.words(NumberText.date(row.monday()))),
                        Cell.of(Text.words(SummaryTexts.daysText(row))),
                        Cell.of(Text.figure(NumberText.count(row.n()))),
                        Cell.of(Text.figure(SummaryTexts.countCell(row.positive()))),
                        Cell.of(Text.figure(SummaryTexts.positivityCell(row))),
                        Cell.of(Text.figure(SummaryTexts.positivityIntervalCell(row)))));
            }
        } else {
            String[] headers = {
                SummaryPdf.WEEK_STARTING,
                SummaryPdf.DAYS,
                SummaryPdf.RESULTS_RELEASED,
                SummaryPdf.MEDIAN_HOURS,
                SummaryPdf.P90_HOURS
            };
            for (int index = 0; index < headers.length; index++) {
                columns.add(new Column(headers[index], TURNAROUND[index], index >= 2));
            }
            for (TrendTable.Row row : trend.rows()) {
                rows.add(List.of(
                        Cell.of(Text.words(NumberText.date(row.monday()))),
                        Cell.of(Text.words(SummaryTexts.daysText(row))),
                        Cell.of(Text.figure(NumberText.count(row.n()))),
                        Cell.of(Text.figure(SummaryTexts.hoursCell(row.medianHours()))),
                        Cell.of(Text.figure(SummaryTexts.hoursCell(row.p90Hours())))));
            }
        }
        return new TrendColumn(trend.title(), lines, new Table(null, columns, rows, false));
    }
}
