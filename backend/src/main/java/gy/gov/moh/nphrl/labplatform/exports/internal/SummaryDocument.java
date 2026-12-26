package gy.gov.moh.nphrl.labplatform.exports.internal;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * What the PDF summary prints, page by page (plan S3.10, "Content and layout"), before any position is chosen: the texts
 * only, already worded ({@link SummaryTexts}, {@link SummaryPdf}) from U1b's states and tables. Built by
 * {@link ResultsSummaryContent} and {@link CultureSummaryContent}; laid out and painted by {@link SummaryPdfWriter}.
 *
 * @param title the page title, "Haematology/Chemistry summary"
 * @param infoTitle the Info dictionary's Title (ASCII)
 * @param subject the Info dictionary's Subject
 * @param generatedAt when the figures were read (the Info dictionary's CreationDate)
 * @param headingLines the period, facility (Microbiology) and generated lines
 * @param keyFigures the key-figures table
 * @param afterKeyFigures full-width lines under the key-figures table (the counts-include-today note)
 * @param notes "How the figures are counted", one paragraph each
 * @param page2 the tables behind the figures
 * @param parityOnly the dashboard texts the states keep for the parity check only ({@code KpiStates.Qc.parityOnly()},
 *     {@code KpiStates.AmrTile.parityOnly()}), which must never be printed: the writer refuses a document that would
 *     draw one as a whole cell or line
 * @param charts the charts of page 1 (U2), left to right: tests completed or cultures by month, then the trend or the
 *     priority resistance (none when the department file has no trend chart)
 * @param antibiogram the antibiogram (Microbiology, plan S3b.13), drawn from page 3 on as many pages as it needs
 *     (D118); null for a results department. The page count is the layout's ({@code SummaryPdfWriter.Layout.pages}):
 *     it depends on how many tables and rows there are
 */
record SummaryDocument(
        String title,
        String infoTitle,
        String subject,
        Instant generatedAt,
        List<String> headingLines,
        Table keyFigures,
        List<Text> afterKeyFigures,
        List<String> notes,
        Page2 page2,
        List<String> parityOnly,
        List<ChartLayout.Chart> charts,
        Antibiogram antibiogram) {

    SummaryDocument {
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(infoTitle, "infoTitle");
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(generatedAt, "generatedAt");
        Objects.requireNonNull(keyFigures, "keyFigures");
        Objects.requireNonNull(page2, "page2");
        headingLines = List.copyOf(headingLines);
        afterKeyFigures = List.copyOf(afterKeyFigures);
        notes = List.copyOf(notes);
        parityOnly = List.copyOf(parityOnly);
        charts = List.copyOf(charts);
        if (charts.size() > 2) {
            throw new IllegalArgumentException("a summary has at most two charts");
        }
    }

    /** How a text is coloured. */
    enum Tone {
        TEXT,
        MUTED,
        WARNING
    }

    /** A stretch of text in one face: italic only for organism names, as on screen. */
    record Run(String text, boolean italic) {

        Run {
            Objects.requireNonNull(text, "text");
        }
    }

    /**
     * A text of one or more runs.
     *
     * @param figure a figure (a count, percentage, hours or interval): never wrapped, its digits drawn in fixed-width
     *     cells; otherwise words, wrapped at spaces
     */
    record Text(List<Run> runs, Tone tone, boolean figure) {

        Text {
            runs = List.copyOf(runs);
            Objects.requireNonNull(tone, "tone");
            if (runs.isEmpty()) {
                throw new IllegalArgumentException("a text has at least one run");
            }
        }

        static Text words(String text) {
            return new Text(List.of(new Run(text, false)), Tone.TEXT, false);
        }

        static Text warning(String text) {
            return new Text(List.of(new Run(text, false)), Tone.WARNING, false);
        }

        static Text muted(String text) {
            return new Text(List.of(new Run(text, false)), Tone.MUTED, false);
        }

        static Text figure(String text) {
            return new Text(List.of(new Run(text, false)), Tone.TEXT, true);
        }

        /**
         * "MRSA among Staphylococcus aureus" with the organism group in italics: the part after " among " is italic,
         * as the screens set organism names.
         */
        static Text organismLabel(String label) {
            int among = label.indexOf(" among ");
            if (among < 0) {
                return words(label);
            }
            int split = among + " among ".length();
            return new Text(
                    List.of(new Run(label.substring(0, split), false), new Run(label.substring(split), true)),
                    Tone.TEXT,
                    false);
        }

        /** The whole text before wrapping. */
        String full() {
            StringBuilder text = new StringBuilder();
            runs.forEach(run -> text.append(run.text()));
            return text.toString();
        }
    }

    /** A table cell: its texts stacked in order (a note and a low-confidence note), or none (empty). */
    record Cell(List<Text> texts) {

        Cell {
            texts = List.copyOf(texts);
        }

        static Cell of(Text... texts) {
            return new Cell(List.of(texts));
        }

        static Cell empty() {
            return new Cell(List.of());
        }
    }

    /**
     * A column.
     *
     * @param header its header, wrapped at spaces within the cell
     * @param width the column's width in points (pinned per layout)
     * @param numeric right-aligned (figures); otherwise left-aligned
     */
    record Column(String header, float width, boolean numeric) {

        Column {
            Objects.requireNonNull(header, "header");
        }
    }

    /**
     * A table.
     *
     * @param title its title, or null
     * @param columns the columns, left to right
     * @param rows the rows, each with one cell per column
     * @param wrapBody whether body cells wrap (page 1) or stay on one line (page 2)
     */
    record Table(String title, List<Column> columns, List<List<Cell>> rows, boolean wrapBody) {

        Table {
            columns = List.copyOf(columns);
            List<List<Cell>> copied = new ArrayList<>();
            for (List<Cell> row : rows) {
                if (row.size() != columns.size()) {
                    throw new IllegalArgumentException("a row has one cell per column");
                }
                copied.add(List.copyOf(row));
            }
            rows = List.copyOf(copied);
        }

        float width() {
            float width = 0;
            for (Column column : columns) {
                width += column.width();
            }
            return width;
        }
    }

    /**
     * Page 2: the narrow table on the left (tests completed, or cultures by month), the trend beside it (results
     * departments, or none), the full-width table below it (Microbiology's resistance, or none), then the full-width
     * lines (the volume notes, the key lines, the asterisk line).
     *
     * @param side the narrow table
     * @param trend the trend column beside it, or null
     * @param below the full-width table under it, or null
     * @param under the full-width lines under the tables
     */
    record Page2(Table side, TrendColumn trend, Table below, List<Text> under) {

        Page2 {
            Objects.requireNonNull(side, "side");
            under = List.copyOf(under);
        }
    }

    /**
     * The trend column: its title, the lines before the table (the period's line and the week reason, or the no-data
     * line alone), and the table (null with no data).
     */
    record TrendColumn(String title, List<Text> lines, Table table) {

        TrendColumn {
            Objects.requireNonNull(title, "title");
            lines = List.copyOf(lines);
        }
    }

    /**
     * The antibiogram (plan S3b.13, "Exports and the PDF"; Microbiology only), from page 3 on (D118): its heading lines,
     * the lines above the tables, one table per panel (or part of a split panel) in the panel order of the form, the
     * combined key and the note. The writer keeps each table whole on one page and the key and the note together. Every text is already worded ({@link AntibiogramCells}); nothing here depends on a figure's value
     * except the text of its own cell, and nothing is ordered by one.
     *
     * @param headingLines the period and facility lines, as on page 1
     * @param intro the description, the illustrative-panel line (while the panel is marked invented) and the sources
     *     line, in that order
     * @param shortRange the short-range line above the first table, or null
     * @param tables the tables in panel order; empty when no panel has an organism
     * @param empty the one text that replaces the tables when no panel has an organism, or null
     * @param key the combined key: each antibiotic of a table once, in the reference list's order; empty without tables
     * @param note the note under the last table (its conditional sentences alone when there are no tables), or null
     */
    record Antibiogram(
            List<String> headingLines,
            List<Text> intro,
            Text shortRange,
            List<AntibiogramTable> tables,
            Text empty,
            List<KeyEntry> key,
            Text note) {

        Antibiogram {
            headingLines = List.copyOf(headingLines);
            intro = List.copyOf(intro);
            tables = List.copyOf(tables);
            key = List.copyOf(key);
            if (tables.isEmpty() == (empty == null)) {
                throw new IllegalArgumentException("tables, or the one empty text, never both");
            }
        }
    }

    /**
     * One antibiogram table: a panel, or one part of a panel with more than
     * {@value AntibiogramCells#MAX_ANTIBIOTIC_COLUMNS} antibiotics.
     *
     * @param caption the panel's label runs as given (italic exactly where they say), then the split suffix, if any
     * @param antibiotics the antibiotic columns in panel order
     * @param rows the organisms in the form's order; empty for a panel with none
     * @param empty "No first isolates of ... in ..." for a panel with no organism, as runs; otherwise null
     */
    record AntibiogramTable(List<Run> caption, List<AntibioticColumn> antibiotics, List<OrganismRow> rows, Text empty) {

        AntibiogramTable {
            caption = List.copyOf(caption);
            antibiotics = List.copyOf(antibiotics);
            rows = List.copyOf(rows);
            if (caption.isEmpty()) {
                throw new IllegalArgumentException("a table has a caption");
            }
            if (rows.isEmpty() == (empty == null)) {
                throw new IllegalArgumentException("rows, or the empty text, never both");
            }
            for (OrganismRow row : rows) {
                if (row.cells().size() != antibiotics.size()) {
                    throw new IllegalArgumentException("a row has one cell per antibiotic column");
                }
            }
        }
    }

    /** An antibiotic column's header: the code over the AWaRe word. */
    record AntibioticColumn(String code, String aware) {

        AntibioticColumn {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(aware, "aware");
        }
    }

    /**
     * One organism's row.
     *
     * @param name the organism's name as runs (genus and species in italics, {@link AntibiogramCells#organismRuns})
     * @param firstIsolates its first isolates, as printed
     * @param cells one cell per antibiotic column, in the same order
     */
    record OrganismRow(List<Run> name, String firstIsolates, List<AntibiogramCells.CellText> cells) {

        OrganismRow {
            name = List.copyOf(name);
            Objects.requireNonNull(firstIsolates, "firstIsolates");
            cells = List.copyOf(cells);
        }
    }

    /**
     * One line of the combined key: the code, the reference list's name (the one place an antibiotic is named, drawn by
     * the key-name painter as one string), the AWaRe word, and whether "(urine isolates)" follows in its own cell.
     */
    record KeyEntry(String code, String name, String aware, boolean urineOnly) {

        KeyEntry {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(aware, "aware");
        }
    }
}
