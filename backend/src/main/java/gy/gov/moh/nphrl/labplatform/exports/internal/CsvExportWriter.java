package gy.gov.moh.nphrl.labplatform.exports.internal;

import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;

/**
 * The CSV export (plan S3.1): UTF-8 with a byte order mark (so spreadsheets detect the encoding), RFC 4180 quoting and
 * CRLF line ends (Commons CSV), a header row and one record per result with the columns of {@link ExportColumn}. No
 * summary. Numbers are written with a decimal point and no grouping, times as ISO 8601 with the Guyana offset, text
 * through the formula guard of {@link TextCells}.
 */
final class CsvExportWriter implements ExportFileWriter {

    static final char BYTE_ORDER_MARK = '﻿';

    private final Writer writer;
    private CSVPrinter printer;

    CsvExportWriter(OutputStream out) {
        this.writer = new OutputStreamWriter(out, StandardCharsets.UTF_8);
    }

    @Override
    public void begin(ExportSummary.Heading heading) throws IOException {
        writer.write(BYTE_ORDER_MARK);
        printer = new CSVPrinter(writer, CSVFormat.RFC4180);
        List<String> headers = new ArrayList<>();
        for (ExportColumn column : ExportColumn.values()) {
            headers.add(TextCells.csv(column.header()));
        }
        printer.printRecord(headers);
    }

    @Override
    public void row(ExportRow row) throws IOException {
        List<String> fields = new ArrayList<>(ExportColumn.values().length);
        for (ExportColumn column : ExportColumn.values()) {
            fields.add(field(column, row));
        }
        printer.printRecord(fields);
    }

    private static String field(ExportColumn column, ExportRow row) {
        return switch (column) {
            case ROW -> Long.toString(row.row());
            case TEST_CODE -> TextCells.csv(row.testCode());
            case TEST -> TextCells.csv(row.testName());
            case VALUE -> row.value() == null ? "" : row.value().toPlainString();
            case UNIT -> TextCells.csv(row.unit());
            case INTERPRETATION -> TextCells.csv(row.interpretation());
            case FLAGS -> TextCells.csv(row.flagsText());
            case PRIORITY -> TextCells.csv(row.priority());
            case COLLECTED_AT -> TextCells.csv(row.collectedAt());
            case RECEIVED_AT -> TextCells.csv(row.receivedAt());
            case RELEASED_AT -> TextCells.csv(row.releasedAt());
            case TURNAROUND_HOURS ->
                row.turnaroundHours() == null ? "" : row.turnaroundHours().toPlainString();
            case REGION -> Integer.toString(row.region());
            case SEX -> TextCells.csv(row.sex());
            case AGE_BAND -> TextCells.csv(row.ageBand());
            case SYNTHETIC -> Boolean.toString(row.synthetic());
        };
    }

    @Override
    public void finish(ExportSummary summary) throws IOException {
        printer.flush();
    }

    @Override
    public void close() throws IOException {
        if (printer != null) {
            printer.close();
        } else {
            writer.close();
        }
    }
}
