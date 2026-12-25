package gy.gov.moh.nphrl.labplatform.exports.internal;

import java.io.IOException;
import java.io.OutputStream;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.DataFormat;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.xssf.streaming.SXSSFSheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;

/**
 * The Excel export (plan S3.1), written with Apache POI's streaming {@link SXSSFWorkbook} (only a window of rows is
 * kept in memory; earlier rows go to compressed temporary files, deleted by {@link #close()}). Three sheets:
 *
 * <ul>
 *   <li><i>Summary</i>: {@link ExportSummary#lines()} and the line "{@value ExportSummary#SYNTHETIC_NOTICE}";
 *   <li><i>Data</i>: a header row and one row per result, the columns of {@link ExportColumn};
 *   <li><i>Columns</i>: each column's meaning and unit or format.
 * </ul>
 *
 * <p>Numbers are numeric cells, times are date cells in Guyana local time with a date-and-time format, the synthetic
 * marker is a boolean cell; text cells that could start a formula carry Excel's leading-apostrophe marker
 * ({@link TextCells}). Strings are written inline (no shared strings table), so memory stays bounded.
 *
 * <p>S3.6 polish: a numeric test's value cell has a number format with the test's display decimals, so Excel shows
 * 0.90 and 11.30 as the app does while the cell stays a number; a qualitative test's numeric field keeps the General
 * format (its decimals belong to a form field, not to the test). The Summary's text values (its explanations and
 * notes) wrap within their column, top-aligned, in a row as tall as their lines, as in the culture workbook
 * ({@link CultureXlsxWriter}), and the Summary's columns have that workbook's widths.
 */
final class XlsxExportWriter implements ExportFileWriter {

    static final String SUMMARY_SHEET = "Summary";
    static final String DATA_SHEET = "Data";
    static final String COLUMNS_SHEET = "Columns";

    static final String TITLE = "Laboratory results export";

    static final String DATE_TIME_FORMAT = "yyyy-mm-dd hh:mm:ss";
    static final String DATE_FORMAT = "yyyy-mm-dd";

    /** Width of the Summary sheet's label column, in characters (the culture workbook's). */
    static final int SUMMARY_LABEL_WIDTH = 60;

    /** Rows kept in memory per sheet before earlier ones are flushed to the temporary file. */
    private static final int WINDOW = 200;

    private final OutputStream out;
    private final SXSSFWorkbook workbook;
    private final SXSSFSheet summary;
    private final SXSSFSheet data;
    private final SXSSFSheet columns;
    private final DataFormat formats;
    private final CellStyle header;
    private final CellStyle text;
    private final CellStyle guardedText;
    private final CellStyle note;
    private final CellStyle guardedNote;
    private final CellStyle noteLabel;
    private final CellStyle dateTime;
    private final CellStyle date;
    private final CellStyle hours2;
    private final CellStyle hours1;
    private final CellStyle percent;
    private final CellStyle whole;

    /** Value cell styles by display decimals (0 to 6), created once each. */
    private final Map<Integer, CellStyle> values = new HashMap<>();

    XlsxExportWriter(OutputStream out) {
        this.out = out;
        this.workbook = new SXSSFWorkbook(WINDOW);
        workbook.setCompressTempFiles(true);
        this.summary = workbook.createSheet(SUMMARY_SHEET);
        this.data = workbook.createSheet(DATA_SHEET);
        this.columns = workbook.createSheet(COLUMNS_SHEET);
        this.formats = workbook.createDataFormat();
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
        this.dateTime = style(formats, DATE_TIME_FORMAT);
        this.date = style(formats, DATE_FORMAT);
        this.hours2 = style(formats, "0.00");
        this.hours1 = style(formats, "0.0");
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

    /** The number format of a value with {@code decimals} decimals: {@code 0}, {@code 0.0}, {@code 0.00}, .... */
    static String valueFormat(int decimals) {
        return decimals == 0 ? "0" : "0." + "0".repeat(decimals);
    }

    private CellStyle style(DataFormat formats, String format) {
        CellStyle style = workbook.createCellStyle();
        style.setDataFormat(formats.getFormat(format));
        return style;
    }

    @Override
    public void begin(ExportSummary.Heading heading) {
        Row headers = data.createRow(0);
        ExportColumn[] all = ExportColumn.values();
        for (int i = 0; i < all.length; i++) {
            Cell cell = text(headers, i, all[i].header());
            cell.setCellStyle(header);
            data.setColumnWidth(i, width(all[i]) * 256);
        }
        data.createFreezePane(0, 1);

        Row columnHeaders = columns.createRow(0);
        text(columnHeaders, 0, "Column").setCellStyle(header);
        text(columnHeaders, 1, "Meaning").setCellStyle(header);
        text(columnHeaders, 2, "Unit or format").setCellStyle(header);
        for (int i = 0; i < all.length; i++) {
            Row row = columns.createRow(i + 1);
            text(row, 0, all[i].header());
            text(row, 1, all[i].meaning());
            text(row, 2, all[i].format());
        }
        columns.setColumnWidth(0, 20 * 256);
        columns.setColumnWidth(1, 90 * 256);
        columns.setColumnWidth(2, 60 * 256);
    }

    private static int width(ExportColumn column) {
        return switch (column) {
            case ROW, UNIT, PRIORITY, REGION, SEX -> 10;
            case COLLECTED_AT, RECEIVED_AT, RELEASED_AT -> 20;
            case TEST -> 28;
            default -> 16;
        };
    }

    @Override
    public void row(ExportRow result) {
        Row row = data.createRow(Math.toIntExact(result.row()));
        int i = 0;
        for (ExportColumn column : ExportColumn.values()) {
            write(row, i++, column, result);
        }
    }

    private void write(Row row, int index, ExportColumn column, ExportRow result) {
        switch (column) {
            case ROW -> number(row, index, result.row(), whole);
            case TEST_CODE -> text(row, index, result.testCode());
            case TEST -> text(row, index, result.testName());
            case VALUE -> {
                if (result.value() != null) {
                    Cell cell = row.createCell(index);
                    cell.setCellValue(result.value().doubleValue());
                    if (result.valueDecimals() != null) {
                        cell.setCellStyle(values.computeIfAbsent(
                                result.valueDecimals(), decimals -> style(formats, valueFormat(decimals))));
                    }
                }
            }
            case UNIT -> text(row, index, result.unit());
            case INTERPRETATION -> text(row, index, result.interpretation());
            case FLAGS -> text(row, index, result.flagsText());
            case PRIORITY -> text(row, index, result.priority());
            case COLLECTED_AT -> time(row, index, TextCells.excel(result.collectedAt()));
            case RECEIVED_AT -> time(row, index, TextCells.excel(result.receivedAt()));
            case RELEASED_AT -> time(row, index, TextCells.excel(result.releasedAt()));
            case TURNAROUND_HOURS -> {
                if (result.turnaroundHours() != null) {
                    number(row, index, result.turnaroundHours().doubleValue(), hours2);
                }
            }
            case REGION -> number(row, index, result.region(), whole);
            case SEX -> text(row, index, result.sex());
            case AGE_BAND -> text(row, index, result.ageBand());
            case SYNTHETIC -> row.createCell(index).setCellValue(result.synthetic());
        }
    }

    @Override
    public void finish(ExportSummary content) throws IOException {
        Row title = summary.createRow(0);
        text(title, 0, TITLE).setCellStyle(header);
        text(summary.createRow(1), 0, ExportSummary.SYNTHETIC_NOTICE).setCellStyle(header);
        Row headers = summary.createRow(3);
        text(headers, 0, "Item").setCellStyle(header);
        text(headers, 1, "Value").setCellStyle(header);
        int index = 4;
        for (ExportSummary.Line line : content.lines()) {
            Row row = summary.createRow(index++);
            if (line.kind() == ExportSummary.Kind.TEXT && line.value() != null) {
                top(row, 0, line.label());
                note(row, 1, (String) line.value());
                // Streamed rows are never measured again: the height is set for the wrapped lines.
                row.setHeightInPoints(
                        CultureXlsxWriter.height((String) line.value(), CultureXlsxWriter.NOTE_CHARS_PER_LINE));
            } else {
                text(row, 0, line.label());
                summaryValue(row, line);
            }
        }
        summary.setColumnWidth(0, SUMMARY_LABEL_WIDTH * 256);
        summary.setColumnWidth(1, CultureXlsxWriter.SUMMARY_VALUE_WIDTH * 256);
        workbook.write(out);
        out.flush();
    }

    private void summaryValue(Row row, ExportSummary.Line line) {
        Object value = line.value();
        switch (line.kind()) {
            case TEXT -> text(row, 1, (String) value);
            case COUNT -> number(row, 1, ((Long) value).doubleValue(), whole);
            case PERCENT -> number(row, 1, (Double) value, percent);
            case HOURS -> number(row, 1, (Double) value, hours1);
            case DATE -> {
                Cell cell = row.createCell(1);
                cell.setCellValue((LocalDate) value);
                cell.setCellStyle(date);
            }
            case DATE_TIME -> time(row, 1, (LocalDateTime) value);
        }
    }

    /** A wrapped, top-aligned text cell (formula-guarded). */
    private void note(Row row, int index, String value) {
        Cell cell = row.createCell(index);
        cell.setCellValue(value);
        cell.setCellStyle(TextCells.needsGuard(value) ? guardedNote : note);
    }

    /** A top-aligned text cell beside a wrapped one, so the row reads from its top (formula-guarded). */
    private void top(Row row, int index, String value) {
        Cell cell = row.createCell(index);
        cell.setCellValue(value);
        cell.setCellStyle(TextCells.needsGuard(value) ? guardedNote : noteLabel);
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
