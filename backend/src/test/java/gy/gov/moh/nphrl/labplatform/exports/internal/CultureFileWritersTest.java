package gy.gov.moh.nphrl.labplatform.exports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries;
import gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison.Window;
import gy.gov.moh.nphrl.labplatform.analytics.ReportingPeriods.Period;
import gy.gov.moh.nphrl.labplatform.exports.internal.CultureExportRow.Isolate;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The culture writers (plan S3b.12, A8; tests first), without a database: the formula guard on the two text cells that
 * come from configuration or the seed (facility name, organism name) in both formats, the pieces written again beside
 * the unchanged S3.1 writers (the CSV's byte order mark, the Excel date-and-time format), native Excel cells, empty
 * isolate cells, and the <i>Columns</i> sheet's six pinned phenotype meanings (D51).
 */
class CultureFileWritersTest {

    private static final Period PERIOD =
            new Period(null, Window.of(LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 8)));
    private static final CultureExportSummary.Heading HEADING = new CultureExportSummary.Heading(
            "micro", "Microbiology", null, PERIOD, Instant.parse("2026-11-09T12:00:00Z"));
    private static final Instant RECEIVED = Instant.parse("2026-11-03T13:30:00Z");
    private static final Instant ENTERED = Instant.parse("2026-11-04T15:45:10Z");

    private static final List<String> HEADERS =
            Arrays.stream(CultureColumn.values()).map(CultureColumn::header).toList();

    /** The six phenotype meanings, pinned verbatim (plan S3b.12, D51). */
    static final List<String> PHENOTYPE_MEANINGS = List.of(
            "ESBL: extended-spectrum beta-lactamase",
            "CRE: carbapenemase or carbapenem resistance (carbapenem-resistant Enterobacterales)",
            "MBL: metallo-beta-lactamase",
            "MRSA: methicillin-resistant Staphylococcus aureus",
            "VRE: vancomycin-resistant enterococcus",
            "ICR: inducible clindamycin resistance");

    @Test
    void theColumnsAreTheDocumentedListInFileOrder() {
        assertThat(HEADERS)
                .containsExactly(
                        "Row",
                        "Facility code",
                        "Facility",
                        "Specimen",
                        "Culture result",
                        "Received",
                        "Entered",
                        "Sex",
                        "Isolate 1 organism",
                        "Isolate 1 screen complete",
                        "Isolate 1 phenotypes",
                        "Isolate 2 organism",
                        "Isolate 2 screen complete",
                        "Isolate 2 phenotypes",
                        "Isolate 3 organism",
                        "Isolate 3 screen complete",
                        "Isolate 3 phenotypes",
                        "Synthetic");
        assertThat(CultureColumn.PHENOTYPE_MEANINGS.stream()
                        .map(CultureColumn.CodeMeaning::meaning)
                        .toList())
                .containsExactlyElementsOf(PHENOTYPE_MEANINGS);
    }

    @ParameterizedTest
    @ValueSource(strings = {"=1+1", "+cmd", "-2", "@SUM(A1)", "\tlead", "\rlead", "   =indented", " \t@spaced"})
    void formulaTextInAFacilityOrOrganismNameIsGuardedInTheCsv(String hostile) throws IOException {
        List<CSVRecord> records = csv(row(hostile, hostile));

        CSVRecord data = records.get(1);
        assertThat(data.get(CultureColumn.FACILITY.ordinal())).isEqualTo("'" + hostile);
        assertThat(data.get(CultureColumn.ISOLATE_1_ORGANISM.ordinal())).isEqualTo("'" + hostile);
        assertThat(data.get(CultureColumn.FACILITY_CODE.ordinal())).isEqualTo("DEMO-B");
    }

    @ParameterizedTest
    @ValueSource(strings = {"=1+1", "+cmd", "-2", "@SUM(A1)", "\tlead", "\rlead", "   =indented", " \t@spaced"})
    void formulaTextInAFacilityOrOrganismNameIsAQuotePrefixedTextCellInExcel(String hostile) throws IOException {
        try (Workbook workbook = xlsx(row(hostile, hostile))) {
            Row data = workbook.getSheet("Data").getRow(1);
            for (CultureColumn column : List.of(CultureColumn.FACILITY, CultureColumn.ISOLATE_1_ORGANISM)) {
                Cell cell = data.getCell(column.ordinal());
                assertThat(cell.getCellType()).as(column.name()).isEqualTo(CellType.STRING);
                assertThat(cell.getStringCellValue()).isEqualTo(hostile);
                assertThat(cell.getCellStyle().getQuotePrefixed()).isTrue();
            }
        }
    }

    @Test
    void realNamesPassUnchanged() throws IOException {
        CultureExportRow row = row("Demo Hospital B (made-up)", "Klebsiella pneumoniae");

        CSVRecord data = csv(row).get(1);
        assertThat(data.get(CultureColumn.FACILITY.ordinal())).isEqualTo("Demo Hospital B (made-up)");
        assertThat(data.get(CultureColumn.ISOLATE_1_ORGANISM.ordinal())).isEqualTo("Klebsiella pneumoniae");
        try (Workbook workbook = xlsx(row)) {
            Cell facility = workbook.getSheet("Data").getRow(1).getCell(CultureColumn.FACILITY.ordinal());
            assertThat(facility.getCellStyle().getQuotePrefixed()).isFalse();
        }
    }

    /** The CSV is written as S3.1's: the same byte order mark, RFC 4180 with CRLF, ISO 8601 times with the offset. */
    @Test
    void theCsvStartsWithTheS31ByteOrderMarkAndWritesTimesBooleansAndEmptyIsolates() throws IOException {
        byte[] bytes = bytes(ExportFormat.CSV, row("Demo Hospital B (made-up)", "Klebsiella pneumoniae"));

        String text = new String(bytes, StandardCharsets.UTF_8);
        assertThat(text.charAt(0)).isEqualTo(CsvExportWriter.BYTE_ORDER_MARK);
        assertThat(text).contains("\r\n");
        List<CSVRecord> records = parse(bytes);
        assertThat(records.getFirst().toList()).containsExactlyElementsOf(HEADERS);
        CSVRecord data = records.get(1);
        assertThat(data.get(CultureColumn.ROW.ordinal())).isEqualTo("1");
        assertThat(data.get(CultureColumn.RECEIVED_AT.ordinal())).isEqualTo("2026-11-03T09:30:00-04:00");
        assertThat(data.get(CultureColumn.ENTERED_AT.ordinal())).isEqualTo("2026-11-04T11:45:10-04:00");
        assertThat(data.get(CultureColumn.ISOLATE_1_SCREEN.ordinal())).isEqualTo("true");
        assertThat(data.get(CultureColumn.ISOLATE_1_PHENOTYPES.ordinal())).isEqualTo("ESBL;CRE");
        assertThat(data.get(CultureColumn.ISOLATE_2_ORGANISM.ordinal())).isEqualTo("Escherichia coli");
        assertThat(data.get(CultureColumn.ISOLATE_2_SCREEN.ordinal())).isEqualTo("false");
        assertThat(data.get(CultureColumn.ISOLATE_2_PHENOTYPES.ordinal())).isEmpty();
        assertThat(data.get(CultureColumn.ISOLATE_3_ORGANISM.ordinal())).isEmpty();
        assertThat(data.get(CultureColumn.ISOLATE_3_SCREEN.ordinal())).isEmpty();
        assertThat(data.get(CultureColumn.ISOLATE_3_PHENOTYPES.ordinal())).isEmpty();
        assertThat(data.get(CultureColumn.SYNTHETIC.ordinal())).isEqualTo("true");
    }

    /** Native cells, the S3.1 date-and-time format, and no cell at all for an isolate the culture does not have. */
    @Test
    void theWorkbookHasNativeCellsAndTheS31DateTimeFormat() throws IOException {
        try (Workbook workbook = xlsx(row("Demo Hospital B (made-up)", "Klebsiella pneumoniae"))) {
            assertThat(sheetNames(workbook)).containsExactly("Summary", "Data", "Columns");
            Row data = workbook.getSheet("Data").getRow(1);
            Cell number = data.getCell(CultureColumn.ROW.ordinal());
            assertThat(number.getCellType()).isEqualTo(CellType.NUMERIC);
            assertThat(number.getNumericCellValue()).isEqualTo(1.0);
            Cell received = data.getCell(CultureColumn.RECEIVED_AT.ordinal());
            assertThat(DateUtil.isCellDateFormatted(received)).isTrue();
            assertThat(received.getCellStyle().getDataFormatString()).isEqualTo(XlsxExportWriter.DATE_TIME_FORMAT);
            assertThat(received.getLocalDateTimeCellValue()).isEqualTo(LocalDateTime.of(2026, 11, 3, 9, 30));
            assertThat(data.getCell(CultureColumn.ENTERED_AT.ordinal()).getLocalDateTimeCellValue())
                    .isEqualTo(LocalDateTime.of(2026, 11, 4, 11, 45, 10));
            assertThat(data.getCell(CultureColumn.ISOLATE_1_SCREEN.ordinal()).getCellType())
                    .isEqualTo(CellType.BOOLEAN);
            assertThat(data.getCell(CultureColumn.ISOLATE_2_SCREEN.ordinal()).getBooleanCellValue())
                    .isFalse();
            assertThat(data.getCell(CultureColumn.SYNTHETIC.ordinal()).getBooleanCellValue())
                    .isTrue();
            assertThat(data.getCell(CultureColumn.ISOLATE_2_PHENOTYPES.ordinal()))
                    .isNull();
            for (CultureColumn column : List.of(
                    CultureColumn.ISOLATE_3_ORGANISM,
                    CultureColumn.ISOLATE_3_SCREEN,
                    CultureColumn.ISOLATE_3_PHENOTYPES)) {
                assertThat(data.getCell(column.ordinal())).as(column.name()).isNull();
            }
        }
    }

    /** D51 (A7, part 1): each pinned phenotype meaning appears exactly once in the whole workbook, in its cell. */
    @Test
    void eachPhenotypeMeaningAppearsExactlyOnceInTheColumnsSheet() throws IOException {
        try (Workbook workbook = xlsx(row("Demo Hospital B (made-up)", "Klebsiella pneumoniae"))) {
            List<String> everything = new ArrayList<>();
            for (Sheet sheet : workbook) {
                for (Row row : sheet) {
                    for (Cell cell : row) {
                        if (cell.getCellType() == CellType.STRING) {
                            everything.add(sheet.getSheetName() + "|" + cell.getStringCellValue());
                        }
                    }
                }
            }
            for (String meaning : PHENOTYPE_MEANINGS) {
                assertThat(everything.stream().filter(text -> text.contains(meaning)))
                        .as(meaning)
                        .containsExactly("Columns|" + meaning);
            }
        }
    }

    /**
     * Browser review S3b.12: the Summary's long explanations and notes wrap within their column, top-aligned, in a row
     * tall enough for their lines; short values keep the plain text style; the synthetic notice has its full stop.
     */
    @Test
    void theSummarysExplanationsWrapAndShortValuesDoNot() throws IOException {
        try (Workbook workbook = xlsx(row("Demo Hospital B (made-up)", "Klebsiella pneumoniae"))) {
            Sheet summary = workbook.getSheet("Summary");
            assertThat(summary.getRow(1).getCell(0).getStringCellValue())
                    .isEqualTo("Synthetic data, not for clinical use.");
            for (String label : List.of(
                    "Cultures included", "Resistance figures, how they are counted", "Resistance figures, minimum")) {
                Row row = summaryRow(summary, label);
                Cell value = row.getCell(1);
                assertThat(value.getCellType()).as(label).isEqualTo(CellType.STRING);
                assertThat(value.getCellStyle().getWrapText()).as(label).isTrue();
                assertThat(value.getCellStyle().getVerticalAlignment())
                        .as(label)
                        .isEqualTo(org.apache.poi.ss.usermodel.VerticalAlignment.TOP);
                assertThat(row.getCell(0).getCellStyle().getVerticalAlignment())
                        .as(label + " (its label)")
                        .isEqualTo(org.apache.poi.ss.usermodel.VerticalAlignment.TOP);
            }
            Row howCounted = summaryRow(summary, "Resistance figures, how they are counted");
            assertThat(howCounted.getHeightInPoints())
                    .as("tall enough for the wrapped lines of about 400 characters")
                    .isGreaterThanOrEqualTo(6 * 15f);
            for (String label : List.of("Department", "Facility", "Rows", "Cultures received")) {
                assertThat(summaryRow(summary, label).getCell(1).getCellStyle().getWrapText())
                        .as(label)
                        .isFalse();
            }
            assertThat(summary.getColumnWidth(1)).isEqualTo(CultureXlsxWriter.SUMMARY_VALUE_WIDTH * 256);
        }
    }

    /**
     * Browser review S3b.12: the organism columns' meaning says what "Other organism (not on this list)" means for a
     * reader outside the laboratory; the cell value keeps the form's label, and the CSV (no column descriptions) is
     * unchanged.
     */
    @Test
    void theOrganismColumnsSayWhatOtherOrganismMeans() throws IOException {
        String sentence =
                "\"Other organism (not on this list)\" means an organism that is not on the laboratory's entry form list.";
        for (CultureColumn column : List.of(
                CultureColumn.ISOLATE_1_ORGANISM, CultureColumn.ISOLATE_2_ORGANISM, CultureColumn.ISOLATE_3_ORGANISM)) {
            assertThat(column.meaning()).as(column.name()).endsWith(sentence);
        }
        try (Workbook workbook = xlsx(row("Demo Hospital B (made-up)", "Other organism (not on this list)"))) {
            assertThat(workbook.getSheet("Data")
                            .getRow(1)
                            .getCell(CultureColumn.ISOLATE_1_ORGANISM.ordinal())
                            .getStringCellValue())
                    .isEqualTo("Other organism (not on this list)");
            List<String> columns = new ArrayList<>();
            for (Row row : workbook.getSheet("Columns")) {
                Cell meaning = row.getCell(1);
                if (meaning != null && meaning.getStringCellValue().contains(sentence)) {
                    columns.add(row.getCell(0).getStringCellValue());
                    // Code review round 3: the long meaning wraps in a row tall enough to show it.
                    assertThat(meaning.getCellStyle().getWrapText()).isTrue();
                    assertThat(meaning.getCellStyle().getVerticalAlignment()).isEqualTo(VerticalAlignment.TOP);
                    assertThat(row.getCell(0).getCellStyle().getVerticalAlignment())
                            .isEqualTo(VerticalAlignment.TOP);
                    assertThat(row.getCell(2).getCellStyle().getVerticalAlignment())
                            .isEqualTo(VerticalAlignment.TOP);
                    assertThat(row.getHeightInPoints()).isGreaterThan(CultureXlsxWriter.LINE_HEIGHT_POINTS);
                }
            }
            assertThat(columns).containsExactly("Isolate 1 organism", "Isolate 2 organism", "Isolate 3 organism");
            Row sex = columnsRow(workbook.getSheet("Columns"), "Sex");
            assertThat(sex.getCell(1).getCellStyle().getWrapText()).isTrue();
            assertThat(sex.getHeightInPoints())
                    .as("a short meaning stays one line high")
                    .isEqualTo(CultureXlsxWriter.LINE_HEIGHT_POINTS);
        }
        assertThat(new String(
                        bytes(ExportFormat.CSV, row("Demo Hospital B (made-up)", "Klebsiella pneumoniae")),
                        StandardCharsets.UTF_8))
                .doesNotContain(sentence);
    }

    /**
     * Code review round 3: a note that could start a formula is still guarded (quote prefix) and still wraps. No
     * summary constant starts with such a character, so the lines are given to the writer directly.
     */
    @Test
    void aNoteStartingWithAFormulaCharacterIsQuotePrefixedAndStillWraps() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (CultureXlsxWriter writer = new CultureXlsxWriter(out)) {
            writer.begin(HEADING);
            writer.finish(List.of(
                    new CultureExportSummary.Line("Hostile note", CultureExportSummary.Kind.NOTE, "=1+1 then text"),
                    new CultureExportSummary.Line(
                            "Plain note", CultureExportSummary.Kind.NOTE, "Plain explanation text")));
        }
        try (Workbook workbook = new XSSFWorkbook(new ByteArrayInputStream(out.toByteArray()))) {
            Cell hostile =
                    summaryRow(workbook.getSheet("Summary"), "Hostile note").getCell(1);
            assertThat(hostile.getCellType()).isEqualTo(CellType.STRING);
            assertThat(hostile.getStringCellValue()).isEqualTo("=1+1 then text");
            assertThat(hostile.getCellStyle().getQuotePrefixed()).isTrue();
            assertThat(hostile.getCellStyle().getWrapText()).isTrue();
            assertThat(hostile.getCellStyle().getVerticalAlignment()).isEqualTo(VerticalAlignment.TOP);
            Cell plain = summaryRow(workbook.getSheet("Summary"), "Plain note").getCell(1);
            assertThat(plain.getCellStyle().getQuotePrefixed()).isFalse();
            assertThat(plain.getCellStyle().getWrapText()).isTrue();
        }
    }

    private static Row columnsRow(Sheet columns, String header) {
        for (Row row : columns) {
            Cell cell = row.getCell(0);
            if (cell != null && cell.getStringCellValue().equals(header)) {
                return row;
            }
        }
        throw new AssertionError("no Columns row " + header);
    }

    private static Row summaryRow(Sheet summary, String label) {
        for (Row row : summary) {
            Cell cell = row.getCell(0);
            if (cell != null
                    && cell.getCellType() == CellType.STRING
                    && cell.getStringCellValue().equals(label)) {
                return row;
            }
        }
        throw new AssertionError("no Summary line " + label);
    }

    // ---- helpers ----

    /** A culture at DEMO-B with two isolates: the named organism (ESBL and CRE) and an unscreened E. coli. */
    private static CultureExportRow row(String facilityName, String organism) {
        return new CultureExportRow(
                1,
                "DEMO-B",
                facilityName,
                "BLOOD",
                "ORGANISM_ISOLATED",
                RECEIVED,
                ENTERED,
                "F",
                List.of(
                        new Isolate(organism, true, List.of("ESBL", "CRE")),
                        new Isolate("Escherichia coli", false, List.of())),
                true);
    }

    private static byte[] bytes(ExportFormat format, CultureExportRow row) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (CultureFileWriter writer = new CultureWriters().open(format, out)) {
            writer.begin(HEADING);
            writer.row(row);
            writer.finish(new CultureExportSummary(HEADING, 1, summary()));
        }
        return out.toByteArray();
    }

    private static List<CSVRecord> csv(CultureExportRow row) throws IOException {
        return parse(bytes(ExportFormat.CSV, row));
    }

    private static List<CSVRecord> parse(byte[] bytes) throws IOException {
        try (CSVParser parser = CSVParser.parse(
                new InputStreamReader(new ByteArrayInputStream(bytes, 3, bytes.length - 3), StandardCharsets.UTF_8),
                CSVFormat.RFC4180)) {
            return parser.getRecords();
        }
    }

    private static Workbook xlsx(CultureExportRow row) throws IOException {
        return new XSSFWorkbook(new ByteArrayInputStream(bytes(ExportFormat.XLSX, row)));
    }

    private static List<String> sheetNames(Workbook workbook) {
        List<String> names = new ArrayList<>();
        workbook.forEach(sheet -> names.add(sheet.getSheetName()));
        return names;
    }

    private static AmrSummaries.Summary summary() {
        return new AmrSummaries.Summary(List.of(
                new AmrSummaries.Kpi(
                        "amr.cultures",
                        "Cultures",
                        null,
                        new AmrSummaries.Count(1, List.of(new AmrSummaries.Category("ORGANISM_ISOLATED", 1))),
                        null,
                        null),
                new AmrSummaries.Kpi(
                        "amr.priority_resistance",
                        "Priority resistance",
                        null,
                        null,
                        null,
                        List.of(
                                new AmrSummaries.Phenotype("ESBL", 0, 1, 0, null, null, null, true),
                                new AmrSummaries.Phenotype("CRE", 0, 1, 0, null, null, null, true),
                                new AmrSummaries.Phenotype("MRSA", 0, 0, 0, null, null, null, true)))));
    }
}
