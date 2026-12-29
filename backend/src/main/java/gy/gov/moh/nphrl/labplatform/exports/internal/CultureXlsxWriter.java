package gy.gov.moh.nphrl.labplatform.exports.internal;

import java.io.IOException;
import java.io.OutputStream;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.DataFormat;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.xssf.streaming.SXSSFSheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;

/**
 * The Excel culture export (plan S3b.12), written like the S3.1 workbook ({@link XlsxExportWriter}, unchanged) with
 * Apache POI's streaming {@link SXSSFWorkbook}; its few cell and style helpers are written again here rather than shared,
 * so the S3.1 classes stay as they are. Three sheets, named as in S3.1:
 *
 * <ul>
 *   <li><i>Summary</i>: the title "{@value CultureExportSummary#TITLE}", the line "{@value
 *       CultureExportSummary#SYNTHETIC_NOTICE}" and {@link CultureExportSummary#lines()};
 *   <li><i>Data</i>: a header row and one row per culture, the columns of {@link CultureColumn};
 *   <li><i>Columns</i>: each column's meaning and unit or format, then what each code of the coded columns means
 *       (specimen groups, culture results, resistance phenotypes).
 * </ul>
 *
 * <p>The row number is a numeric cell, times are date cells in Guyana local time ({@link XlsxExportWriter#DATE_TIME_FORMAT}),
 * screen complete and synthetic are boolean cells; text cells that could start a formula carry Excel's quote prefix
 * ({@link TextCells#needsGuard}). A culture's missing isolates leave their three cells empty (no boolean written). The
 * Summary's explanations and notes ({@link CultureExportSummary.Kind#NOTE}) wrap within their column, top-aligned, in
 * a row as tall as their lines (browser review S3b.12; the S3.1 workbook's text values do the same since S3.6, with
 * {@link #height} and {@link #NOTE_CHARS_PER_LINE}), and so do the <i>Columns</i>
 * sheet's column meanings, beside top-aligned headers and formats (code review S3b.12 round 3).
 */
final class CultureXlsxWriter implements CultureFileWriter {

    /** Rows kept in memory per sheet before earlier ones are flushed to the temporary file. */
    private static final int WINDOW = 200;

    /** Width of the Summary sheet's value column, in characters. */
    static final int SUMMARY_VALUE_WIDTH = 70;

    /** Characters a wrapped note line holds in that column (a margin below the width, for wide letters). */
    static final int NOTE_CHARS_PER_LINE = 60;

    /** Width of the Columns sheet's Meaning column, in characters. */
    static final int COLUMNS_MEANING_WIDTH = 90;

    /** Characters a wrapped meaning line holds in that column (the same margin as the notes). */
    private static final int MEANING_CHARS_PER_LINE = 80;

    /** Height of one line of the default 11-point font. */
    static final float LINE_HEIGHT_POINTS = 15f;

    private final OutputStream out;
    private final SXSSFWorkbook workbook;
    private final SXSSFSheet summary;
    private final SXSSFSheet data;
    private final SXSSFSheet columns;
    private final CellStyle header;
    private final CellStyle text;
    private final CellStyle guardedText;
    private final CellStyle note;
    private final CellStyle guardedNote;
    private final CellStyle noteLabel;
    private final CellStyle dateTime;
    private final CellStyle date;
    private final CellStyle percent;
    private final CellStyle whole;

    CultureXlsxWriter(OutputStream out) {
        this.out = out;
        this.workbook = new SXSSFWorkbook(WINDOW);
        workbook.setCompressTempFiles(true);
        this.summary = workbook.createSheet(XlsxExportWriter.SUMMARY_SHEET);
        this.data = workbook.createSheet(XlsxExportWriter.DATA_SHEET);
        this.columns = workbook.createSheet(XlsxExportWriter.COLUMNS_SHEET);
        DataFormat formats = workbook.createDataFormat();
        Font bold = workbook.createFont();
        bold.setBold(true);
        this.header = workbook.createCellStyle();
        header.setFont(bold);
        this.text = workbook.createCellStyle();
        this.guardedText = workbook.createCellStyle();
        guardedText.setQuotePrefixed(true);
        this.note = noteStyle(false);
        this.guardedNote = noteStyle(true);
        this.noteLabel = workbook.createCellStyle();
        noteLabel.setVerticalAlignment(VerticalAlignment.TOP);
        this.dateTime = style(formats, XlsxExportWriter.DATE_TIME_FORMAT);
        this.date = style(formats, XlsxExportWriter.DATE_FORMAT);
        this.percent = style(formats, "0.0%");
        this.whole = style(formats, "0");
    }

    /** Wrap text, top-aligned; with the quote prefix when {@code guarded} (formula guard, {@link TextCells}). */
    private CellStyle noteStyle(boolean guarded) {
        CellStyle style = workbook.createCellStyle();
        style.setWrapText(true);
        style.setVerticalAlignment(VerticalAlignment.TOP);
        style.setQuotePrefixed(guarded);
        return style;
    }

    private CellStyle style(DataFormat formats, String format) {
        CellStyle style = workbook.createCellStyle();
        style.setDataFormat(formats.getFormat(format));
        return style;
    }

    @Override
    public void begin(CultureExportSummary.Heading heading) {
        Row headers = data.createRow(0);
        CultureColumn[] all = CultureColumn.values();
        for (int i = 0; i < all.length; i++) {
            text(headers, i, all[i].header()).setCellStyle(header);
            data.setColumnWidth(i, width(all[i]) * 256);
        }
        data.createFreezePane(0, 1);

        int index = 0;
        Row columnHeaders = columns.createRow(index++);
        text(columnHeaders, 0, "Column").setCellStyle(header);
        text(columnHeaders, 1, "Meaning").setCellStyle(header);
        text(columnHeaders, 2, "Unit or format").setCellStyle(header);
        for (CultureColumn column : all) {
            Row row = columns.createRow(index++);
            top(row, 0, column.header());
            // The meaning wraps (the next cell holds text, so it cannot spill), in a row as tall as its lines.
            note(row, 1, column.meaning());
            top(row, 2, column.format());
            row.setHeightInPoints(height(column.meaning(), MEANING_CHARS_PER_LINE));
        }
        index++;
        Row codeHeaders = columns.createRow(index++);
        text(codeHeaders, 0, "Column").setCellStyle(header);
        text(codeHeaders, 1, "Code").setCellStyle(header);
        text(codeHeaders, 2, "Meaning").setCellStyle(header);
        index = codes(index, CultureColumn.SPECIMEN.header(), CultureColumn.SPECIMEN_MEANINGS);
        index = codes(index, CultureColumn.CULTURE_RESULT.header(), CultureColumn.CATEGORY_MEANINGS);
        codes(index, "Isolate 1 to 3 phenotypes", CultureColumn.PHENOTYPE_MEANINGS);
        columns.setColumnWidth(0, 28 * 256);
        columns.setColumnWidth(1, COLUMNS_MEANING_WIDTH * 256);
        columns.setColumnWidth(2, 80 * 256);
    }

    private int codes(int start, String column, List<CultureColumn.CodeMeaning> meanings) {
        int index = start;
        for (CultureColumn.CodeMeaning meaning : meanings) {
            Row row = columns.createRow(index++);
            text(row, 0, column);
            text(row, 1, meaning.code());
            text(row, 2, meaning.meaning());
        }
        return index;
    }

    private static int width(CultureColumn column) {
        return switch (column) {
            case ROW, SEX, SPECIMEN -> 10;
            case RECEIVED_AT, ENTERED_AT -> 20;
            case FACILITY, ISOLATE_1_ORGANISM, ISOLATE_2_ORGANISM, ISOLATE_3_ORGANISM -> 30;
            default -> 18;
        };
    }

    @Override
    public void row(CultureExportRow culture) {
        Row row = data.createRow(Math.toIntExact(culture.row()));
        int i = 0;
        for (CultureColumn column : CultureColumn.values()) {
            write(row, i++, column, culture);
        }
    }

    private void write(Row row, int index, CultureColumn column, CultureExportRow culture) {
        switch (column) {
            case ROW -> number(row, index, culture.row(), whole);
            case FACILITY_CODE -> text(row, index, culture.facilityCode());
            case FACILITY -> text(row, index, culture.facilityName());
            case SPECIMEN -> text(row, index, culture.specimen());
            case CULTURE_RESULT -> text(row, index, culture.category());
            case RECEIVED_AT -> time(row, index, TextCells.excel(culture.receivedAt()));
            case ENTERED_AT -> time(row, index, TextCells.excel(culture.enteredAt()));
            case SEX -> text(row, index, culture.sex());
            case ISOLATE_1_ORGANISM -> organism(row, index, culture.isolate(1));
            case ISOLATE_1_SCREEN -> screen(row, index, culture.isolate(1));
            case ISOLATE_1_PHENOTYPES -> phenotypes(row, index, culture.isolate(1));
            case ISOLATE_2_ORGANISM -> organism(row, index, culture.isolate(2));
            case ISOLATE_2_SCREEN -> screen(row, index, culture.isolate(2));
            case ISOLATE_2_PHENOTYPES -> phenotypes(row, index, culture.isolate(2));
            case ISOLATE_3_ORGANISM -> organism(row, index, culture.isolate(3));
            case ISOLATE_3_SCREEN -> screen(row, index, culture.isolate(3));
            case ISOLATE_3_PHENOTYPES -> phenotypes(row, index, culture.isolate(3));
            case SYNTHETIC -> row.createCell(index).setCellValue(culture.synthetic());
        }
    }

    private void organism(Row row, int index, CultureExportRow.Isolate isolate) {
        if (isolate != null) {
            text(row, index, isolate.organism());
        }
    }

    private static void screen(Row row, int index, CultureExportRow.Isolate isolate) {
        if (isolate != null) {
            row.createCell(index).setCellValue(isolate.screenComplete());
        }
    }

    private void phenotypes(Row row, int index, CultureExportRow.Isolate isolate) {
        if (isolate != null && !isolate.phenotypesText().isEmpty()) {
            text(row, index, isolate.phenotypesText());
        }
    }

    @Override
    public void finish(CultureExportSummary content) throws IOException {
        finish(content.lines());
    }

    /** Writes these summary lines and completes the file (the summary's own lines in production; any in tests). */
    void finish(List<CultureExportSummary.Line> content) throws IOException {
        text(summary.createRow(0), 0, CultureExportSummary.TITLE).setCellStyle(header);
        text(summary.createRow(1), 0, CultureExportSummary.SYNTHETIC_NOTICE).setCellStyle(header);
        Row headers = summary.createRow(3);
        text(headers, 0, "Item").setCellStyle(header);
        text(headers, 1, "Value").setCellStyle(header);
        int index = 4;
        for (CultureExportSummary.Line line : content) {
            Row row = summary.createRow(index++);
            if (line.kind() == CultureExportSummary.Kind.NOTE) {
                top(row, 0, line.label());
                note(row, 1, (String) line.value());
                // Streamed rows are never measured again: the height is set for the wrapped lines (Excel and
                // LibreOffice keep an explicit height).
                row.setHeightInPoints(height((String) line.value(), NOTE_CHARS_PER_LINE));
            } else {
                text(row, 0, line.label());
                summaryValue(row, line);
            }
        }
        summary.setColumnWidth(0, 60 * 256);
        summary.setColumnWidth(1, SUMMARY_VALUE_WIDTH * 256);
        workbook.write(out);
        out.flush();
    }

    private void summaryValue(Row row, CultureExportSummary.Line line) {
        Object value = line.value();
        switch (line.kind()) {
            case TEXT -> text(row, 1, (String) value);
            case NOTE -> note(row, 1, (String) value);
            case COUNT -> number(row, 1, ((Long) value).doubleValue(), whole);
            case PERCENT -> number(row, 1, (Double) value, percent);
            case DATE -> {
                Cell cell = row.createCell(1);
                cell.setCellValue((LocalDate) value);
                cell.setCellStyle(date);
            }
            case DATE_TIME -> time(row, 1, (LocalDateTime) value);
        }
    }

    /** A wrapped, top-aligned text cell (formula-guarded): the shared note styles, none per cell. */
    private Cell note(Row row, int index, String value) {
        Cell cell = row.createCell(index);
        cell.setCellValue(value);
        cell.setCellStyle(TextCells.needsGuard(value) ? guardedNote : note);
        return cell;
    }

    /** A top-aligned text cell beside a wrapped one, so the row reads from its top (formula-guarded). */
    private Cell top(Row row, int index, String value) {
        Cell cell = row.createCell(index);
        cell.setCellValue(value);
        cell.setCellStyle(TextCells.needsGuard(value) ? guardedNote : noteLabel);
        return cell;
    }

    /** ceil(length / chars per line) lines of the default font, at least one. */
    static float height(String value, int charsPerLine) {
        int lines = (int) Math.ceil(value.length() / (double) charsPerLine);
        return Math.max(1, lines) * LINE_HEIGHT_POINTS;
    }

    private Cell text(Row row, int index, String value) {
        Cell cell = row.createCell(index);
        if (value != null) {
            cell.setCellValue(value);
            cell.setCellStyle(TextCells.needsGuard(value) ? guardedText : text);
        }
        return cell;
    }

    private static void number(Row row, int index, double value, CellStyle style) {
        Cell cell = row.createCell(index);
        cell.setCellValue(value);
        cell.setCellStyle(style);
    }

    private void time(Row row, int index, LocalDateTime value) {
        if (value != null) {
            Cell cell = row.createCell(index);
            cell.setCellValue(value);
            cell.setCellStyle(dateTime);
        }
    }

    @Override
    public void close() throws IOException {
        try {
            workbook.dispose();
        } finally {
            workbook.close();
        }
    }
}
