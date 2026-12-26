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
 * The CSV culture export (plan S3b.12), written like the S3.1 CSV ({@link CsvExportWriter}, unchanged): UTF-8 with a
 * byte order mark, RFC 4180 quoting and CRLF line ends, a header row and one record per culture with the columns of
 * {@link CultureColumn}. No summary. Times as ISO 8601 with the Guyana offset, booleans {@code true}/{@code false}, text
 * through the formula guard of {@link TextCells}. A culture's missing isolates leave their three cells empty.
 */
final class CultureCsvWriter implements CultureFileWriter {

    private final Writer writer;
    private CSVPrinter printer;

    CultureCsvWriter(OutputStream out) {
        this.writer = new OutputStreamWriter(out, StandardCharsets.UTF_8);
    }

    @Override
    public void begin(CultureExportSummary.Heading heading) throws IOException {
        writer.write(CsvExportWriter.BYTE_ORDER_MARK);
        printer = new CSVPrinter(writer, CSVFormat.RFC4180);
        List<String> headers = new ArrayList<>();
        for (CultureColumn column : CultureColumn.values()) {
            headers.add(TextCells.csv(column.header()));
        }
        printer.printRecord(headers);
    }

    @Override
    public void row(CultureExportRow row) throws IOException {
        List<String> fields = new ArrayList<>(CultureColumn.values().length);
        for (CultureColumn column : CultureColumn.values()) {
            fields.add(field(column, row));
        }
        printer.printRecord(fields);
    }

    private static String field(CultureColumn column, CultureExportRow row) {
        return switch (column) {
            case ROW -> Long.toString(row.row());
            case FACILITY_CODE -> TextCells.csv(row.facilityCode());
            case FACILITY -> TextCells.csv(row.facilityName());
            case SPECIMEN -> TextCells.csv(row.specimen());
            case CULTURE_RESULT -> TextCells.csv(row.category());
            case RECEIVED_AT -> TextCells.csv(row.receivedAt());
            case ENTERED_AT -> TextCells.csv(row.enteredAt());
            case SEX -> TextCells.csv(row.sex());
            case ISOLATE_1_ORGANISM -> organism(row.isolate(1));
            case ISOLATE_1_SCREEN -> screen(row.isolate(1));
            case ISOLATE_1_PHENOTYPES -> phenotypes(row.isolate(1));
            case ISOLATE_2_ORGANISM -> organism(row.isolate(2));
            case ISOLATE_2_SCREEN -> screen(row.isolate(2));
            case ISOLATE_2_PHENOTYPES -> phenotypes(row.isolate(2));
            case ISOLATE_3_ORGANISM -> organism(row.isolate(3));
            case ISOLATE_3_SCREEN -> screen(row.isolate(3));
            case ISOLATE_3_PHENOTYPES -> phenotypes(row.isolate(3));
            case SYNTHETIC -> Boolean.toString(row.synthetic());
        };
    }

    private static String organism(CultureExportRow.Isolate isolate) {
        return isolate == null ? "" : TextCells.csv(isolate.organism());
    }

    private static String screen(CultureExportRow.Isolate isolate) {
        return isolate == null ? "" : Boolean.toString(isolate.screenComplete());
    }

    private static String phenotypes(CultureExportRow.Isolate isolate) {
        return isolate == null ? "" : TextCells.csv(isolate.phenotypesText());
    }

    @Override
    public void finish(CultureExportSummary summary) throws IOException {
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
