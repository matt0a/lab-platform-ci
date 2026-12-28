package gy.gov.moh.nphrl.labplatform.exports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import gy.gov.moh.nphrl.labplatform.SamplesAndResultsApiSupport;
import gy.gov.moh.nphrl.labplatform.analytics.WilsonInterval;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.util.DefaultTempFileCreationStrategy;
import org.apache.poi.util.TempFile;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * {@code GET /api/v1/exports/{format}} (plan S3.1), through the real API on PostgreSQL 17: permissions and department
 * isolation, both formats parsed back, Guyana day boundaries, the identifier scan, formula prefixes, the empty range, the
 * row limit (set to {@value #MAX_ROWS} here), the summary's consistency with its rows while the rollup listener is
 * paused and with the dashboard afterwards, and the audit row.
 *
 * <p>Its own context (a spy on {@link ExportWriters} for the failure injected mid-file, and a small row limit). Rows
 * accumulate across tests, so every test works in Guyana days of its own ({@link #nextWindow()}), far from any other
 * data; fixtures are written with plain SQL, except where the rollup listener must run.
 */
@TestPropertySource(
        properties = {
            "labplatform.exports.max-rows=" + ExportsIT.MAX_ROWS,
            // The paused listener waits on its key's lock while a test holds it.
            "labplatform.rollups.lock-timeout=PT60S"
        })
@ExtendWith(OutputCaptureExtension.class)
class ExportsIT extends SamplesAndResultsApiSupport {

    static final int MAX_ROWS = 30;

    private static final ZoneId GUYANA = ZoneId.of("America/Guyana");
    private static final String EXPORTS = "/api/v1/exports/";
    private static final Duration WAIT = Duration.ofSeconds(45);
    private static final AtomicInteger NEXT_WINDOW = new AtomicInteger();
    private static final AtomicInteger NEXT_ACCESSION = new AtomicInteger();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String ACCESSION_DAY = "%06d".formatted(RANDOM.nextInt(1_000_000));
    private static final String FREE_TEXT = "Free text sentinel, never exported";
    private static final String ATTRIBUTE_TEXT = "Attribute sentinel, never exported";
    private static final String CORRECTIVE_ACTION_TEXT = "Corrective action sentinel: recalibrated, never exported";

    private static final List<String> HEADERS =
            Arrays.stream(ExportColumn.values()).map(ExportColumn::header).toList();

    @MockitoSpyBean
    private ExportWriters writers;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private ExportSlots slots;

    /** Where POI writes the Excel exports' temporary files in this test (privacy review S3.1). */
    private static Path poiTemp;

    /** POI's temporary files counted when {@link FailingWriter} failed. */
    private static final AtomicInteger tempFilesAtFailure = new AtomicInteger(-1);

    @BeforeAll
    static void poiTemporaryFilesInADirectoryOfTheirOwn() throws IOException {
        poiTemp = Files.createTempDirectory("exports-it-poi");
        TempFile.setTempFileCreationStrategy(new DefaultTempFileCreationStrategy(poiTemp.toFile()));
    }

    @AfterAll
    static void poiTemporaryFilesBackToTheDefault() {
        TempFile.setTempFileCreationStrategy(new DefaultTempFileCreationStrategy());
    }

    /** Every request gives its export slot back, whatever its answer (privacy review S3.1). */
    @AfterEach
    void everySlotIsFreeAgain() {
        assertThat(slots.available()).isEqualTo(Integer.parseInt(ExportProperties.DEFAULT_MAX_CONCURRENT));
        assertThat(slots.activeUsers()).isZero();
    }

    // ---- permissions and isolation ----

    @ParameterizedTest
    @ValueSource(strings = {"csv", "xlsx"})
    void dataEntryIsRefusedInEveryDepartment(String format) throws Exception {
        long audits = exportAudits();
        LocalDate day = nextWindow();

        for (String user : List.of(HAEM_CHEM_ENTRY, SEROLOGY_ENTRY)) {
            for (String department : List.of("haem-chem", "serology")) {
                assertThat(export(user, format, department, day, day)
                                .getResponse()
                                .getStatus())
                        .as("%s exporting %s", user, department)
                        .isEqualTo(403);
            }
        }
        assertThat(exportAudits()).isEqualTo(audits);
    }

    @Test
    void aLabHeadCannotExportAnotherDepartment() throws Exception {
        LocalDate day = nextWindow();
        store(Fixture.numeric(HAEM_CHEM, "glucose", at(day, 9), "5.1"));
        long audits = exportAudits();

        MvcResult serologyHead = export(SEROLOGY_HEAD, "csv", "haem-chem", day, day);
        MvcResult haemChemHead = export(HAEM_CHEM_HEAD, "xlsx", "serology", day, day);

        assertThat(serologyHead.getResponse().getStatus()).isEqualTo(403);
        assertThat(serologyHead.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(serologyHead.getResponse().getContentAsString()).doesNotContain("5.1");
        assertThat(haemChemHead.getResponse().getStatus()).isEqualTo(403);
        assertThat(exportAudits()).isEqualTo(audits);
    }

    @Test
    void anExportHoldsExactlyItsDepartmentsRowsReleasedOrNotForEveryPermittedUser() throws Exception {
        LocalDate day = nextWindow();
        store(
                Fixture.numeric(HAEM_CHEM, "glucose", at(day, 8), "101.1"),
                Fixture.numeric(HAEM_CHEM, "glucose", at(day, 9), "102.2"),
                Fixture.numeric(HAEM_CHEM, "creatinine", at(day.plusDays(1), 10), "103"),
                Fixture.qualitative(SEROLOGY, "dengue_ns1", at(day, 9), "POS"),
                Fixture.qualitative(SEROLOGY, "hiv_screen", at(day.plusDays(1), 11), "NON_REACTIVE"),
                // Not released yet: exported too, as the dashboard counts it (S3.1 amended).
                Fixture.numeric(HAEM_CHEM, "glucose", at(day, 10), "104.4").unreleased(),
                Fixture.qualitative(SEROLOGY, "syphilis_rpr", at(day, 12), "REACTIVE")
                        .unreleased(),
                // The day after the period.
                Fixture.numeric(HAEM_CHEM, "glucose", at(day.plusDays(2), 10), "105.5"));

        List<String> haemChem = List.of("glucose|101.1", "glucose|102.2", "glucose|104.4", "creatinine|103");
        // Stored results of the retired Dengue NS1 and HIV screen tests (S2.15) are exported like any other.
        List<String> serology = List.of("dengue_ns1|POS", "syphilis_rpr|REACTIVE", "hiv_screen|NON_REACTIVE");
        for (String user : List.of(HAEM_CHEM_HEAD, DIRECTOR, ADMIN)) {
            assertThat(keys(csv(exportOk(user, "csv", "haem-chem", day, day.plusDays(1)))))
                    .as(user)
                    .containsExactlyElementsOf(haemChem);
            assertThat(keys(xlsxRows(exportOk(user, "xlsx", "haem-chem", day, day.plusDays(1)))))
                    .as(user)
                    .containsExactlyElementsOf(haemChem);
        }
        for (String user : List.of(SEROLOGY_HEAD, DIRECTOR)) {
            assertThat(keys(csv(exportOk(user, "csv", "serology", day, day.plusDays(1)))))
                    .as(user)
                    .containsExactlyElementsOf(serology);
            assertThat(keys(xlsxRows(exportOk(user, "xlsx", "serology", day, day.plusDays(1)))))
                    .as(user)
                    .containsExactlyElementsOf(serology);
        }
    }

    /**
     * Privacy review S3b.2, S3: a facility is optional on Haem/Chem and Serology samples, and the S3.1 exports never
     * carry it: no facility column in either format, and neither the code nor the name of the sample's facility anywhere
     * in the file, while the result itself is exported.
     */
    @Test
    void exportsNeverIncludeTheSamplesFacility() throws Exception {
        LocalDate day = nextWindow();
        Map<String, Object> sample = sampleBody("haem-chem");
        sample.put("receivedAt", at(day, 9).toString());
        sample.put("collectedAt", at(day, 8).toString());
        sample.put("facilityCode", "LHC");
        JsonNode registered = registerSample(HAEM_CHEM_ENTRY, sample);
        assertThat(registered.at("/facility/code").asString()).isEqualTo("LHC");
        enterResult(
                HAEM_CHEM_ENTRY,
                resultBody("haem-chem", registered.get("accessionNo").asString(), "glucose", 1, Map.of("value", 5.4)));

        assertThat(HEADERS)
                .noneMatch(header -> header.toLowerCase(java.util.Locale.ROOT).contains("facility"));
        assertThat(Arrays.stream(ExportColumn.values()).map(ExportColumn::name))
                .noneMatch(name -> name.contains("FACILITY"));

        MvcResult csvExport = exportOk(HAEM_CHEM_HEAD, "csv", "haem-chem", day, day);
        assertThat(keys(csv(csvExport))).containsExactly("glucose|5.4");
        String csvText = new String(csvExport.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        assertThat(csvText).doesNotContain("LHC").doesNotContain("Linden");

        MvcResult xlsxExport = exportOk(HAEM_CHEM_HEAD, "xlsx", "haem-chem", day, day);
        assertThat(keys(xlsxRows(xlsxExport))).containsExactly("glucose|5.4");
        List<String> cells = new ArrayList<>();
        try (Workbook workbook = workbook(xlsxExport)) {
            for (Sheet sheet : workbook) {
                for (Row row : sheet) {
                    for (Cell cell : row) {
                        cells.add(FORMATTER.formatCellValue(cell));
                    }
                }
            }
        }
        assertThat(cells).isNotEmpty().noneMatch(text -> text.contains("LHC") || text.contains("Linden"));
    }

    @Test
    void unknownFormatOrDepartmentIs404AndInvalidParametersAre400() throws Exception {
        LocalDate day = nextWindow();
        long audits = exportAudits();

        assertThat(export(DIRECTOR, "docx", "haem-chem", day, day).getResponse().getStatus())
                .isEqualTo(404);
        assertThat(export(DIRECTOR, "csv", "microbiology", day, day)
                        .getResponse()
                        .getStatus())
                .isEqualTo(404);

        MvcResult noDepartment = getAs(DIRECTOR, EXPORTS + "csv?range=30d");
        assertThat(noDepartment.getResponse().getStatus()).isEqualTo(400);
        assertThat(fields(json(noDepartment))).containsExactly("department");

        MvcResult badPeriod = getAs(DIRECTOR, EXPORTS + "csv?department=haem-chem&from=2026-11-10&to=2026-11-01");
        assertThat(badPeriod.getResponse().getStatus()).isEqualTo(400);
        assertThat(fields(json(badPeriod))).containsExactly("to");

        MvcResult both = getAs(DIRECTOR, EXPORTS + "csv?department=haem-chem&range=7d&from=2026-11-01&to=2026-11-02");
        assertThat(both.getResponse().getStatus()).isEqualTo(400);
        assertThat(fields(json(both))).containsExactly("range");

        MvcResult tooLong = getAs(DIRECTOR, EXPORTS + "csv?department=haem-chem&from=2025-01-01&to=2026-01-02");
        assertThat(tooLong.getResponse().getStatus()).isEqualTo(400);
        assertThat(exportAudits()).isEqualTo(audits);
    }

    @Test
    void aPresetPeriodIsAccepted() throws Exception {
        MvcResult preset = getAs(DIRECTOR, EXPORTS + "csv?department=serology&range=7d");

        assertThat(preset.getResponse().getStatus()).isEqualTo(200);
        LocalDate today = LocalDate.now(GUYANA);
        assertThat(preset.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .contains("serology-" + today.minusDays(6) + "-" + today + ".csv");
    }

    // ---- CSV ----

    @Test
    void theCsvHasTheDocumentedColumnsFormsAndGuyanaDayBoundaries() throws Exception {
        LocalDate first = nextWindow();
        LocalDate last = first.plusDays(2);
        Instant firstMidnight = first.atStartOfDay(GUYANA).toInstant();
        Instant lastMinute = last.atTime(23, 59).atZone(GUYANA).toInstant();
        store(
                Fixture.numeric(HAEM_CHEM, "glucose", firstMidnight.minusSeconds(1), "201.1"),
                Fixture.numeric(HAEM_CHEM, "glucose", firstMidnight, "202.25", "HIGH")
                        .collected(firstMidnight.minusSeconds(1800))
                        .released(firstMidnight.plusSeconds(5400)),
                Fixture.numeric(HAEM_CHEM, "creatinine", lastMinute, "203"),
                Fixture.numeric(HAEM_CHEM, "glucose", at(last, 12), "202.75").unreleased(),
                Fixture.numeric(
                        HAEM_CHEM,
                        "glucose",
                        last.plusDays(1).atStartOfDay(GUYANA).toInstant(),
                        "204.4"));

        MvcResult result = exportOk(HAEM_CHEM_HEAD, "csv", "haem-chem", first, last);

        assertThat(result.getResponse().getContentType()).isEqualTo("text/csv;charset=UTF-8");
        assertThat(result.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .isEqualTo("attachment; filename=\"haem-chem-" + first + "-" + last + ".csv\"");
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        byte[] bytes = result.getResponse().getContentAsByteArray();
        assertThat(Arrays.copyOf(bytes, 3)).containsExactly(0xEF, 0xBB, 0xBF);
        assertThat(new String(bytes, StandardCharsets.UTF_8)).contains("\r\n");

        List<CSVRecord> records = csvRecords(result);
        assertThat(records.getFirst().toList()).containsExactlyElementsOf(HEADERS);
        List<CSVRecord> rows = records.subList(1, records.size());
        assertThat(rows).hasSize(3);

        CSVRecord midnight = rows.get(0);
        assertThat(midnight.get(column(ExportColumn.ROW))).isEqualTo("1");
        assertThat(midnight.get(column(ExportColumn.TEST_CODE))).isEqualTo("glucose");
        assertThat(midnight.get(column(ExportColumn.TEST))).isEqualTo("Glucose");
        assertThat(midnight.get(column(ExportColumn.VALUE))).isEqualTo("202.25");
        assertThat(midnight.get(column(ExportColumn.UNIT))).isEqualTo("mmol/L");
        assertThat(midnight.get(column(ExportColumn.INTERPRETATION))).isEmpty();
        assertThat(midnight.get(column(ExportColumn.FLAGS))).isEqualTo("HIGH");
        assertThat(midnight.get(column(ExportColumn.PRIORITY))).isEqualTo("ROUTINE");
        assertThat(midnight.get(column(ExportColumn.COLLECTED_AT))).isEqualTo(first.minusDays(1) + "T23:30:00-04:00");
        assertThat(midnight.get(column(ExportColumn.RECEIVED_AT))).isEqualTo(first + "T00:00:00-04:00");
        assertThat(midnight.get(column(ExportColumn.RELEASED_AT))).isEqualTo(first + "T01:30:00-04:00");
        assertThat(midnight.get(column(ExportColumn.TURNAROUND_HOURS))).isEqualTo("1.50");
        assertThat(midnight.get(column(ExportColumn.REGION))).isEqualTo("4");
        assertThat(midnight.get(column(ExportColumn.SEX))).isEqualTo("F");
        assertThat(midnight.get(column(ExportColumn.AGE_BAND))).isEqualTo("25-34");
        assertThat(midnight.get(column(ExportColumn.SYNTHETIC))).isEqualTo("true");

        CSVRecord unreleased = rows.get(1);
        assertThat(unreleased.get(column(ExportColumn.ROW))).isEqualTo("2");
        assertThat(unreleased.get(column(ExportColumn.VALUE))).isEqualTo("202.75");
        assertThat(unreleased.get(column(ExportColumn.RECEIVED_AT))).isEqualTo(last + "T12:00:00-04:00");
        assertThat(unreleased.get(column(ExportColumn.RELEASED_AT)))
                .as("not released yet")
                .isEmpty();
        assertThat(unreleased.get(column(ExportColumn.TURNAROUND_HOURS)))
                .as("not released yet")
                .isEmpty();

        CSVRecord lastMinuteRow = rows.get(2);
        assertThat(lastMinuteRow.get(column(ExportColumn.ROW))).isEqualTo("3");
        assertThat(lastMinuteRow.get(column(ExportColumn.VALUE))).isEqualTo("203");
        assertThat(lastMinuteRow.get(column(ExportColumn.RECEIVED_AT))).isEqualTo(last + "T23:59:00-04:00");
        assertThat(lastMinuteRow.get(column(ExportColumn.COLLECTED_AT))).isEmpty();
        assertThat(lastMinuteRow.get(column(ExportColumn.FLAGS))).isEmpty();
    }

    // ---- Excel ----

    @Test
    void theWorkbookHasSummaryDataAndColumnsWithNativeCellTypes() throws Exception {
        LocalDate first = nextWindow();
        LocalDate last = first.plusDays(1);
        Instant firstMidnight = first.atStartOfDay(GUYANA).toInstant();
        store(
                Fixture.numeric(HAEM_CHEM, "glucose", firstMidnight.minusSeconds(60), "301.1"),
                Fixture.numeric(HAEM_CHEM, "glucose", firstMidnight, "302.5", "HIGH")
                        .collected(firstMidnight.minusSeconds(1800))
                        .released(firstMidnight.plusSeconds(7200)),
                Fixture.numeric(HAEM_CHEM, "glucose", at(first, 12), "303.5").unreleased(),
                Fixture.numeric(
                        HAEM_CHEM, "wbc", last.atTime(23, 59).atZone(GUYANA).toInstant(), "6.8"),
                Fixture.numeric(
                        HAEM_CHEM, "wbc", last.plusDays(1).atStartOfDay(GUYANA).toInstant(), "6.9"));

        MvcResult result = exportOk(DIRECTOR, "xlsx", "haem-chem", first, last);

        assertThat(result.getResponse().getContentType()).isEqualTo(ExportFormat.XLSX_MEDIA_TYPE);
        assertThat(result.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .isEqualTo("attachment; filename=\"haem-chem-" + first + "-" + last + ".xlsx\"");
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        try (Workbook workbook = workbook(result)) {
            assertThat(workbook.getNumberOfSheets()).isEqualTo(3);
            assertThat(workbook.getSheetName(0)).isEqualTo("Summary");
            assertThat(workbook.getSheetName(1)).isEqualTo("Data");
            assertThat(workbook.getSheetName(2)).isEqualTo("Columns");

            Sheet data = workbook.getSheet("Data");
            assertThat(texts(data.getRow(0))).containsExactlyElementsOf(HEADERS);
            assertThat(data.getLastRowNum()).isEqualTo(3);
            Row row = data.getRow(1);
            assertNumeric(row.getCell(column(ExportColumn.ROW)), 1);
            assertNumeric(row.getCell(column(ExportColumn.VALUE)), 302.5);
            assertNumeric(row.getCell(column(ExportColumn.TURNAROUND_HOURS)), 2.0);
            assertNumeric(row.getCell(column(ExportColumn.REGION)), 4);
            assertDate(
                    row.getCell(column(ExportColumn.COLLECTED_AT)),
                    first.minusDays(1).atTime(23, 30));
            assertDate(row.getCell(column(ExportColumn.RECEIVED_AT)), first.atStartOfDay());
            assertDate(row.getCell(column(ExportColumn.RELEASED_AT)), first.atTime(2, 0));
            assertThat(row.getCell(column(ExportColumn.SYNTHETIC)).getCellType())
                    .isEqualTo(CellType.BOOLEAN);
            assertThat(row.getCell(column(ExportColumn.SYNTHETIC)).getBooleanCellValue())
                    .isTrue();
            assertThat(row.getCell(column(ExportColumn.FLAGS)).getStringCellValue())
                    .isEqualTo("HIGH");
            Row unreleased = data.getRow(2);
            assertNumeric(unreleased.getCell(column(ExportColumn.VALUE)), 303.5);
            assertDate(unreleased.getCell(column(ExportColumn.RECEIVED_AT)), first.atTime(12, 0));
            assertThat(unreleased.getCell(column(ExportColumn.RELEASED_AT)))
                    .as("not released yet: no cell")
                    .isNull();
            assertThat(unreleased.getCell(column(ExportColumn.TURNAROUND_HOURS)))
                    .as("not released yet: no cell")
                    .isNull();
            assertDate(data.getRow(3).getCell(column(ExportColumn.RECEIVED_AT)), last.atTime(23, 59));

            Map<String, Cell> summary = summary(workbook);
            assertThat(summary.get("Rows").getNumericCellValue()).isEqualTo(data.getLastRowNum());
            assertThat(summary.get("Tests completed").getNumericCellValue()).isEqualTo(3);
            assertThat(summary.get("Results included").getStringCellValue()).isEqualTo(ExportSummary.POPULATION);
            assertThat(summary.get("Turnaround time, results counted").getNumericCellValue())
                    .isEqualTo(2);
            assertThat(summary.get("Turnaround time, results not yet released (left out)")
                            .getNumericCellValue())
                    .isEqualTo(1);
            assertThat(summary.get("Turnaround time, note").getStringCellValue())
                    .isEqualTo(ExportSummary.TURNAROUND_NOTE);
            // S3.6 polish: the Summary's text values wrap, top-aligned, in rows as tall as their lines, as in the
            // culture workbook; numbers and dates do not.
            for (String label : List.of("Turnaround time, note", "Results included", "Department")) {
                Cell value = summary.get(label);
                assertThat(value.getCellStyle().getWrapText()).as(label).isTrue();
                assertThat(value.getCellStyle().getVerticalAlignment())
                        .as(label)
                        .isEqualTo(VerticalAlignment.TOP);
                assertThat(value.getRow().getCell(0).getCellStyle().getVerticalAlignment())
                        .as("%s: its label", label)
                        .isEqualTo(VerticalAlignment.TOP);
            }
            assertThat(summary.get("Turnaround time, note").getRow().getHeightInPoints())
                    .as("the turnaround note takes two lines")
                    .isEqualTo(2 * CultureXlsxWriter.LINE_HEIGHT_POINTS);
            assertThat(summary.get("Rows").getCellStyle().getWrapText()).isFalse();
            assertThat(workbook.getSheet("Summary").getColumnWidth(1))
                    .isEqualTo(CultureXlsxWriter.SUMMARY_VALUE_WIDTH * 256);
            assertThat(workbook.getSheet("Summary").getColumnWidth(0))
                    .isEqualTo(XlsxExportWriter.SUMMARY_LABEL_WIDTH * 256);
            assertThat(summary.get("Department").getStringCellValue()).isEqualTo("Haematology/Chemistry");
            assertThat(summary.get("First day (Guyana)")
                            .getLocalDateTimeCellValue()
                            .toLocalDate())
                    .isEqualTo(first);
            assertThat(summary.get("Last day (Guyana)")
                            .getLocalDateTimeCellValue()
                            .toLocalDate())
                    .isEqualTo(last);
            assertThat(DateUtil.isCellDateFormatted(summary.get("Generated at (Guyana time)")))
                    .isTrue();
            assertThat(allTexts(workbook.getSheet("Summary"))).contains(ExportSummary.SYNTHETIC_NOTICE);

            Sheet columns = workbook.getSheet("Columns");
            assertThat(columns.getLastRowNum()).isEqualTo(HEADERS.size());
            for (int i = 0; i < HEADERS.size(); i++) {
                assertThat(columns.getRow(i + 1).getCell(0).getStringCellValue())
                        .isEqualTo(HEADERS.get(i));
                assertThat(columns.getRow(i + 1).getCell(1).getStringCellValue())
                        .isNotBlank();
            }
        }
        assertThat(poiTempFiles())
                .as("no temporary file is left behind after an export")
                .isEmpty();
    }

    /**
     * S3.6 polish (S3.13 U1 browser review): a numeric test's value cell has a number format with the test's display
     * decimals, so Excel shows 0.90 and 11.30 as the app does, while the cell stays a number with the stored value.
     */
    @Test
    void valueCellsShowTheTestsDisplayDecimalsAndStayNumbers() throws Exception {
        LocalDate day = nextWindow();
        store(
                Fixture.numeric(HAEM_CHEM, "creatinine", at(day, 8), "0.9"),
                Fixture.numeric(HAEM_CHEM, "creatinine", at(day, 9), "11.3"),
                Fixture.numeric(HAEM_CHEM, "glucose", at(day, 10), "5.4"),
                Fixture.numeric(HAEM_CHEM, "glucose", at(day, 11), "5.46"));

        try (Workbook workbook = workbook(exportOk(HAEM_CHEM_HEAD, "xlsx", "haem-chem", day, day))) {
            Sheet data = workbook.getSheet("Data");
            assertThat(data.getLastRowNum()).isEqualTo(4);
            List<String> shown = new ArrayList<>();
            List<String> formats = new ArrayList<>();
            for (int i = 1; i <= 4; i++) {
                Cell value = data.getRow(i).getCell(column(ExportColumn.VALUE));
                assertThat(value.getCellType()).isEqualTo(CellType.NUMERIC);
                shown.add(FORMATTER.formatCellValue(value));
                formats.add(value.getCellStyle().getDataFormatString());
            }
            assertThat(formats).containsExactly("0.00", "0.00", "0.0", "0.0");
            assertThat(shown)
                    .as("as the app shows them (rounded for display only)")
                    .containsExactly("0.90", "11.30", "5.4", "5.5");
            assertThat(data.getRow(4).getCell(column(ExportColumn.VALUE)).getNumericCellValue())
                    .as("the cell keeps the stored value")
                    .isEqualTo(5.46);
        }
    }

    @Test
    void theSummaryIsComputedFromTheExportedRows() throws Exception {
        LocalDate day = nextWindow();
        Instant noon = at(day, 12);
        store(
                Fixture.qualitative(SEROLOGY, "dengue_ns1", noon, "POS").released(noon.plusSeconds(60 * 60)),
                Fixture.qualitative(SEROLOGY, "dengue_ns1", noon, "POS").released(noon.plusSeconds(2 * 60 * 60)),
                Fixture.qualitative(SEROLOGY, "dengue_ns1", noon, "NEG").released(noon.plusSeconds(3 * 60 * 60)),
                Fixture.qualitative(SEROLOGY, "dengue_ns1", noon, "EQV").released(noon.plusSeconds(4 * 60 * 60)),
                Fixture.qualitative(SEROLOGY, "hiv_screen", noon, "NON_REACTIVE")
                        .released(noon.plusSeconds(10 * 60 * 60)),
                // Not released yet: counts for volume and positivity, but has no turnaround (as the metrics).
                Fixture.qualitative(SEROLOGY, "dengue_ns1", noon, "NEG").unreleased());

        Map<String, Cell> summary = summary(workbook(exportOk(SEROLOGY_HEAD, "xlsx", "serology", day, day)));

        WilsonInterval dengue = WilsonInterval.of(2, 4);
        assertThat(summary.get("Results included").getStringCellValue()).isEqualTo(ExportSummary.POPULATION);
        assertThat(summary.get("Tests completed").getNumericCellValue()).isEqualTo(6);
        assertThat(summary.get("Turnaround time, results counted").getNumericCellValue())
                .isEqualTo(5);
        assertThat(summary.get("Turnaround time, results not yet released (left out)")
                        .getNumericCellValue())
                .isEqualTo(1);
        assertThat(summary.get("Positivity, Dengue NS1 antigen").getNumericCellValue())
                .isEqualTo(dengue.rate());
        assertThat(summary.get("Positivity, Dengue NS1 antigen, 95% interval, lower")
                        .getNumericCellValue())
                .isEqualTo(dengue.lower());
        assertThat(summary.get("Positivity, Dengue NS1 antigen, 95% interval, upper")
                        .getNumericCellValue())
                .isEqualTo(dengue.upper());
        assertThat(summary.get("Positivity, Dengue NS1 antigen, positive results")
                        .getNumericCellValue())
                .isEqualTo(2);
        assertThat(summary.get("Positivity, Dengue NS1 antigen, results counted")
                        .getNumericCellValue())
                .isEqualTo(4);
        assertThat(summary.get("Positivity, Dengue NS1 antigen, note").getStringCellValue())
                .isEqualTo(ExportSummary.LOW_CONFIDENCE_NOTE);
        assertThat(summary.get("Positivity, HIV screen").getNumericCellValue()).isEqualTo(0.0);
        assertThat(summary.get("Positivity, Syphilis RPR").getStringCellValue()).isEqualTo(ExportSummary.NO_TESTS);
        // S2.15: the rows above are of the retired Dengue NS1 and HIV screen tests (stored before they were retired):
        // they keep their names and rules; the tests offered now have their lines too, without tests here.
        assertThat(summary.get("Positivity, Dengue IgM ELISA").getStringCellValue())
                .isEqualTo(ExportSummary.NO_TESTS);
        assertThat(summary.get("Positivity, HIV rapid test").getStringCellValue())
                .isEqualTo(ExportSummary.NO_TESTS);
        // Durations 1, 2, 3, 4, 10 h: median 3 h; P90 at h = 3.6: 4 + 0.6 · 6 = 7.6 h.
        assertThat(summary.get("Median turnaround time (hours)").getNumericCellValue())
                .isCloseTo(3.0, within(1e-9));
        assertThat(summary.get("90th percentile turnaround time (hours)").getNumericCellValue())
                .isCloseTo(7.6, within(1e-9));
        assertThat(summary.get("Abnormal results").getNumericCellValue()).isEqualTo(0.0);
    }

    // ---- identifiers and formula injection ----

    @Test
    void noFileCellOrLogLineHoldsAnIdentifierUserOrFreeText(CapturedOutput output) throws Exception {
        LocalDate day = nextWindow();
        List<Stored> stored = store(
                Fixture.numeric(HAEM_CHEM, "glucose", at(day, 8), "7.7").withFreeText(),
                Fixture.numeric(HAEM_CHEM, "haemoglobin", at(day, 9), "12.5", "LOW")
                        .withFreeText(),
                Fixture.qualitative(SEROLOGY, "dengue_ns1", at(day, 10), "POS").withFreeText());
        // A corrective action of a run in the same department and day: QC text, never part of a results export.
        for (UUID department : List.of(HAEM_CHEM, SEROLOGY)) {
            UUID test = testId(department, department.equals(HAEM_CHEM) ? "glucose" : "dengue_ns1");
            UUID run = new gy.gov.moh.nphrl.labplatform.SqlFixtures(jdbc).qcRun(department, test, at(day, 7));
            jdbc.sql("""
                            INSERT INTO qc_corrective_action (id, department_id, test_definition_id, qc_run_id, action,
                                                              recorded_by, recorded_at)
                            VALUES (:id, :department, :test, :run, :action, :recordedBy, :recordedAt)
                            """)
                    .param("id", UUID.randomUUID())
                    .param("department", department)
                    .param("test", test)
                    .param("run", run)
                    .param("action", CORRECTIVE_ACTION_TEXT)
                    .param("recordedBy", userId(department.equals(HAEM_CHEM) ? HAEM_CHEM_HEAD : SEROLOGY_HEAD))
                    .param("recordedAt", utc(at(day, 7).plusSeconds(600)))
                    .update();
        }
        List<String> forbidden = new ArrayList<>(List.of(FREE_TEXT, ATTRIBUTE_TEXT, CORRECTIVE_ACTION_TEXT));
        for (Stored row : stored) {
            forbidden.addAll(List.of(
                    row.patientCode(),
                    row.accessionNo(),
                    row.resultId().toString(),
                    row.sampleId().toString(),
                    row.patientId().toString()));
        }
        for (String user : SEEDED_USERS) {
            forbidden.add(user);
            forbidden.add(userId(user).toString());
        }

        for (String department : List.of("haem-chem", "serology")) {
            MvcResult csv = exportOk(DIRECTOR, "csv", department, day, day);
            String text = csv.getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertThat(csvRecords(csv)).hasSizeGreaterThan(1);
            forbidden.forEach(value -> assertThat(text).doesNotContain(value));
            for (String header : List.of(HttpHeaders.CONTENT_DISPOSITION)) {
                String value = csv.getResponse().getHeader(header);
                forbidden.forEach(identifier -> assertThat(value).doesNotContain(identifier));
            }

            try (Workbook workbook = workbook(exportOk(DIRECTOR, "xlsx", department, day, day))) {
                List<String> cells = new ArrayList<>();
                for (Sheet sheet : workbook) {
                    cells.addAll(allTexts(sheet));
                }
                assertThat(cells).isNotEmpty();
                for (String cell : cells) {
                    forbidden.forEach(value -> assertThat(cell).doesNotContain(value));
                }
            }
        }
        for (Stored row : stored) {
            assertThat(output.getAll()).doesNotContain(row.patientCode()).doesNotContain(row.accessionNo());
        }
    }

    @Test
    void textStartingWithAFormulaCharacterIsGuardedInBothFormats() throws Exception {
        LocalDate day = nextWindow();
        List<String> names = List.of(
                "=1+1", "+1 test", "-1 test", "@A1 test", "\tTab test", "\rReturn test", "  =2+2 spaced", "\n@A2 test");
        List<Fixture> fixtures = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            String code = newTest(HAEM_CHEM, names.get(i), i == 0 ? "=U" : "mmol/L");
            fixtures.add(Fixture.numeric(HAEM_CHEM, code, at(day, 8).plusSeconds(i), "1." + i));
        }
        fixtures.add(Fixture.numeric(HAEM_CHEM, "glucose", at(day, 9), "5.0"));
        store(fixtures.toArray(Fixture[]::new));

        List<CSVRecord> rows = csv(exportOk(DIRECTOR, "csv", "haem-chem", day, day));
        assertThat(rows).hasSize(names.size() + 1);
        for (int i = 0; i < names.size(); i++) {
            assertThat(rows.get(i).get(column(ExportColumn.TEST)))
                    .as("CSV name %d", i)
                    .isEqualTo("'" + names.get(i));
        }
        assertThat(rows.get(0).get(column(ExportColumn.UNIT))).isEqualTo("'=U");
        assertThat(rows.get(names.size()).get(column(ExportColumn.TEST))).isEqualTo("Glucose");

        try (Workbook workbook = workbook(exportOk(DIRECTOR, "xlsx", "haem-chem", day, day))) {
            Sheet data = workbook.getSheet("Data");
            for (int i = 0; i < names.size(); i++) {
                Cell name = data.getRow(i + 1).getCell(column(ExportColumn.TEST));
                assertThat(name.getCellType()).as("Excel name %d", i).isEqualTo(CellType.STRING);
                assertThat(name.getStringCellValue()).isEqualTo(names.get(i));
                assertThat(name.getCellStyle().getQuotePrefixed())
                        .as("Excel name %d is marked with the leading apostrophe", i)
                        .isTrue();
            }
            Cell unit = data.getRow(1).getCell(column(ExportColumn.UNIT));
            assertThat(unit.getCellType()).isEqualTo(CellType.STRING);
            assertThat(unit.getCellStyle().getQuotePrefixed()).isTrue();
            Cell plain = data.getRow(names.size() + 1).getCell(column(ExportColumn.TEST));
            assertThat(plain.getStringCellValue()).isEqualTo("Glucose");
            assertThat(plain.getCellStyle().getQuotePrefixed()).isFalse();
        }
    }

    // ---- empty range and the row limit ----

    @Test
    void anEmptyRangeGivesHeadersOnlyAndNoTestsForUndefinedFigures() throws Exception {
        LocalDate day = nextWindow();

        List<CSVRecord> records = csvRecords(exportOk(SEROLOGY_HEAD, "csv", "serology", day, day.plusDays(6)));
        assertThat(records).hasSize(1);
        assertThat(records.getFirst().toList()).containsExactlyElementsOf(HEADERS);

        try (Workbook workbook = workbook(exportOk(SEROLOGY_HEAD, "xlsx", "serology", day, day.plusDays(6)))) {
            assertThat(workbook.getSheet("Data").getLastRowNum()).isZero();
            Map<String, Cell> summary = summary(workbook);
            assertThat(summary.get("Rows").getNumericCellValue()).isZero();
            assertThat(summary.get("Tests completed").getNumericCellValue()).isZero();
            assertThat(summary.get("Days").getNumericCellValue()).isEqualTo(7);
            List<String> undefined = new ArrayList<>(List.of(
                    "Abnormal results", "Median turnaround time (hours)", "90th percentile turnaround time (hours)"));
            for (String test : List.of("Dengue IgM ELISA", "HIV rapid test", "Syphilis RPR")) {
                undefined.add("Positivity, " + test);
                undefined.add("Positivity, " + test + ", 95% interval, lower");
                undefined.add("Positivity, " + test + ", 95% interval, upper");
            }
            for (String label : undefined) {
                assertThat(summary).as(label).containsKey(label);
                assertThat(summary.get(label).getCellType()).as(label).isEqualTo(CellType.STRING);
                assertThat(summary.get(label).getStringCellValue()).as(label).isEqualTo(ExportSummary.NO_TESTS);
            }
            // S2.15: a retired test without rows in the file is not a current figure: no lines at all.
            assertThat(summary.keySet())
                    .noneMatch(label -> label.startsWith("Positivity, Dengue NS1 antigen"))
                    .noneMatch(label -> label.startsWith("Positivity, HIV screen"));
        }
    }

    @Test
    void exactlyAtTheLimitIsExportedAndOneMoreIs422WithNoFileAndNoAudit() throws Exception {
        LocalDate day = nextWindow();
        Fixture[] full = new Fixture[MAX_ROWS];
        for (int i = 0; i < MAX_ROWS; i++) {
            full[i] = Fixture.numeric(HAEM_CHEM, "glucose", at(day, 8).plusSeconds(i), "5." + i);
        }
        store(full);

        assertThat(csv(exportOk(DIRECTOR, "csv", "haem-chem", day, day))).hasSize(MAX_ROWS);
        try (Workbook workbook = workbook(exportOk(DIRECTOR, "xlsx", "haem-chem", day, day))) {
            assertThat(workbook.getSheet("Data").getLastRowNum()).isEqualTo(MAX_ROWS);
        }

        store(Fixture.numeric(HAEM_CHEM, "glucose", at(day, 20), "6.0"));
        long audits = exportAudits();
        for (String format : List.of("csv", "xlsx")) {
            MvcResult over = export(DIRECTOR, format, "haem-chem", day, day);
            assertThat(over.getResponse().getStatus()).isEqualTo(422);
            assertThat(over.getResponse().getContentType()).startsWith("application/problem+json");
            assertThat(over.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                    .isNull();
            JsonNode problem = json(over);
            assertThat(problem.get("detail").asString()).isEqualTo("Choose a shorter time range.");
            assertThat(problem.get("maxRows").asInt()).isEqualTo(MAX_ROWS);
        }
        assertThat(exportAudits()).isEqualTo(audits);
    }

    // ---- one snapshot (Codex S3.1 round 1) ----

    /**
     * A result committed after the export counted its rows, before it reads them, is not in that export: the rows, the
     * summary and the audit row all keep the count's snapshot, also when the new result would have taken the export
     * over the row limit. The writer is opened after the count, so pausing there holds the export at that point.
     */
    @ParameterizedTest
    @ValueSource(strings = {"csv", "xlsx"})
    void aResultCommittedAfterTheCountIsNotInThatExportEvenAtTheLimit(String format) throws Exception {
        LocalDate day = nextWindow();
        Fixture[] full = new Fixture[MAX_ROWS];
        for (int i = 0; i < MAX_ROWS; i++) {
            full[i] = Fixture.numeric(HAEM_CHEM, "glucose", at(day, 8).plusSeconds(i), "5." + i);
        }
        store(full);
        CountDownLatch paused = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        doAnswer(invocation -> {
                    paused.countDown();
                    assertThat(resume.await(60, TimeUnit.SECONDS)).isTrue();
                    return invocation.callRealMethod();
                })
                .when(writers)
                .open(any(), any());
        long audits = exportAudits();

        MvcResult result;
        ExecutorService thread = Executors.newSingleThreadExecutor();
        try {
            Future<MvcResult> export = thread.submit(() -> export(DIRECTOR, format, "haem-chem", day, day));
            assertThat(paused.await(30, TimeUnit.SECONDS)).isTrue();
            // Committed now, received earlier than every other row: it would be row 1, and one over the limit.
            store(Fixture.numeric(HAEM_CHEM, "glucose", at(day, 7), "9.99"));
            resume.countDown();
            result = export.get(60, TimeUnit.SECONDS);
        } finally {
            resume.countDown();
            thread.shutdownNow();
        }

        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(200);
        List<String> keys = format.equals("csv") ? keys(csv(result)) : keys(xlsxRows(result));
        assertThat(keys).hasSize(MAX_ROWS).doesNotContain("glucose|9.99");
        if (format.equals("xlsx")) {
            Map<String, Cell> summary = summary(workbook(result));
            assertThat(summary.get("Rows").getNumericCellValue()).isEqualTo(MAX_ROWS);
            assertThat(summary.get("Tests completed").getNumericCellValue()).isEqualTo(MAX_ROWS);
        }
        assertThat(exportAudits()).isEqualTo(audits + 1);
        assertThat(lastExportAuditRowCount()).isEqualTo(MAX_ROWS);

        // A new export sees the committed result: one over the limit now.
        Mockito.reset(writers);
        assertThat(export(DIRECTOR, format, "haem-chem", day, day).getResponse().getStatus())
                .isEqualTo(422);
    }

    // ---- concurrent exports (privacy review S3.1) ----

    @Test
    void aThirdExportAtTheSameTimeIs503WithRetryAfterAndNothingWritten() throws Exception {
        LocalDate day = nextWindow();
        store(
                Fixture.numeric(HAEM_CHEM, "glucose", at(day, 8), "5.5"),
                Fixture.qualitative(SEROLOGY, "dengue_ns1", at(day, 9), "POS"));
        CountDownLatch bothPaused = new CountDownLatch(2);
        CountDownLatch resume = new CountDownLatch(1);
        doAnswer(invocation -> {
                    bothPaused.countDown();
                    assertThat(resume.await(60, TimeUnit.SECONDS)).isTrue();
                    return invocation.callRealMethod();
                })
                .when(writers)
                .open(any(), any());
        long audits = exportAudits();

        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Future<MvcResult> first = threads.submit(() -> export(DIRECTOR, "csv", "haem-chem", day, day));
            Future<MvcResult> second = threads.submit(() -> export(HAEM_CHEM_HEAD, "xlsx", "haem-chem", day, day));
            assertThat(bothPaused.await(30, TimeUnit.SECONDS)).isTrue();
            assertThat(slots.available()).isZero();

            MvcResult third = export(SEROLOGY_HEAD, "csv", "serology", day, day);

            assertThat(third.getResponse().getStatus()).isEqualTo(503);
            assertThat(third.getResponse().getContentType()).startsWith("application/problem+json");
            assertThat(third.getResponse().getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("5");
            assertThat(third.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                    .isNull();
            JsonNode problem = json(third);
            assertThat(problem.get("title").asString()).isEqualTo(ExportProblems.BUSY_TITLE);
            assertThat(problem.get("detail").asString())
                    .isEqualTo("Another export is being prepared. Try again in a moment.");
            assertThat(exportAudits())
                    .as("nothing recorded for the refused export")
                    .isEqualTo(audits);

            resume.countDown();
            assertThat(first.get(60, TimeUnit.SECONDS).getResponse().getStatus())
                    .isEqualTo(200);
            assertThat(second.get(60, TimeUnit.SECONDS).getResponse().getStatus())
                    .isEqualTo(200);
        } finally {
            resume.countDown();
            threads.shutdownNow();
        }
        assertThat(exportAudits()).isEqualTo(audits + 2);

        // The slots are free again: the refused export now succeeds.
        Mockito.reset(writers);
        assertThat(keys(csv(exportOk(SEROLOGY_HEAD, "csv", "serology", day, day))))
                .containsExactly("dengue_ns1|POS");
    }

    /** Security review S3.1: one export per user at a time, so one user cannot take every slot. */
    @Test
    void aSecondExportByTheSameUserWhileTheFirstIsGeneratedIs503() throws Exception {
        LocalDate day = nextWindow();
        store(Fixture.numeric(HAEM_CHEM, "glucose", at(day, 8), "6.6"));
        CountDownLatch paused = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        doAnswer(invocation -> {
                    paused.countDown();
                    assertThat(resume.await(60, TimeUnit.SECONDS)).isTrue();
                    return invocation.callRealMethod();
                })
                .when(writers)
                .open(any(), any());
        long audits = exportAudits();

        ExecutorService thread = Executors.newSingleThreadExecutor();
        try {
            Future<MvcResult> first = thread.submit(() -> export(DIRECTOR, "xlsx", "haem-chem", day, day));
            assertThat(paused.await(30, TimeUnit.SECONDS)).isTrue();
            assertThat(slots.available()).as("a slot is still free").isEqualTo(1);

            MvcResult second = export(DIRECTOR, "csv", "serology", day, day);

            assertThat(second.getResponse().getStatus()).isEqualTo(503);
            assertThat(second.getResponse().getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("5");
            assertThat(json(second).get("detail").asString()).isEqualTo(ExportProblems.BUSY_DETAIL);
            assertThat(exportAudits()).isEqualTo(audits);

            resume.countDown();
            assertThat(first.get(60, TimeUnit.SECONDS).getResponse().getStatus())
                    .isEqualTo(200);
        } finally {
            resume.countDown();
            thread.shutdownNow();
        }
        assertThat(exportAudits()).isEqualTo(audits + 1);

        // The first export is complete: the same user may export again.
        Mockito.reset(writers);
        exportOk(DIRECTOR, "csv", "serology", day, day);
    }

    // ---- consistency with the rollups ----

    @Test
    void withTheListenerPausedTheSummaryFollowsTheRowsThenEqualsTheDashboard() throws Exception {
        LocalDate day = nextWindow();
        // Released and unreleased results, flagged and not, of the key the listener recomputes (S3.1 amended): two not
        // released yet (one positive, one flagged negative) and a released, flagged negative one. Dengue IgM (S2.15):
        // entry through the API needs a test that is offered.
        store(
                Fixture.qualitative(SEROLOGY, "dengue_igm", at(day, 7), "POSITIVE")
                        .unreleased(),
                new Fixture(SEROLOGY, "dengue_igm", at(day, 7), null, null, "NEGATIVE", null, List.of("HIGH"), false),
                new Fixture(
                        SEROLOGY,
                        "dengue_igm",
                        at(day, 8),
                        null,
                        at(day, 8).plusSeconds(7200),
                        "NEGATIVE",
                        null,
                        List.of("LOW"),
                        false));
        UUID first = saveDengue(day, "POSITIVE", 9);
        UUID second = saveDengue(day, "NEGATIVE", 10);
        awaitDone(first);
        awaitDone(second);

        UUID late;
        try (HeldLock held = new HeldLock("rollup:" + SEROLOGY + ":" + testId(SEROLOGY, "dengue_igm") + ":" + day)) {
            late = saveDengue(day, "POSITIVE", 11);
            assertThat(projectionStatus(late)).isEqualTo("PENDING");

            try (Workbook workbook = workbook(exportOk(SEROLOGY_HEAD, "xlsx", "serology", day, day))) {
                Map<String, Cell> summary = summary(workbook);
                assertThat(workbook.getSheet("Data").getLastRowNum()).isEqualTo(6);
                assertThat(summary.get("Rows").getNumericCellValue()).isEqualTo(6);
                assertThat(summary.get("Tests completed").getNumericCellValue()).isEqualTo(6);
                assertThat(summary.get("Positivity, Dengue IgM ELISA, positive results")
                                .getNumericCellValue())
                        .isEqualTo(3);
            }
            // The dashboard still reads the rollups without the late result.
            assertThat(metricValue("results.volume", null, day).at("/count").asLong())
                    .isEqualTo(5);
        }
        awaitDone(late);

        try (Workbook workbook = workbook(exportOk(SEROLOGY_HEAD, "xlsx", "serology", day, day))) {
            Map<String, Cell> summary = summary(workbook);
            assertThat(summary.get("Tests completed").getNumericCellValue())
                    .isEqualTo(metricValue("results.volume", null, day)
                            .at("/count")
                            .asLong());
            JsonNode dashboard = dashboardKpi(day, "results.volume", null);
            assertThat(summary.get("Tests completed").getNumericCellValue())
                    .isEqualTo(dashboard.at("/count").asLong());
            assertThat(summary.get("Tests completed").getNumericCellValue()).isEqualTo(6);
            JsonNode abnormal = metricValue("results.abnormal_rate", null, day).at("/rate");
            assertThat(summary.get("Abnormal results, number").getNumericCellValue())
                    .isEqualTo(abnormal.get("numerator").asLong())
                    .isEqualTo(2);
            assertThat(summary.get("Tests completed").getNumericCellValue())
                    .isEqualTo(abnormal.get("denominator").asLong());
            assertThat(summary.get("Abnormal results").getNumericCellValue())
                    .isEqualTo(abnormal.get("rate").asDouble());
            for (String[] test : new String[][] {
                {"dengue_igm", "Dengue IgM ELISA"}, {"hiv_rapid", "HIV rapid test"}, {"syphilis_rpr", "Syphilis RPR"}
            }) {
                JsonNode rate =
                        metricValue("results.positivity_rate", test[0], day).at("/rate");
                String label = "Positivity, " + test[1];
                assertThat(summary.get(label + ", results counted").getNumericCellValue())
                        .as(label)
                        .isEqualTo(rate.get("denominator").asLong());
                assertThat(summary.get(label + ", positive results").getNumericCellValue())
                        .as(label)
                        .isEqualTo(rate.get("numerator").asLong());
                if (rate.get("rate").isNull()) {
                    assertThat(summary.get(label).getStringCellValue()).isEqualTo(ExportSummary.NO_TESTS);
                } else {
                    assertThat(summary.get(label).getNumericCellValue())
                            .isEqualTo(rate.get("rate").asDouble());
                    assertThat(summary.get(label + ", 95% interval, lower").getNumericCellValue())
                            .isEqualTo(rate.get("lower").asDouble());
                    assertThat(summary.get(label + ", 95% interval, upper").getNumericCellValue())
                            .isEqualTo(rate.get("upper").asDouble());
                }
            }
            JsonNode dengueKpi = dashboardKpi(day, "results.positivity_rate", "dengue_igm");
            assertThat(summary.get("Positivity, Dengue IgM ELISA").getNumericCellValue())
                    .isEqualTo(dengueKpi.at("/rate/rate").asDouble());
            assertThat(summary.get("Positivity, Dengue IgM ELISA, results counted")
                            .getNumericCellValue())
                    .as("POSITIVE, NEGATIVE, NEGATIVE, POSITIVE, NEGATIVE, POSITIVE: no exclusions")
                    .isEqualTo(6);
            assertThat(summary.keySet())
                    .as("no rows of the retired tests here (S2.15): no positivity lines for them")
                    .noneMatch(label -> label.startsWith("Positivity, Dengue NS1 antigen"))
                    .noneMatch(label -> label.startsWith("Positivity, HIV screen"));
            JsonNode turnaround = metricValue("results.tat_median", null, day).at("/duration");
            assertThat(summary.get("Turnaround time, results counted").getNumericCellValue())
                    .isEqualTo(turnaround.get("n").asLong())
                    .isEqualTo(4);
            assertThat(summary.get("Turnaround time, results not yet released (left out)")
                            .getNumericCellValue())
                    .isEqualTo(turnaround.get("unreleased").asLong())
                    .isEqualTo(2);
            double median = turnaround.get("minutes").asDouble();
            double p90 = metricValue("results.tat_p90", null, day)
                    .at("/duration/minutes")
                    .asDouble();
            assertThat(summary.get("Median turnaround time (hours)").getNumericCellValue() * 60)
                    .isCloseTo(median, within(1e-9 * Math.max(1, median)));
            assertThat(summary.get("90th percentile turnaround time (hours)").getNumericCellValue() * 60)
                    .isCloseTo(p90, within(1e-9 * Math.max(1, p90)));
        }
    }

    // ---- audit ----

    @Test
    void aSuccessfulExportIsAuditedOnceWithoutContent() throws Exception {
        LocalDate day = nextWindow();
        List<Stored> stored = store(
                Fixture.numeric(HAEM_CHEM, "glucose", at(day, 8), "8.8"),
                Fixture.numeric(HAEM_CHEM, "glucose", at(day, 9), "9.9"));
        long audits = exportAudits();

        exportOk(HAEM_CHEM_HEAD, "xlsx", "haem-chem", day, day.plusDays(1));

        assertThat(exportAudits()).isEqualTo(audits + 1);
        Map<String, Object> row = jdbc.sql("""
                        SELECT actor_id, entity_type, entity_id, department_id, CAST(diff AS text) AS diff
                          FROM audit_event WHERE action = 'EXPORT_CREATED' ORDER BY occurred_at DESC, id DESC LIMIT 1
                        """).query().singleRow();
        assertThat(row.get("actor_id")).isEqualTo(userId(HAEM_CHEM_HEAD));
        assertThat(row.get("entity_type")).isEqualTo("EXPORT");
        assertThat(row.get("entity_id")).isNull();
        assertThat(row.get("department_id")).isEqualTo(HAEM_CHEM);
        JsonNode diff = jsonMapper.readTree((String) row.get("diff"));
        assertThat(diff.propertyNames())
                .containsExactlyInAnyOrder("format", "preset", "firstDay", "lastDay", "rowCount");
        assertThat(diff.get("format").asString()).isEqualTo("xlsx");
        assertThat(diff.get("preset").isNull()).isTrue();
        assertThat(diff.get("firstDay").asString()).isEqualTo(day.toString());
        assertThat(diff.get("lastDay").asString()).isEqualTo(day.plusDays(1).toString());
        assertThat(diff.get("rowCount").asLong()).isEqualTo(2);
        String text = (String) row.get("diff");
        assertThat(text).doesNotContain("8.8").doesNotContain("9.9");
        stored.forEach(
                result -> assertThat(text).doesNotContain(result.patientCode()).doesNotContain(result.accessionNo()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"csv", "xlsx"})
    void aGenerationFailureMidFileGives500WithNoFileAndNoAudit(String format) throws Exception {
        LocalDate day = nextWindow();
        store(
                Fixture.numeric(HAEM_CHEM, "glucose", at(day, 8), "4.1"),
                Fixture.numeric(HAEM_CHEM, "glucose", at(day, 9), "4.2"),
                Fixture.numeric(HAEM_CHEM, "glucose", at(day, 10), "4.3"));
        AtomicBoolean closed = new AtomicBoolean();
        AtomicInteger written = new AtomicInteger();
        tempFilesAtFailure.set(-1);
        doAnswer(invocation -> new FailingWriter((ExportFileWriter) invocation.callRealMethod(), written, closed))
                .when(writers)
                .open(any(), any());
        long audits = exportAudits();

        MvcResult failed = export(DIRECTOR, format, "haem-chem", day, day);

        assertThat(failed.getResponse().getStatus()).isEqualTo(500);
        assertThat(failed.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(failed.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .isNull();
        assertThat(json(failed).get("title").asString()).isEqualTo(ExportProblems.FAILED_TITLE);
        assertThat(failed.getResponse().getContentAsString()).doesNotContain("4.1");
        assertThat(written.get()).as("rows written before the failure").isEqualTo(1);
        assertThat(closed).as("the writer was closed (temporary files deleted)").isTrue();
        assertThat(exportAudits()).isEqualTo(audits);
        if (format.equals("xlsx")) {
            assertThat(tempFilesAtFailure.get())
                    .as("POI wrote its temporary files where this test pointed it")
                    .isPositive();
        }
        assertThat(poiTempFiles())
                .as("no temporary file is left behind after a failure")
                .isEmpty();
    }

    /**
     * Delegates to a real writer and fails on the second data row, after the first was written; counts POI's temporary
     * files at that moment.
     */
    private static final class FailingWriter implements ExportFileWriter {

        private final ExportFileWriter real;
        private final AtomicInteger written;
        private final AtomicBoolean closed;

        FailingWriter(ExportFileWriter real, AtomicInteger written, AtomicBoolean closed) {
            this.real = real;
            this.written = written;
            this.closed = closed;
        }

        @Override
        public void begin(ExportSummary.Heading heading) throws IOException {
            real.begin(heading);
        }

        @Override
        public void row(ExportRow row) throws IOException {
            if (row.row() == 2) {
                tempFilesAtFailure.set(poiTempFiles().size());
                throw new IllegalStateException("injected failure mid-file");
            }
            real.row(row);
            written.incrementAndGet();
        }

        @Override
        public void finish(ExportSummary summary) throws IOException {
            real.finish(summary);
        }

        @Override
        public void close() throws IOException {
            closed.set(true);
            real.close();
        }
    }

    // ---- inconsistent data (Codex S3.1 round 2) ----

    /** Data the foreign keys forbid, written with them switched off to prove the export's own safeguards. */
    enum Inconsistency {
        /** A Haem/Chem result whose sample belongs to Serology: fails the per-row {@code sample_in_scope} check. */
        CROSS_DEPARTMENT_SAMPLE,
        /** A Haem/Chem result whose sample does not exist: the rows (joined) fall one short of the count. */
        MISSING_SAMPLE
    }

    /**
     * A row the foreign keys forbid fails the whole export, after valid rows were already written to the file: 500, no
     * attachment and none of the buffered data, no audit row, and every export slot and per-user hold released. The
     * broken row is written in a transaction of its own with {@code session_replication_role = replica} (the foreign key
     * triggers off, for that transaction only), on a Guyana day no other test reads, and deleted again before the test
     * ends, so no other test ever sees it.
     */
    @ParameterizedTest
    @CsvSource({
        "csv, CROSS_DEPARTMENT_SAMPLE",
        "xlsx, CROSS_DEPARTMENT_SAMPLE",
        "csv, MISSING_SAMPLE",
        "xlsx, MISSING_SAMPLE"
    })
    void anInconsistentRowFailsTheWholeExportWithNothingSentOrAudited(String format, Inconsistency inconsistency)
            throws Exception {
        LocalDate day = nextWindow();
        store(
                Fixture.numeric(HAEM_CHEM, "glucose", at(day, 8), "7.11"),
                Fixture.numeric(HAEM_CHEM, "glucose", at(day, 9), "7.22"));
        UUID serologySample = store(Fixture.qualitative(SEROLOGY, "dengue_ns1", at(day, 7), "POS"))
                .getFirst()
                .sampleId();
        UUID sample = inconsistency == Inconsistency.CROSS_DEPARTMENT_SAMPLE ? serologySample : UUID.randomUUID();
        // Received after the valid rows, so they are written to the file before the broken one is met.
        UUID broken = resultWithoutForeignKeys(sample, at(day, 10));
        AtomicInteger written = new AtomicInteger();
        AtomicBoolean closed = new AtomicBoolean();
        doAnswer(invocation -> new CountingWriter((ExportFileWriter) invocation.callRealMethod(), written, closed))
                .when(writers)
                .open(any(), any());
        long audits = exportAudits();
        try {
            MvcResult failed = export(HAEM_CHEM_HEAD, format, "haem-chem", day, day);

            assertThat(failed.getResponse().getStatus()).isEqualTo(500);
            assertThat(failed.getResponse().getContentType()).startsWith("application/problem+json");
            assertThat(failed.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                    .isNull();
            assertThat(json(failed).get("title").asString()).isEqualTo(ExportProblems.FAILED_TITLE);
            assertThat(failed.getResponse().getContentAsString())
                    .doesNotContain("7.11")
                    .doesNotContain("7.22")
                    .doesNotContain("Glucose");
            assertThat(written.get())
                    .as("valid rows written before the failure")
                    .isEqualTo(2);
            assertThat(closed).as("the writer was closed").isTrue();
            assertThat(exportAudits()).as("no audit row").isEqualTo(audits);
            assertThat(slots.available()).isEqualTo(Integer.parseInt(ExportProperties.DEFAULT_MAX_CONCURRENT));
            assertThat(slots.activeUsers()).isZero();
            assertThat(poiTempFiles()).isEmpty();
        } finally {
            jdbc.sql("DELETE FROM result WHERE id = :id").param("id", broken).update();
        }

        // With the broken row gone, the same export succeeds: the failure was that row alone.
        Mockito.reset(writers);
        assertThat(keys(csv(exportOk(HAEM_CHEM_HEAD, "csv", "haem-chem", day, day))))
                .containsExactly("glucose|7.11", "glucose|7.22");
    }

    /** A Haem/Chem glucose result of {@code sampleId}, written with the foreign key triggers off; returns its id. */
    private UUID resultWithoutForeignKeys(UUID sampleId, Instant receivedAt) {
        UUID test = testId(HAEM_CHEM, "glucose");
        UUID schema = jdbc.sql("SELECT current_form_schema_id FROM test_definition WHERE id = :id")
                .param("id", test)
                .query(UUID.class)
                .single();
        UUID id = UUID.randomUUID();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            // Transaction-local: the next transaction on this pooled connection has the triggers on again.
            jdbc.sql("SET LOCAL session_replication_role = replica").update();
            jdbc.sql("""
                            INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                                received_at, value_numeric, status, entered_by, entered_at, released_at)
                            VALUES (:id, :sample, :department, :test, :schema, :receivedAt, 7.99, 'ENTERED',
                                    :enteredBy, :receivedAt, :receivedAt)
                            """)
                    .param("id", id)
                    .param("sample", sampleId)
                    .param("department", HAEM_CHEM)
                    .param("test", test)
                    .param("schema", schema)
                    .param("receivedAt", utc(receivedAt))
                    .param("enteredBy", userId(HAEM_CHEM_ENTRY))
                    .update();
        });
        return id;
    }

    /** Delegates to a real writer, counting the rows it wrote and whether it was closed. */
    private static final class CountingWriter implements ExportFileWriter {

        private final ExportFileWriter real;
        private final AtomicInteger written;
        private final AtomicBoolean closed;

        CountingWriter(ExportFileWriter real, AtomicInteger written, AtomicBoolean closed) {
            this.real = real;
            this.written = written;
            this.closed = closed;
        }

        @Override
        public void begin(ExportSummary.Heading heading) throws IOException {
            real.begin(heading);
        }

        @Override
        public void row(ExportRow row) throws IOException {
            real.row(row);
            written.incrementAndGet();
        }

        @Override
        public void finish(ExportSummary summary) throws IOException {
            real.finish(summary);
        }

        @Override
        public void close() throws IOException {
            closed.set(true);
            real.close();
        }
    }

    // ---- fixtures ----

    /** What a fixture result was stored with, including its identifiers (to prove they never leave the API). */
    private record Stored(UUID resultId, UUID sampleId, UUID patientId, String patientCode, String accessionNo) {}

    /** A result to store with plain SQL. */
    private record Fixture(
            UUID department,
            String test,
            Instant receivedAt,
            Instant collectedAt,
            Instant releasedAt,
            String interpretation,
            BigDecimal value,
            List<String> flags,
            boolean freeText) {

        static Fixture numeric(UUID department, String test, Instant receivedAt, String value, String... flags) {
            return new Fixture(
                    department,
                    test,
                    receivedAt,
                    null,
                    receivedAt.plusSeconds(3600),
                    null,
                    new BigDecimal(value),
                    List.of(flags),
                    false);
        }

        static Fixture qualitative(UUID department, String test, Instant receivedAt, String interpretation) {
            return new Fixture(
                    department,
                    test,
                    receivedAt,
                    null,
                    receivedAt.plusSeconds(3600),
                    interpretation,
                    null,
                    List.of(),
                    false);
        }

        Fixture unreleased() {
            return new Fixture(department, test, receivedAt, collectedAt, null, interpretation, value, flags, freeText);
        }

        Fixture released(Instant at) {
            return new Fixture(department, test, receivedAt, collectedAt, at, interpretation, value, flags, freeText);
        }

        Fixture collected(Instant at) {
            return new Fixture(department, test, receivedAt, at, releasedAt, interpretation, value, flags, freeText);
        }

        /** Also stores a free-text value and a free-text attribute (both must never be exported). */
        Fixture withFreeText() {
            return new Fixture(
                    department, test, receivedAt, collectedAt, releasedAt, interpretation, value, flags, true);
        }
    }

    /** Stores the results (coded patient, sample, result) with plain SQL; the rollups are not touched. */
    private List<Stored> store(Fixture... fixtures) {
        List<Stored> stored = new ArrayList<>();
        UUID enteredBy = userId(
                fixtures.length > 0 && fixtures[0].department().equals(SEROLOGY) ? SEROLOGY_ENTRY : HAEM_CHEM_ENTRY);
        for (Fixture fixture : fixtures) {
            UUID test = testId(fixture.department(), fixture.test());
            UUID schema = jdbc.sql("SELECT current_form_schema_id FROM test_definition WHERE id = :id")
                    .param("id", test)
                    .query(UUID.class)
                    .single();
            String patientCode = randomPatientCode();
            String accession = "NPHRL-%s-%04d".formatted(ACCESSION_DAY, NEXT_ACCESSION.incrementAndGet());
            UUID patient = UUID.randomUUID();
            jdbc.sql("""
                            INSERT INTO patient (id, patient_code, sex, age_band, region, created_at)
                            VALUES (:id, :code, 'F', '25-34', 4, now())
                            """).param("id", patient).param("code", patientCode).update();
            UUID sample = UUID.randomUUID();
            jdbc.sql("""
                            INSERT INTO sample (id, accession_no, patient_id, department_id, collected_at, received_at,
                                                priority, created_at)
                            VALUES (:id, :accession, :patient, :department, :collectedAt, :receivedAt, 'ROUTINE', now())
                            """)
                    .param("id", sample)
                    .param("accession", accession)
                    .param("patient", patient)
                    .param("department", fixture.department())
                    .param("collectedAt", utc(fixture.collectedAt()))
                    .param("receivedAt", utc(fixture.receivedAt()))
                    .update();
            UUID id = UUID.randomUUID();
            String attributes =
                    fixture.freeText() ? jsonMapper.writeValueAsString(Map.of("comment", ATTRIBUTE_TEXT)) : "{}";
            jdbc.sql("""
                            INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                                received_at, value_numeric, value_text, interpretation, flags,
                                                attributes, status, entered_by, entered_at, released_at)
                            VALUES (:id, :sample, :department, :test, :schema, :receivedAt, :value, :text,
                                    :interpretation, CAST(:flags AS text[]), CAST(:attributes AS jsonb), 'ENTERED',
                                    :enteredBy, :receivedAt, :releasedAt)
                            """)
                    .param("id", id)
                    .param("sample", sample)
                    .param("department", fixture.department())
                    .param("test", test)
                    .param("schema", schema)
                    .param("receivedAt", utc(fixture.receivedAt()))
                    .param("value", fixture.value())
                    .param("text", fixture.freeText() ? FREE_TEXT : null, java.sql.Types.VARCHAR)
                    .param("interpretation", fixture.interpretation())
                    .param("flags", fixture.flags().toArray(String[]::new))
                    .param("attributes", attributes)
                    .param("enteredBy", enteredBy)
                    .param("releasedAt", utc(fixture.releasedAt()))
                    .update();
            stored.add(new Stored(id, sample, patient, patientCode, accession));
        }
        return stored;
    }

    /** A new numeric test of the department named {@code name} with a current form version; returns its code. */
    private String newTest(UUID department, String name, String unit) {
        String code = "exp" + Long.toString(System.nanoTime(), 36);
        UUID test = new gy.gov.moh.nphrl.labplatform.SqlFixtures(jdbc).numericTest(department, code, unit);
        UUID form = new gy.gov.moh.nphrl.labplatform.SqlFixtures(jdbc).formSchema(department, test, 1);
        jdbc.sql("UPDATE test_definition SET name = :name, current_form_schema_id = :form WHERE id = :test")
                .param("name", name)
                .param("form", form)
                .param("test", test)
                .update();
        return code;
    }

    private UUID testId(UUID department, String code) {
        return jdbc.sql("SELECT id FROM test_definition WHERE department_id = :department AND code = :code")
                .param("department", department)
                .param("code", code)
                .query(UUID.class)
                .single();
    }

    /** Saves a dengue IgM result through the API (so the rollup listener runs); returns its event id. */
    private UUID saveDengue(LocalDate day, String interpretation, int hour) throws Exception {
        Map<String, Object> sample = sampleBody("serology");
        Instant received = at(day, hour);
        sample.put("receivedAt", received.toString());
        sample.put("collectedAt", received.minusSeconds(3600).toString());
        String accession =
                registerSample(SEROLOGY_ENTRY, sample).get("accessionNo").asString();
        JsonNode entered = enterResult(
                SEROLOGY_ENTRY,
                resultBody(
                        "serology",
                        accession,
                        "dengue_igm",
                        1,
                        Map.of("result", interpretation, "od_value", 1.284, "kit_lot", "DIGM-2611")));
        return UUID.fromString(entered.get("eventId").asString());
    }

    private String projectionStatus(UUID eventId) throws Exception {
        MvcResult response = getAs(SEROLOGY_ENTRY, "/api/v1/projections/" + eventId);
        assertThat(response.getResponse().getStatus()).isEqualTo(200);
        return json(response).get("status").asString();
    }

    private void awaitDone(UUID eventId) {
        await().atMost(WAIT)
                .untilAsserted(() -> assertThat(projectionStatus(eventId)).isEqualTo("DONE"));
    }

    /** The {@code value} of a metric for one Guyana day, as the Serology head sees it. */
    private JsonNode metricValue(String metric, String test, LocalDate day) throws Exception {
        String query = "department=serology&from=" + day + "&to=" + day + (test == null ? "" : "&test=" + test);
        MvcResult result = getAs(SEROLOGY_HEAD, "/api/v1/metrics/" + metric + "?" + query);
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(200);
        return json(result).get("value");
    }

    /** The dashboard KPI's {@code value} for one Guyana day. */
    private JsonNode dashboardKpi(LocalDate day, String metric, String test) throws Exception {
        MvcResult result = getAs(SEROLOGY_HEAD, "/api/v1/departments/serology/dashboard?from=" + day + "&to=" + day);
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        for (JsonNode kpi : json(result).get("kpis")) {
            boolean testMatches = test == null
                    ? kpi.get("test").isNull()
                    : test.equals(kpi.get("test").asString());
            if (kpi.get("metric").asString().equals(metric) && testMatches) {
                return kpi.at("/result/value");
            }
        }
        throw new AssertionError("no KPI " + metric + " " + test);
    }

    /** Holds an advisory lock in an open transaction on a connection of its own until closed. */
    private final class HeldLock implements AutoCloseable {

        private final CountDownLatch release = new CountDownLatch(1);
        private final ExecutorService thread = Executors.newSingleThreadExecutor();
        private final Future<?> holder;

        HeldLock(String lockName) throws InterruptedException {
            CountDownLatch held = new CountDownLatch(1);
            holder = thread.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:lockName, 0))")
                        .param("lockName", lockName)
                        .query(rs -> {});
                held.countDown();
                try {
                    release.await(60, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertThat(held.await(30, TimeUnit.SECONDS)).isTrue();
        }

        @Override
        public void close() throws Exception {
            release.countDown();
            holder.get(30, TimeUnit.SECONDS);
            thread.shutdownNow();
        }
    }

    // ---- requests and parsing ----

    /** A period of Guyana days of its own (10 days, far from any other test's data). */
    private static LocalDate nextWindow() {
        return LocalDate.of(2003, 1, 6).plusDays(20L * NEXT_WINDOW.getAndIncrement());
    }

    private static Instant at(LocalDate day, int hour) {
        return day.atTime(hour, 0).atZone(GUYANA).toInstant();
    }

    private MvcResult export(String user, String format, String department, LocalDate from, LocalDate to)
            throws Exception {
        return getAs(user, EXPORTS + format + "?department=" + department + "&from=" + from + "&to=" + to);
    }

    private MvcResult exportOk(String user, String format, String department, LocalDate from, LocalDate to)
            throws Exception {
        MvcResult result = export(user, format, department, from, to);
        assertThat(result.getResponse().getStatus())
                .as(
                        "%s %s %s: %s",
                        user, format, department, result.getResponse().getContentAsString())
                .isEqualTo(200);
        return result;
    }

    private long exportAudits() {
        return jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'EXPORT_CREATED'")
                .query(Long.class)
                .single();
    }

    /** The row count the newest export audit row records. */
    private long lastExportAuditRowCount() {
        return jdbc.sql("""
                        SELECT CAST(diff ->> 'rowCount' AS bigint) FROM audit_event WHERE action = 'EXPORT_CREATED'
                         ORDER BY occurred_at DESC, id DESC LIMIT 1
                        """).query(Long.class).single();
    }

    /** POI's temporary files currently in this test's directory (subdirectories included). */
    private static List<Path> poiTempFiles() {
        try (Stream<Path> files = Files.walk(poiTemp)) {
            return files.filter(Files::isRegularFile).toList();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /** Every record of a CSV export, header included, after checking and removing the byte order mark. */
    private static List<CSVRecord> csvRecords(MvcResult result) throws IOException {
        byte[] bytes = result.getResponse().getContentAsByteArray();
        assertThat(bytes.length).isGreaterThanOrEqualTo(3);
        assertThat(Arrays.copyOf(bytes, 3)).containsExactly(0xEF, 0xBB, 0xBF);
        try (CSVParser parser = CSVParser.parse(
                new InputStreamReader(new ByteArrayInputStream(bytes, 3, bytes.length - 3), StandardCharsets.UTF_8),
                CSVFormat.RFC4180)) {
            return parser.getRecords();
        }
    }

    /** The data records of a CSV export (header checked and removed). */
    private static List<CSVRecord> csv(MvcResult result) throws IOException {
        List<CSVRecord> records = csvRecords(result);
        assertThat(records.getFirst().toList()).containsExactlyElementsOf(HEADERS);
        return records.subList(1, records.size());
    }

    private static Workbook workbook(MvcResult result) throws IOException {
        return new XSSFWorkbook(new ByteArrayInputStream(result.getResponse().getContentAsByteArray()));
    }

    /** The data rows of an Excel export as text cells (header checked and removed). */
    private static List<List<String>> xlsxRows(MvcResult result) throws IOException {
        try (Workbook workbook = workbook(result)) {
            Sheet data = workbook.getSheet("Data");
            assertThat(texts(data.getRow(0))).containsExactlyElementsOf(HEADERS);
            List<List<String>> rows = new ArrayList<>();
            for (int i = 1; i <= data.getLastRowNum(); i++) {
                rows.add(texts(data.getRow(i)));
            }
            return rows;
        }
    }

    /** "test code|value or interpretation" of each CSV row. */
    private static List<String> keys(List<?> rows) {
        List<String> keys = new ArrayList<>();
        for (Object row : rows) {
            List<String> fields = row instanceof CSVRecord record ? record.toList() : castList(row);
            String value = fields.get(column(ExportColumn.VALUE));
            String interpretation = fields.get(column(ExportColumn.INTERPRETATION));
            keys.add(fields.get(column(ExportColumn.TEST_CODE)) + "|"
                    + (interpretation.isEmpty() ? normalise(value) : interpretation));
        }
        return keys;
    }

    @SuppressWarnings("unchecked")
    private static List<String> castList(Object row) {
        return (List<String>) row;
    }

    /** A number as written by either format, without a trailing ".0" (Excel's general format of 103 is "103"). */
    private static String normalise(String number) {
        return new BigDecimal(number).stripTrailingZeros().toPlainString();
    }

    private static int column(ExportColumn column) {
        return column.ordinal();
    }

    private static final DataFormatter FORMATTER = new DataFormatter();

    /** Each cell of a row as text (numbers as plain decimals), empty for a missing cell. */
    private static List<String> texts(Row row) {
        List<String> texts = new ArrayList<>();
        for (int i = 0; i < HEADERS.size(); i++) {
            Cell cell = row.getCell(i);
            if (cell == null) {
                texts.add("");
            } else if (cell.getCellType() == CellType.NUMERIC && !DateUtil.isCellDateFormatted(cell)) {
                texts.add(BigDecimal.valueOf(cell.getNumericCellValue()).toPlainString());
            } else {
                texts.add(FORMATTER.formatCellValue(cell));
            }
        }
        return texts;
    }

    /** Every cell of a sheet as text (raw strings and formatted values). */
    private static List<String> allTexts(Sheet sheet) {
        List<String> texts = new ArrayList<>();
        for (Row row : sheet) {
            for (Cell cell : row) {
                texts.add(FORMATTER.formatCellValue(cell));
                if (cell.getCellType() == CellType.STRING) {
                    texts.add(cell.getStringCellValue());
                }
            }
        }
        return texts;
    }

    /** The Summary sheet's value cells by label. */
    private static Map<String, Cell> summary(Workbook workbook) {
        Map<String, Cell> lines = new LinkedHashMap<>();
        Sheet sheet = workbook.getSheet("Summary");
        for (Row row : sheet) {
            Cell label = row.getCell(0);
            Cell value = row.getCell(1);
            if (label != null && value != null && label.getCellType() == CellType.STRING) {
                lines.put(label.getStringCellValue(), value);
            }
        }
        return lines;
    }

    private static List<String> fields(JsonNode problem) {
        List<String> fields = new ArrayList<>();
        problem.get("errors").forEach(error -> fields.add(error.get("field").asString()));
        return fields;
    }

    private static void assertNumeric(Cell cell, double expected) {
        assertThat(cell.getCellType()).isEqualTo(CellType.NUMERIC);
        assertThat(DateUtil.isCellDateFormatted(cell)).isFalse();
        assertThat(cell.getNumericCellValue()).isEqualTo(expected);
    }

    private static void assertDate(Cell cell, LocalDateTime expected) {
        assertThat(cell.getCellType()).isEqualTo(CellType.NUMERIC);
        assertThat(DateUtil.isCellDateFormatted(cell)).isTrue();
        assertThat(cell.getLocalDateTimeCellValue()).isEqualTo(expected);
    }

    private static java.time.OffsetDateTime utc(Instant instant) {
        return instant == null ? null : gy.gov.moh.nphrl.labplatform.SqlFixtures.utc(instant);
    }
}
