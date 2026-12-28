package gy.gov.moh.nphrl.labplatform.exports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.LabPlatformApplication;
import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries;
import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries;
import gy.gov.moh.nphrl.labplatform.analytics.RollupReadiness;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.qc.QcReadiness;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Exports of the seeded 180 days (plan S3.1), over real HTTP against a real application start with the synthetic seed:
 * the half-year Haem/Chem export in both formats (row counts against the database and against each other, no patient
 * code or accession number anywhere in either file), and its time, measured end to end: one cold request after startup
 * and two warm ones per format, written to {@code target/export-timing/} (cold and warm in files of their own; recorded
 * separately from the S2.11 performance gate). Every timed request must stay under the coarse regression bound
 * ({@value #REGRESSION_BOUND_MILLIS} ms); the local target (warm, under {@value #TARGET_MILLIS} ms) is checked only with
 * {@code -Dlabplatform.perf=true}, because shared CI runners give unreliable timings (D26).
 */
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class ExportSeededIT {

    /**
     * Autovacuum off, and the statistics the seed leaves are removed before the first export
     * ({@link #forgetTheSeededTablesStatistics()}): every run meets the worst case right after a bulk load (no
     * statistics), which made the first export take 20 to 55 seconds before the S3.1 review round 2 fix.
     */
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse", "-c", "autovacuum=off");

    static final long TARGET_MILLIS = 5_000;

    static final long REGRESSION_BOUND_MILLIS = 60_000;

    /** The last seeded day. */
    private static final LocalDate ANCHOR = LocalDate.parse("2026-11-16");

    private static final LocalDate FIRST = ANCHOR.minusDays(179);

    private static final ZoneId GUYANA = ZoneId.of("America/Guyana");

    private static final String PASSWORD = "fake-test-only-export-seeded-password";

    private static final Pattern PATIENT_CODE = Pattern.compile("P-[2-9A-HJKMNP-Z]{6}");

    private static final Pattern ACCESSION = Pattern.compile("NPHRL-[0-9]{6}-[0-9]{4}");

    private static final Pattern UUID_PATTERN =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    /** U+2060, the invisible word joiner the screen's titles use and no export text may hold. */
    private static final String WORD_JOINER = String.valueOf((char) 0x2060);

    private static final Path COLD_TIMINGS = Path.of("target", "export-timing", "haem-chem-180d-cold.txt");

    private static final Path WARM_TIMINGS = Path.of("target", "export-timing", "haem-chem-180d-warm.txt");

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Over this, a timed request writes a thread dump and the database activity to {@code target/export-timing/}. */
    static final long STALL_DUMP_AFTER_MILLIS = 5_000;

    private static final Path TIMELINE = Path.of("target", "export-timing", "startup-timeline.txt");

    private static ConfigurableApplicationContext application;
    private static HttpClient http;
    private static String base;
    private static int port;

    /** When the start began, and what happened since (startup work, then the timed requests). */
    private static long startedNanos;

    private static final List<String> TIMELINE_LINES = new ArrayList<>();

    private static final java.util.concurrent.atomic.AtomicInteger STALL_DUMPS =
            new java.util.concurrent.atomic.AtomicInteger();

    @BeforeAll
    static void seedAndStart() throws Exception {
        startedNanos = System.nanoTime();
        mark("starting the application (synthetic seed enabled)");
        SpringApplication app = new SpringApplication(LabPlatformApplication.class);
        app.setRegisterShutdownHook(false);
        application = app.run(
                "--spring.profiles.active=ci",
                "--labplatform.identity.mode=local",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.docker.compose.enabled=false",
                "--server.port=0",
                "--labplatform.jobs.worker.enabled=false",
                "--labplatform.security.jwt-secret=fake-test-only-export-seeded-jwt-secret-000000000000",
                "--labplatform.seed.user-password=" + PASSWORD,
                "--labplatform.seed.enabled=true",
                "--labplatform.seed.anchor=" + ANCHOR);
        mark("application started: seed written, rollup rebuild and QC backfill running in the background");
        await(application.getBean(RollupReadiness.class)::isReady);
        mark("rollups ready");
        await(application.getBean(QcReadiness.class)::isReady);
        mark("QC results ready (backfill and its post-evaluation phase done)");
        port = Integer.parseInt(application.getEnvironment().getProperty("local.server.port"));
        base = "http://localhost:" + port;
        http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        forgetTheSeededTablesStatistics();
        // The timed requests are the first exports of this application, whatever order the tests run in.
        measure();
    }

    /**
     * Puts the export's tables back to "never analysed". The seed analyses its tables since the fix of 22 Nov 2026
     * (a seed restarted after a rolled-back one took minutes without it), so the worst case this class exists for, a
     * bulk load with no statistics, no longer arises by itself: it is recreated here, after the seed has committed
     * and the startup work has finished. Autovacuum is off, so nothing analyses the tables again. Needs a superuser,
     * which the Testcontainers login is.
     */
    private static void forgetTheSeededTablesStatistics() {
        JdbcClient jdbc = application.getBean(JdbcClient.class);
        jdbc.sql("""
                        DELETE FROM pg_statistic
                         WHERE starelid IN ('result'::regclass, 'sample'::regclass, 'patient'::regclass)
                        """).update();
        jdbc.sql("""
                        UPDATE pg_class SET reltuples = -1
                         WHERE oid IN ('result'::regclass, 'sample'::regclass, 'patient'::regclass)
                        """).update();
        mark("statistics of result, sample and patient removed (as after a bulk load that was never analysed)");
    }

    @AfterAll
    static void stop() {
        if (application != null) {
            application.close();
        }
    }

    /**
     * The half-year export in both formats, its rows and its de-identification, and the coarse regression bound on
     * every timed request (cold and warm).
     */
    @Test
    void theHalfYearHaemChemExportIsCompleteDeIdentifiedAndTimed() throws Exception {
        Measurements measured = measure();
        assertThat(measured.rows())
                .as("the seed has a half year of Haem/Chem results")
                .isGreaterThan(10_000);

        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            assertThat(measured.csv().get(attempt).millis())
                    .as("CSV export time, attempt %d", attempt + 1)
                    .isLessThan(REGRESSION_BOUND_MILLIS);
            assertThat(measured.xlsx().get(attempt).millis())
                    .as("Excel export time, attempt %d", attempt + 1)
                    .isLessThan(REGRESSION_BOUND_MILLIS);
        }

        Timed csv = measured.csv().getLast();
        Timed xlsx = measured.xlsx().getLast();
        List<CSVRecord> records = csv(csv.body());
        assertThat(records).hasSize(Math.toIntExact(measured.rows()) + 1);
        String csvText = new String(csv.body(), StandardCharsets.UTF_8);
        assertThat(PATIENT_CODE.matcher(csvText).find())
                .as("a patient code in the CSV")
                .isFalse();
        assertThat(ACCESSION.matcher(csvText).find())
                .as("an accession number in the CSV")
                .isFalse();

        try (Workbook workbook = new XSSFWorkbook(new ByteArrayInputStream(xlsx.body()))) {
            Sheet data = workbook.getSheet("Data");
            assertThat(data.getLastRowNum()).isEqualTo(measured.rows());
            assertThat(summaryRows(workbook)).isEqualTo(measured.rows());
            for (Sheet sheet : workbook) {
                for (Row row : sheet) {
                    for (Cell cell : row) {
                        if (cell.getCellType() == CellType.STRING) {
                            String text = cell.getStringCellValue();
                            assertThat(PATIENT_CODE.matcher(text).find()).isFalse();
                            assertThat(ACCESSION.matcher(text).find()).isFalse();
                        }
                    }
                }
            }
        }
    }

    /**
     * The local target (plan S3.1): a warm half-year Haem/Chem export finishes in under {@value #TARGET_MILLIS} ms in
     * either format. Opt-in like the other local performance checks (D26), because shared CI runners give unreliable
     * timings: {@code ./mvnw -B verify -Dlabplatform.perf=true}. The cold first request after startup is recorded
     * ({@code target/export-timing/}), not checked: it includes loading the Excel library. Since S3b.12 (D72) the warm
     * half-year Microbiology exports too, nationally and for {@code DEMO-B}, in both formats
     * ({@code target/export-timing/micro-180d-warm.txt}).
     */
    @Test
    @EnabledIfSystemProperty(named = "labplatform.perf", matches = "true")
    void aWarmHalfYearHaemChemExportTakesUnderFiveSecondsLocally() throws Exception {
        Measurements measured = measure();
        for (int attempt = 1; attempt < ATTEMPTS; attempt++) {
            assertThat(measured.csv().get(attempt).millis())
                    .as("warm CSV export time, attempt %d", attempt + 1)
                    .isLessThan(TARGET_MILLIS);
            assertThat(measured.xlsx().get(attempt).millis())
                    .as("warm Excel export time, attempt %d", attempt + 1)
                    .isLessThan(TARGET_MILLIS);
        }
        // Plan S3b.12 (D72): the warm half-year Microbiology exports, nationally and for DEMO-B, in both formats.
        List<String> lines = new ArrayList<>();
        List<Timed> micro = warmMicrobiologyExports(lines);
        assertThat(micro).hasSize(2 * 2 * ATTEMPTS);
        for (int i = 0; i < micro.size(); i++) {
            assertThat(micro.get(i).millis()).as(lines.get(i)).isLessThan(TARGET_MILLIS);
        }
    }

    /**
     * Plan S3.10, U1-18: each warm seeded PDF summary (Haem/Chem 180 days, Serology a year, Microbiology nationally and
     * for {@code DEMO-B}) finishes in under {@value #TARGET_MILLIS} ms locally; opt-in like the other local performance
     * checks (D26), recorded in {@code target/export-timing/pdf-180d-warm.txt}.
     */
    @Test
    @EnabledIfSystemProperty(named = "labplatform.perf", matches = "true")
    void aWarmSeededPdfSummaryTakesUnderFiveSecondsLocally() throws Exception {
        List<Long> millis = new ArrayList<>();
        List<String> lines = withStatistics(() -> warmPdfSummaries(millis));
        assertThat(millis).hasSize(4 * ATTEMPTS);
        for (int i = 0; i < millis.size(); i++) {
            assertThat(millis.get(i)).as(lines.get(i)).isLessThan(TARGET_MILLIS);
        }
    }

    /**
     * The half-year Serology workbook at the S2.15 volumes (about 300-400 tests a weekday): every positivity line of the
     * tests offered now, none of the retired tests (the seed writes none of their results), and its size measured against
     * the default row limit of an export ({@value ExportProperties#DEFAULT_MAX_ROWS}): it stays under it, so the 422 of
     * an oversized export is not part of the demo. Rows and time are written to
     * {@code target/export-timing/serology-180d.txt}.
     */
    @Test
    void theDirectorsHalfYearSerologyWorkbookHasEveryPositivityLine() throws Exception {
        Timed xlsx =
                download(token("director"), "/api/v1/exports/xlsx?department=serology&from=" + FIRST + "&to=" + ANCHOR);
        long serologyResults = application
                .getBean(JdbcClient.class)
                .sql("SELECT count(*) FROM result WHERE department_id = :department")
                .param("department", SeededDepartments.SEROLOGY_ID)
                .query(Long.class)
                .single();
        Files.createDirectories(COLD_TIMINGS.getParent());
        Files.writeString(
                COLD_TIMINGS.resolveSibling("serology-180d.txt"),
                "serology 180-day xlsx export: rows=" + serologyResults + " limit=" + ExportProperties.DEFAULT_MAX_ROWS
                        + " millis=" + xlsx.millis() + System.lineSeparator());

        assertThat(serologyResults)
                .as("S2.15: about 300-400 Serology tests a weekday over the half year")
                .isBetween(40_000L, 60_000L)
                .isLessThan(Long.parseLong(ExportProperties.DEFAULT_MAX_ROWS));
        try (Workbook workbook = new XSSFWorkbook(new ByteArrayInputStream(xlsx.body()))) {
            assertThat(workbook.getSheet("Data").getLastRowNum()).isEqualTo(serologyResults);
            List<String> labels = new ArrayList<>();
            Map<String, Cell> values = new java.util.HashMap<>();
            for (Row row : workbook.getSheet("Summary")) {
                Cell label = row.getCell(0);
                if (label != null && label.getCellType() == CellType.STRING) {
                    labels.add(label.getStringCellValue());
                    if (row.getCell(1) != null) {
                        values.put(label.getStringCellValue(), row.getCell(1));
                    }
                }
            }
            assertThat(labels)
                    .contains(
                            "Positivity, Dengue IgM ELISA",
                            "Positivity, HIV Ag/Ab ELISA",
                            "Positivity, HIV rapid test",
                            "Positivity, Syphilis RPR",
                            ExportSummary.SYNTHETIC_NOTICE);
            // S3.14: the HIV Ag/Ab ELISA line counts the seeded patient results (it read "No tests" before).
            Cell elisaCounted = values.get("Positivity, HIV Ag/Ab ELISA, results counted");
            assertThat(elisaCounted).isNotNull();
            assertThat(elisaCounted.getCellType()).isEqualTo(CellType.NUMERIC);
            assertThat(elisaCounted.getNumericCellValue()).isPositive();
            assertThat(labels)
                    .as("no stored results of the retired tests: no lines for them")
                    .noneMatch(label -> label.startsWith("Positivity, Dengue NS1 antigen"))
                    .noneMatch(label -> label.startsWith("Positivity, HIV screen"));
            assertThat(workbook.getSheet("Data").getLastRowNum()).isPositive();
        }
    }

    /**
     * Plan S3b.12 (A12): the seeded half year of Microbiology cultures, nationally and for the made-up facility
     * {@code DEMO-B}, in both formats: the CSV records and the Excel rows equal the database's cultures (every row of the
     * facility's file is the facility's), the summary's counts, rates, shares and bounds (or their "No cultures", "No
     * isolates" and "Too few isolates" states) equal the Microbiology dashboard's for the same period and facility, no
     * patient code, UUID, accession
     * number or invisible character anywhere, and the time of each request recorded in
     * {@code target/export-timing/micro-180d.txt} (checked only against the coarse regression bound).
     */
    @Test
    void theHalfYearMicrobiologyExportsMatchTheDatabaseAndTheDashboard() throws Exception {
        String token = token("micro.head");
        JdbcClient jdbc = application.getBean(JdbcClient.class);
        List<String> timings = new ArrayList<>();
        for (String facility : java.util.Arrays.asList(null, "DEMO-B")) {
            String query = "from=" + FIRST + "&to=" + ANCHOR + (facility == null ? "" : "&facility=" + facility);
            long cultures = jdbc.sql("""
                            SELECT count(*)
                              FROM result r
                              JOIN sample s ON s.id = r.sample_id
                              JOIN test_definition t ON t.id = r.test_definition_id
                              LEFT JOIN facility f ON f.id = s.facility_id
                             WHERE r.department_id = :department AND t.code = 'culture'
                               AND r.received_at >= :from AND r.received_at < :to
                               AND (:all OR f.code = :facility)
                            """)
                    .param("department", SeededDepartments.MICRO_ID)
                    .param("from", FIRST.atStartOfDay(GUYANA).toOffsetDateTime())
                    .param("to", ANCHOR.plusDays(1).atStartOfDay(GUYANA).toOffsetDateTime())
                    .param("all", facility == null)
                    .param("facility", facility == null ? "" : facility)
                    .query(Long.class)
                    .single();
            assertThat(cultures)
                    .as("the seed has Microbiology cultures at %s", facility)
                    .isPositive();

            Timed csv = download(token, "/api/v1/exports/csv?department=micro&" + query);
            Timed xlsx = download(token, "/api/v1/exports/xlsx?department=micro&" + query);
            timings.add("micro " + (facility == null ? "all facilities" : facility) + ", " + cultures
                    + " cultures: csv " + csv.millis() + " ms, xlsx " + xlsx.millis() + " ms");
            assertThat(csv.millis()).isLessThan(REGRESSION_BOUND_MILLIS);
            assertThat(xlsx.millis()).isLessThan(REGRESSION_BOUND_MILLIS);

            List<CSVRecord> records = csv(csv.body());
            assertThat(records).hasSize(Math.toIntExact(cultures) + 1);
            assertThat(records.getFirst().get(1)).isEqualTo("Facility code");
            String csvText = new String(csv.body(), StandardCharsets.UTF_8);
            assertThat(PATIENT_CODE.matcher(csvText).find()).isFalse();
            assertThat(ACCESSION.matcher(csvText).find()).isFalse();
            assertThat(csvText).doesNotContain(WORD_JOINER);
            assertThat(UUID_PATTERN.matcher(csvText).find())
                    .as("a UUID in the CSV")
                    .isFalse();
            if (facility != null) {
                assertThat(records.subList(1, records.size()))
                        .allSatisfy(record -> assertThat(record.get(1)).isEqualTo(facility));
            }

            JsonNode kpis = JSON.readTree(download(token, "/api/v1/departments/micro/dashboard?" + query)
                            .body())
                    .get("kpis");
            try (Workbook workbook = new XSSFWorkbook(new ByteArrayInputStream(xlsx.body()))) {
                Sheet data = workbook.getSheet("Data");
                assertThat(data.getLastRowNum()).isEqualTo(cultures);
                for (Sheet sheet : workbook) {
                    for (Row row : sheet) {
                        for (Cell cell : row) {
                            if (cell.getCellType() == CellType.STRING) {
                                String text = cell.getStringCellValue();
                                assertThat(PATIENT_CODE.matcher(text).find()).isFalse();
                                assertThat(ACCESSION.matcher(text).find()).isFalse();
                                assertThat(text).doesNotContain(WORD_JOINER);
                                assertThat(UUID_PATTERN.matcher(text).find()).isFalse();
                            }
                        }
                    }
                }
                Map<String, Cell> summary = new java.util.HashMap<>();
                for (Row row : workbook.getSheet("Summary")) {
                    Cell label = row.getCell(0);
                    if (label != null && label.getCellType() == CellType.STRING && row.getCell(1) != null) {
                        summary.put(label.getStringCellValue(), row.getCell(1));
                    }
                }
                assertThat(summary.get("Rows").getNumericCellValue()).isEqualTo(cultures);
                List<String> positivityBlocks = new ArrayList<>();
                for (JsonNode kpi : kpis) {
                    JsonNode value = kpi.at("/amr/value");
                    switch (kpi.get("metric").asString()) {
                        case "amr.cultures" ->
                            assertThat(summary.get("Cultures received").getNumericCellValue())
                                    .isEqualTo(value.get("count").asLong())
                                    .isEqualTo(cultures);
                        case "amr.positivity" -> {
                            // The label follows the KPI's specimen (S3b.15): none is every specimen, BLOOD the
                            // blood cultures.
                            JsonNode specimen = kpi.get("specimen");
                            String label;
                            String noun;
                            if (specimen.isNull()) {
                                label = "Cultures positive";
                                noun = "cultures";
                            } else {
                                assertThat(specimen.asString()).isEqualTo("BLOOD");
                                label = "Blood cultures positive";
                                noun = "blood cultures";
                            }
                            positivityBlocks.add(label);
                            assertRate(summary, label, value.get("rate"));
                            assertThat(summary.get(label + ", number positive").getNumericCellValue())
                                    .isEqualTo(value.at("/rate/numerator").asLong());
                            assertThat(summary.get(label + ", " + noun + " performed")
                                            .getNumericCellValue())
                                    .isEqualTo(value.at("/rate/denominator").asLong());
                        }
                        case "amr.contamination" -> {
                            assertRate(summary, "Blood cultures possibly contaminated", value.get("rate"));
                            assertThat(summary.get("Blood cultures possibly contaminated, number possibly contaminated")
                                            .getNumericCellValue())
                                    .isEqualTo(value.at("/rate/numerator").asLong());
                            assertThat(summary.get("Blood cultures possibly contaminated, blood cultures performed")
                                            .getNumericCellValue())
                                    .isEqualTo(value.at("/rate/denominator").asLong());
                        }
                        case "amr.priority_resistance" -> {
                            for (JsonNode share : value.get("phenotypes")) {
                                String label = CultureExportSummary.PHENOTYPE_LABELS.get(
                                        share.get("phenotype").asString());
                                assertThat(summary.get(label + ", resistant").getNumericCellValue())
                                        .isEqualTo(share.get("resistant").asLong());
                                assertThat(summary.get(label + ", screened").getNumericCellValue())
                                        .isEqualTo(share.get("screened").asLong());
                                assertThat(summary.get(label + ", not screened").getNumericCellValue())
                                        .isEqualTo(share.get("notScreened").asLong());
                                if (share.get("tooFewIsolates").asBoolean()) {
                                    String state = share.get("screened").asLong() == 0
                                                    && share.get("notScreened").asLong() == 0
                                            ? CultureExportSummary.NO_ISOLATES
                                            : CultureExportSummary.TOO_FEW_ISOLATES;
                                    for (String line : List.of(
                                            label, label + ", 95% interval, lower", label + ", 95% interval, upper")) {
                                        assertThat(summary.get(line).getStringCellValue())
                                                .as(line)
                                                .isEqualTo(state);
                                    }
                                } else {
                                    assertClose(summary.get(label), share.get("share"), label);
                                    assertClose(
                                            summary.get(label + ", 95% interval, lower"), share.get("lower"), label);
                                    assertClose(
                                            summary.get(label + ", 95% interval, upper"), share.get("upper"), label);
                                }
                            }
                        }
                        default -> throw new AssertionError("an unexpected KPI");
                    }
                }
                assertThat(positivityBlocks)
                        .as("both positivity KPIs of micro.json, each with its own block")
                        .containsExactly("Cultures positive", "Blood cultures positive");
            }
        }
        Path file = COLD_TIMINGS.resolveSibling("micro-180d.txt");
        Files.createDirectories(file.getParent());
        Files.write(file, timings, StandardCharsets.UTF_8);
        timings.forEach(line -> System.out.println("[export timing] " + line));
    }

    /** The seeded logins, which no PDF text, file name or audit detail may name (U1-13). */
    private static final List<String> LOGINS = List.of(
            "admin",
            "director",
            "haemchem.head",
            "haemchem.entry",
            "serology.head",
            "serology.entry",
            "micro.head",
            "micro.entry");

    /** A seeded year: 365 days ending on the anchor, so the 180 days of data start inside it. */
    private static final LocalDate YEAR_FIRST = ANCHOR.minusDays(364);

    /**
     * Plan S3.10, U1-18 (with the scans of U1-13 and U1-14): the PDF summaries of the seeded data read exactly as the
     * ones built from the dashboard's and the metric endpoints' answers for the same period (key figures, the volume
     * table by the dashboard's construction, the trend table, Microbiology's months and phenotypes): Haem/Chem over the
     * custom 180 days, Serology over a year in which the data start, Microbiology over the 180 days nationally and for
     * {@code DEMO-B}. No patient code, accession number, UUID, seeded login or U+2060 in any text, Info string, file name,
     * audit detail or export log line (and no patient code or accession number anywhere in the run's log), and no D51
     * list matches any of them. Times are recorded in
     * {@code target/export-timing/pdf-180d.txt} (checked only against the coarse regression bound here). Run with the
     * tables' statistics in place ({@link #withStatistics}), as the dashboard whose figures it compares runs.
     */
    @Test
    void theSeededPdfSummariesEqualTheDashboardAndAreClean(CapturedOutput output) throws Exception {
        JdbcClient jdbc = application.getBean(JdbcClient.class);
        long audits = exportAudits(jdbc);
        // The capture (Boot 4.1.2) holds the class's @BeforeAll output (the seed and the timed exports) and this
        // test's own output, not other tests': this run's part starts here.
        int logStart = output.getAll().length();
        List<String> timings = new ArrayList<>();
        String halfYear = "from=" + FIRST + "&to=" + ANCHOR;
        String year = "from=" + YEAR_FIRST + "&to=" + ANCHOR;

        withStatistics(() -> {
            timings.add(assertResultsPdf("haemchem.head", "haem-chem", "Haematology/Chemistry", halfYear));
            timings.add(assertResultsPdf("serology.head", "serology", "Serology", year));
            // The seeded half year at the fixed anchor is deterministic, so each file's page count is pinned (Codex
            // review
            // of U6: a bound would accept unexpected extra pages, and the layout comparison uses the same code).
            // All facilities: Enterobacterales alone on page 3, the four small tables, the key and the note on page 4.
            timings.add(assertMicroPdf(null, halfYear, 4, "Pseudomonas aeruginosa"));
            // DEMO-B: the short-range line, Enterobacterales and P. aeruginosa on page 3, the other three tables, the
            // key and the note on page 4.
            timings.add(assertMicroPdf("DEMO-B", halfYear + "&facility=DEMO-B", 4, "Acinetobacter baumannii complex"));
            return null;
        });

        List<String> diffs =
                jdbc.sql("""
                        SELECT CAST(diff AS text) FROM audit_event WHERE action = 'EXPORT_CREATED'
                         ORDER BY occurred_at, id OFFSET :skip
                        """).param("skip", audits).query(String.class).list();
        assertThat(diffs).hasSize(4);
        for (String diff : diffs) {
            assertThat(JSON.readTree(diff).get("format").asString()).isEqualTo("pdf");
            assertClean(diff);
        }

        // The export's own log lines of this run (privacy review S3.10 U1c, S4): one per PDF, none failed or timed
        // out, each clean; and no patient code or accession number anywhere in what this run logged.
        String log = output.getAll().substring(logStart);
        List<String> exportLines = log.lines()
                .filter(line -> line.contains("Export generated:")
                        || line.contains("Export failed:")
                        || line.contains("Export timed out:"))
                .map(line -> line.substring(line.indexOf("Export ")))
                .toList();
        assertThat(exportLines).hasSize(4).allMatch(line -> line.startsWith("Export generated: department="));
        assertThat(exportLines.stream().filter(line -> line.contains("format=pdf")))
                .hasSize(4);
        exportLines.forEach(ExportSeededIT::assertClean);
        assertThat(PATIENT_CODE.matcher(log).find())
                .as("a patient code in the log")
                .isFalse();
        assertThat(ACCESSION.matcher(log).find())
                .as("an accession number in the log")
                .isFalse();

        Path file = COLD_TIMINGS.resolveSibling("pdf-180d.txt");
        Files.createDirectories(file.getParent());
        Files.write(file, timings, StandardCharsets.UTF_8);
        timings.forEach(line -> System.out.println("[export timing] " + line));
    }

    /**
     * Runs {@code work} with the statistics of {@code result}, {@code sample} and {@code patient} in place (as the seed
     * and autovacuum leave them), then removes them again, so the other tests keep the no-statistics worst case of
     * {@link #forgetTheSeededTablesStatistics()} whatever order they run in. The dashboard's own metric queries are
     * not built for that worst case: without statistics the seeded Haem/Chem PDF took about 21 s, the Serology year
     * about 48 s, and one of the Serology dashboard or metric requests over 2 minutes (23 Nov 2026), against 0.1 to 0.2 s with
     * statistics. The PDF reads exactly those queries, so its figures and its time are checked as the dashboard runs.
     */
    private static <T> T withStatistics(java.util.concurrent.Callable<T> work) throws Exception {
        JdbcClient jdbc = application.getBean(JdbcClient.class);
        jdbc.sql("ANALYZE result, sample, patient").update();
        mark("statistics of result, sample and patient gathered for the PDF summaries");
        try {
            return work.call();
        } finally {
            forgetTheSeededTablesStatistics();
        }
    }

    /** A results department's PDF equals the one built from the API's answers; returns its timing line. */
    private static String assertResultsPdf(String user, String code, String name, String period) throws Exception {
        String token = token(user);
        PdfResponse pdf = pdf(token, code, period);
        DashboardSummaries.Summary figures = PdfExpected.results(path -> api(token, path), code, period);
        Instant generated = PdfExpected.generatedAt(pdf.body());
        SummaryDocument expected =
                ResultsSummaryContent.of(name, figures, generated, LocalDate.ofInstant(generated, GUYANA));
        PdfChecks.Read actual = PdfChecks.read(pdf.body());
        assertThat(actual.pageTexts())
                .as("%s %s: the dashboard's figures", code, period)
                .isEqualTo(PdfChecks.read(PdfExpected.pdf(new SummaryPdfWriter(new PdfFonts()), expected))
                        .pageTexts());
        assertThat(actual.pages()).isEqualTo(SummaryPdf.RESULTS_PAGES);
        assertScanned(pdf, actual, null, List.of());
        return code + " " + period + ": pdf " + pdf.millis() + " ms (" + pdf.body().length + " bytes)";
    }

    /**
     * Microbiology's PDF (all facilities, or one) equals the one built from the API's answers, the antibiogram pages
     * (S3b.13 U6c) from the {@code amr.antibiogram} answer for the same period and facility included; every cell under
     * the minimum reads "Too few" over the number tested and nothing else; D51 as counts on the antibiogram pages.
     */
    /**
     * @param pages the file's pinned page count at the fixed anchor
     * @param firstTableOnLastPage the caption of the first table on the last page, as the text reads it
     */
    private static String assertMicroPdf(String facility, String query, int pages, String firstTableOnLastPage)
            throws Exception {
        String token = token("micro.head");
        PdfResponse pdf = pdf(token, "micro", query);
        SummaryFixtures.Micro figures = PdfExpected.micro(path -> api(token, path), query);
        Instant generated = PdfExpected.generatedAt(pdf.body());
        String facilityName = facility == null
                ? null
                : application
                        .getBean(JdbcClient.class)
                        .sql("SELECT name FROM facility WHERE code = :code")
                        .param("code", facility)
                        .query(String.class)
                        .single();
        CultureExportSummary.Heading heading = new CultureExportSummary.Heading(
                "micro",
                "Microbiology",
                facility == null ? null : new CultureExportSummary.FacilityName(facility, facilityName),
                new gy.gov.moh.nphrl.labplatform.analytics.ReportingPeriods.Period(
                        null, gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison.Window.of(FIRST, ANCHOR)),
                generated);
        SummaryDocument expected = CultureSummaryContent.of(
                heading,
                figures.figures(),
                figures.months(),
                figures.antibiogram(),
                PdfExpected.referenceCodes(path -> api(token, path)));
        PdfChecks.Read actual = PdfChecks.read(pdf.body());
        assertThat(actual.pageTexts())
                .as("micro %s: the dashboard's figures", facility)
                .isEqualTo(PdfChecks.read(PdfExpected.pdf(new SummaryPdfWriter(new PdfFonts()), expected))
                        .pageTexts());
        long months =
                figures.months().stream().mapToLong(AmrSummaries.Month::count).sum();
        assertThat(months).as("the seed has cultures at %s", facility).isPositive();
        // Seeded data end to end: the file's text equals the expected document's (above), in which every cell the
        // answer gives as TOO_FEW_ISOLATES reads "Too few" over its number tested, never a share or S, I or R.
        int tooFew = 0;
        for (AmrSummaries.AntibiogramPanel panel : figures.antibiogram().panels()) {
            for (AmrSummaries.AntibiogramRow row : panel.organisms()) {
                for (AmrSummaries.AntibiogramCell cell : row.cells()) {
                    if (cell.state().equals("TOO_FEW_ISOLATES")) {
                        assertThat(AntibiogramCells.cell(cell).lines())
                                .containsExactly(AntibiogramCells.TOO_FEW, NumberText.count(cell.tested()));
                        tooFew++;
                    }
                }
            }
        }
        assertThat(actual.pages()).as("micro %s: pages", facility).isEqualTo(pages);
        String lastPage = actual.pageTexts().getLast().strip();
        assertThat(lastPage)
                .as("micro %s: the last page", facility)
                .startsWith(AntibiogramCells.CONTINUED)
                .contains(firstTableOnLastPage);
        assertThat(lastPage.indexOf(firstTableOnLastPage))
                .as("micro %s: the first table on the last page", facility)
                .isLessThan(lastPage.indexOf("Organism"));
        for (int page = 0; page < actual.pages(); page++) {
            assertThat(actual.pageTexts().get(page))
                    .contains(SummaryPdf.FOOTER)
                    .contains("Page " + (page + 1) + " of " + pages);
        }
        String antibiogramPages =
                String.join("\n", actual.pageTexts().subList(SummaryPdf.FIRST_ANTIBIOGRAM_PAGE - 1, actual.pages()));
        if (tooFew > 0) {
            assertThat(antibiogramPages).contains(AntibiogramCells.TOO_FEW);
        }
        if (facility == null) {
            // Plan S3b.13, row 32 (plan review round 4; U6d): the national half-year file's antibiogram holds at least
            // one percentage, so this fails when no susceptibility letters were seeded. Its pages equal the
            // amr.antibiogram answer (compared above); the first percentage of the drawn document is in the file's
            // text.
            List<AntibiogramCells.CellText> percentages = expected.antibiogram().tables().stream()
                    .flatMap(table -> table.rows().stream())
                    .flatMap(row -> row.cells().stream())
                    .filter(cell -> cell.state().equals("PERCENT"))
                    .toList();
            assertThat(percentages)
                    .as("the national half-year antibiogram holds a PERCENT cell")
                    .isNotEmpty();
            assertThat(figures.antibiogram().panels().stream()
                            .flatMap(panel -> panel.organisms().stream())
                            .flatMap(row -> row.cells().stream())
                            .filter(cell -> cell.state().equals("PERCENT")))
                    .as("the amr.antibiogram answer holds a PERCENT cell")
                    .isNotEmpty();
            assertThat(antibiogramPages).contains(percentages.getFirst().lines().getFirst());
        }
        assertScanned(
                pdf,
                actual,
                SummaryCases.keyNames(figures.antibiogram()),
                PdfExpected.referenceNames(path -> api(token, path)));
        return "micro " + (facility == null ? "all facilities" : facility) + ": pdf " + pdf.millis() + " ms ("
                + pdf.body().length + " bytes)";
    }

    /**
     * U1-13 and U1-14 over every text, Info string and object string of the file, and its file name. D51: a results
     * file ({@code keyNames} null) has no exempt text; a Microbiology file is scanned as counts (plan S3b.13): each
     * reference name occurs on the antibiogram pages exactly as often as the key draws it ({@code keyNames}, from the
     * {@code amr.antibiogram} answer the file was drawn from), and every other text matches no list.
     */
    private static void assertScanned(
            PdfResponse pdf, PdfChecks.Read read, java.util.Set<String> keyNames, List<String> referenceNames) {
        List<String> texts = new ArrayList<>(read.everything());
        texts.add(pdf.disposition());
        assertThat(read.text()).isNotBlank();
        List<Pattern> d51 = List.of(
                D51Lists.pattern(D51Lists.BANNED_WORDS),
                D51Lists.pattern(D51Lists.TREATMENT_WORDS),
                D51Lists.EXPORT_ONLY);
        for (String text : texts) {
            assertClean(text);
        }
        if (keyNames == null) {
            for (String text : texts) {
                for (Pattern pattern : d51) {
                    assertThat(pattern.matcher(text).find())
                            .as("%s in [%s]", pattern, text)
                            .isFalse();
                }
            }
        } else {
            assertThat(referenceNames).isNotEmpty();
            assertThat(PdfChecks.d51Problems(read, List.of(pdf.disposition()), keyNames, referenceNames, d51))
                    .isEmpty();
        }
    }

    /** No patient code, accession number, UUID, seeded login or U+2060. */
    private static void assertClean(String text) {
        assertThat(PATIENT_CODE.matcher(text).find())
                .as("a patient code in [%s]", text)
                .isFalse();
        assertThat(ACCESSION.matcher(text).find())
                .as("an accession number in [%s]", text)
                .isFalse();
        assertThat(UUID_PATTERN.matcher(text).find()).as("a UUID in [%s]", text).isFalse();
        assertThat(text).doesNotContain(WORD_JOINER);
        LOGINS.forEach(login -> assertThat(text).as("a login in [%s]", text).doesNotContain(login));
    }

    private record PdfResponse(byte[] body, String disposition, long millis) {}

    /** A timed PDF summary: 200, {@code application/pdf}, an attachment. */
    private static PdfResponse pdf(String token, String department, String query) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create(base + "/api/v1/exports/pdf?department=" + department + "&" + query))
                .header("Authorization", "Bearer " + token)
                .timeout(Duration.ofMinutes(2))
                .GET()
                .build();
        long started = System.nanoTime();
        HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        assertThat(response.statusCode())
                .as("%s %s: %s", department, query, new String(response.body(), StandardCharsets.UTF_8))
                .isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).hasValue("application/pdf");
        assertThat(millis).isLessThan(REGRESSION_BOUND_MILLIS);
        return new PdfResponse(
                response.body(),
                response.headers().firstValue("Content-Disposition").orElseThrow(),
                millis);
    }

    private static JsonNode api(String token, String path) throws Exception {
        return JSON.readTree(download(token, path).body());
    }

    /**
     * Warm PDF summaries (plan S3.10, U1-18), for the opt-in local target: one untimed request per case warms the path,
     * then {@value #ATTEMPTS} timed ones, for the four seeded cases, written to
     * {@code target/export-timing/pdf-180d-warm.txt}.
     */
    private static List<String> warmPdfSummaries(List<Long> millis) throws Exception {
        List<String> lines = new ArrayList<>();
        String halfYear = "from=" + FIRST + "&to=" + ANCHOR;
        List<List<String>> cases = List.of(
                List.of("haemchem.head", "haem-chem", halfYear),
                List.of("serology.head", "serology", "from=" + YEAR_FIRST + "&to=" + ANCHOR),
                List.of("micro.head", "micro", halfYear),
                List.of("micro.head", "micro", halfYear + "&facility=DEMO-B"));
        for (List<String> one : cases) {
            String token = token(one.get(0));
            pdf(token, one.get(1), one.get(2));
            for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
                PdfResponse warm = pdf(token, one.get(1), one.get(2));
                millis.add(warm.millis());
                lines.add("pdf " + one.get(1) + " " + one.get(2) + " warm attempt " + attempt + ": " + warm.millis()
                        + " ms (" + warm.body().length + " bytes)");
            }
        }
        Path file = COLD_TIMINGS.resolveSibling("pdf-180d-warm.txt");
        Files.createDirectories(file.getParent());
        Files.write(file, lines, StandardCharsets.UTF_8);
        lines.forEach(line -> System.out.println("[export timing] " + line));
        return lines;
    }

    /** Figures are compared with the dashboard's within this tolerance (both are the same doubles, written as cells). */
    private static final double TOLERANCE = 1e-9;

    /** A rate line and its bounds: "No cultures" without performed cultures, else the dashboard's numbers. */
    private static void assertRate(Map<String, Cell> summary, String label, JsonNode rate) {
        List<String> lines = List.of(label, label + ", 95% interval, lower", label + ", 95% interval, upper");
        List<String> fields = List.of("rate", "lower", "upper");
        for (int i = 0; i < lines.size(); i++) {
            JsonNode expected = rate.get(fields.get(i));
            if (rate.get("denominator").asLong() == 0 || expected == null || expected.isNull()) {
                assertThat(summary.get(lines.get(i)).getStringCellValue())
                        .as(lines.get(i))
                        .isEqualTo(CultureExportSummary.NO_CULTURES);
            } else {
                assertClose(summary.get(lines.get(i)), expected, lines.get(i));
            }
        }
    }

    private static void assertClose(Cell cell, JsonNode expected, String line) {
        assertThat(cell.getCellType()).as(line).isEqualTo(CellType.NUMERIC);
        assertThat(cell.getNumericCellValue())
                .as(line)
                .isCloseTo(expected.asDouble(), org.assertj.core.api.Assertions.within(TOLERANCE));
    }

    /**
     * Warm half-year Microbiology exports (plan S3b.12, D72), for the opt-in local target: one untimed request per
     * format and filter warms the culture path, then {@value #ATTEMPTS} timed ones each, nationally and for
     * {@code DEMO-B}, written to {@code target/export-timing/micro-180d-warm.txt}.
     *
     * @param lines receives one line per timed request, in the order of the returned list
     * @return every timed request
     */
    private static List<Timed> warmMicrobiologyExports(List<String> lines) throws Exception {
        String token = token("micro.head");
        List<Timed> timed = new ArrayList<>();
        for (String facility : java.util.Arrays.asList(null, "DEMO-B")) {
            String query = "department=micro&from=" + FIRST + "&to=" + ANCHOR
                    + (facility == null ? "" : "&facility=" + facility);
            for (String format : List.of("csv", "xlsx")) {
                download(token, "/api/v1/exports/" + format + "?" + query);
                for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
                    Timed warm = download(token, "/api/v1/exports/" + format + "?" + query);
                    timed.add(warm);
                    lines.add("micro " + (facility == null ? "all facilities" : facility) + " " + format
                            + " warm attempt " + attempt + ": " + warm.millis() + " ms (" + warm.body().length
                            + " bytes)");
                }
            }
        }
        Path file = COLD_TIMINGS.resolveSibling("micro-180d-warm.txt");
        Files.createDirectories(file.getParent());
        Files.write(file, lines, StandardCharsets.UTF_8);
        lines.forEach(line -> System.out.println("[export timing] " + line));
        return timed;
    }

    /**
     * Security review S3.1: a client that reads slowly holds no export slot once its file is generated, and the same
     * user may export again while that download is still open.
     */
    @Test
    void aSlowReaderHoldsNoSlotOnceItsFileIsGenerated() throws Exception {
        ExportSlots slots = application.getBean(ExportSlots.class);
        JdbcClient jdbc = application.getBean(JdbcClient.class);
        String token = token("haemchem.head");
        String path = "/api/v1/exports/csv?department=haem-chem&from=" + FIRST + "&to=" + ANCHOR;
        long audits = exportAudits(jdbc);

        try (Socket socket = new Socket()) {
            socket.setReceiveBufferSize(1024);
            socket.connect(new InetSocketAddress("localhost", port), 10_000);
            OutputStream out = socket.getOutputStream();
            out.write(("GET " + path + " HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer " + token
                            + "\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            out.flush();
            // Nothing is read: the 5 MB file waits in the server's write.
            await(() -> exportAudits(jdbc) == audits + 1);
            await(() -> slots.available() == 2 && slots.activeUsers() == 0);

            Timed again = download(token, path);
            assertThat(again.body().length).isGreaterThan(1_000_000);
            assertThat(slots.available()).isEqualTo(2);
            assertThat(exportAudits(jdbc)).isEqualTo(audits + 2);

            byte[] status = socket.getInputStream().readNBytes(12);
            assertThat(new String(status, StandardCharsets.US_ASCII)).isEqualTo("HTTP/1.1 200");
        }
        await(() -> slots.available() == 2 && slots.activeUsers() == 0);
    }

    private static long exportAudits(JdbcClient jdbc) {
        return jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'EXPORT_CREATED'")
                .query(Long.class)
                .single();
    }

    private record Timed(byte[] body, long millis) {}

    /**
     * The timed requests, in order: attempt 1 is the cold first request after startup, the others are warm.
     *
     * @param rows the expected rows (every Haem/Chem result received in the 180 days)
     */
    private record Measurements(long rows, List<Timed> csv, List<Timed> xlsx) {}

    /** Timed requests per format: one cold, then warm ones. */
    private static final int ATTEMPTS = 3;

    private static Measurements measurements;

    /** Times the exports once per class (both tests use the same measurements) and records them. */
    private static synchronized Measurements measure() throws Exception {
        if (measurements != null) {
            return measurements;
        }
        String token = token("haemchem.head");
        String path = "/api/v1/exports/%s?department=haem-chem&from=" + FIRST + "&to=" + ANCHOR;
        long rows = expectedRows();
        awaitQuietStartup();
        assertTheExportPlansNeverFilterSamplesByDepartment();
        List<Timed> csv = new ArrayList<>();
        List<Timed> xlsx = new ArrayList<>();
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            csv.add(download(token, path.formatted("csv"), "csv-attempt-" + attempt));
            mark("CSV attempt " + attempt + " done in " + csv.getLast().millis() + " ms");
            xlsx.add(download(token, path.formatted("xlsx"), "xlsx-attempt-" + attempt));
            mark("Excel attempt " + attempt + " done in " + xlsx.getLast().millis() + " ms");
        }
        measurements = new Measurements(rows, csv, xlsx);
        record(measurements);
        Files.write(TIMELINE, TIMELINE_LINES, StandardCharsets.UTF_8);
        TIMELINE_LINES.forEach(line -> System.out.println("[export timeline] " + line));
        return measurements;
    }

    private static Timed download(String token, String path) throws Exception {
        return download(token, path, null);
    }

    /**
     * A timed download; with a {@code label}, a request still running after {@value #STALL_DUMP_AFTER_MILLIS} ms writes
     * a thread dump of the application and the database's activity to {@code target/export-timing/stall-<label>.txt}
     * (no identifiers: stack frames, thread states, wait events and statement text with placeholders).
     */
    private static Timed download(String token, String path, String label) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + path))
                .header("Authorization", "Bearer " + token)
                .timeout(Duration.ofMinutes(2))
                .GET()
                .build();
        ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor();
        if (label != null) {
            watchdog.scheduleAtFixedRate(
                    () -> dumpStall(label), STALL_DUMP_AFTER_MILLIS, STALL_DUMP_AFTER_MILLIS, TimeUnit.MILLISECONDS);
        }
        long started = System.nanoTime();
        HttpResponse<byte[]> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        } finally {
            watchdog.shutdownNow();
        }
        long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        assertThat(response.statusCode())
                .as("%s: %s", path, new String(response.body(), StandardCharsets.UTF_8))
                .isEqualTo(200);
        return new Timed(response.body(), millis);
    }

    /**
     * Every Haem/Chem result received in the 180 days, released or not (the expected rows, plan S3.1 amended), straight
     * from the database.
     */
    private static long expectedRows() {
        return application
                .getBean(JdbcClient.class)
                .sql("""
                        SELECT count(*) FROM result r JOIN department d ON d.id = r.department_id
                         WHERE d.code = 'haem-chem'
                           AND r.received_at >= :from AND r.received_at < :to
                        """)
                .param("from", FIRST.atStartOfDay(GUYANA).toOffsetDateTime())
                .param("to", ANCHOR.plusDays(1).atStartOfDay(GUYANA).toOffsetDateTime())
                .query(Long.class)
                .single();
    }

    /** Adds a line to the startup timeline: milliseconds since the start began, and what happened. */
    private static synchronized void mark(String what) {
        TIMELINE_LINES.add(
                "+%d ms %s".formatted(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos), what));
    }

    /**
     * Waits until the startup work has finished: no other database session active (autovacuum workers included) and no
     * rollup or backfill thread running, for 3 seconds in a row (at most 2 minutes). What was still busy is recorded in
     * the timeline, so a slow first export can be told apart from contention with startup work.
     */
    private static void awaitQuietStartup() throws InterruptedException {
        JdbcClient jdbc = application.getBean(JdbcClient.class);
        java.util.Set<String> seen = new java.util.TreeSet<>();
        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(2);
        int quiet = 0;
        while (quiet < 6 && System.nanoTime() < deadline) {
            List<String> busy =
                    new ArrayList<>(jdbc.sql("""
                            SELECT backend_type || ' ' || coalesce(state, '') || ' ' || coalesce(wait_event, '')
                                   || ': ' || left(regexp_replace(coalesce(query, ''), '\\s+', ' ', 'g'), 60)
                              FROM pg_stat_activity
                             WHERE pid <> pg_backend_pid()
                               AND (state = 'active' OR backend_type = 'autovacuum worker')
                            """).query(String.class).list());
            Thread.getAllStackTraces().keySet().stream()
                    .filter(thread -> thread.getName().startsWith("rollup-build")
                            || thread.getName().startsWith("qc-backfill"))
                    .filter(thread -> thread.getState() == Thread.State.RUNNABLE)
                    .forEach(thread -> busy.add("thread " + thread.getName()));
            seen.addAll(busy);
            quiet = busy.isEmpty() ? quiet + 1 : 0;
            Thread.sleep(500);
        }
        mark((quiet >= 6 ? "startup work finished (quiet for 3 s)" : "still busy after 2 minutes")
                + "; busy while waiting: " + (seen.isEmpty() ? "nothing" : String.join(" | ", seen)));
    }

    /**
     * S3.1 review round 2: right after the seed the tables may have no statistics yet (autoanalyze has not run), and
     * the export's count and rows were then planned as a join of the samples by department with a filter, once per
     * result: 20 to 55 seconds. The count now reads {@code result} alone (no join at all), and the rows join the sample
     * by its id only, so neither plan can reach the samples through their department index or filter them per result,
     * whatever the statistics. The tables' statistics state is recorded in the timeline.
     */
    private static void assertTheExportPlansNeverFilterSamplesByDepartment() {
        JdbcClient jdbc = application.getBean(JdbcClient.class);
        List<String> statistics = jdbc.sql("""
                        SELECT c.relname || (CASE WHEN c.reltuples = -1 AND NOT EXISTS (
                                                           SELECT 1 FROM pg_statistic s WHERE s.starelid = c.oid)
                                                  THEN ' no statistics' ELSE ' has statistics' END)
                          FROM pg_class c
                         WHERE c.oid IN ('result'::regclass, 'sample'::regclass, 'patient'::regclass)
                         ORDER BY c.relname
                        """).query(String.class).list();
        mark("table statistics before the first export: " + String.join(", ", statistics));
        assertThat(statistics)
                .as("the plans are checked in the worst case: no statistics on the export's tables")
                .containsExactly("patient no statistics", "result no statistics", "sample no statistics");
        UUID haemChem = jdbc.sql("SELECT id FROM department WHERE code = 'haem-chem'")
                .query(UUID.class)
                .single();
        assertThat(plan(jdbc, ExportJdbc.COUNT, haemChem))
                .as("the export count's plan")
                .contains("on result")
                .doesNotContain("Nested Loop")
                .doesNotContain("Hash Join")
                .doesNotContain("Merge Join")
                .doesNotContain("sample")
                .doesNotContain("patient");
        String rows = plan(jdbc, ExportJdbc.ROWS, haemChem);
        mark("plan of the export rows: " + rows.replace('\n', ' ').replaceAll("\\s+", " "));
        assertThat(rows)
                .as("the export rows' plan")
                .doesNotContain("sample_department_received_at_idx")
                .doesNotContain("Join Filter");
    }

    private static String plan(JdbcClient jdbc, String sql, UUID department) {
        return String.join(
                "\n",
                jdbc.sql("EXPLAIN " + sql)
                        .param("department", department)
                        .param("allowed", new UUID[] {department})
                        .param("from", FIRST.atStartOfDay(GUYANA).toOffsetDateTime())
                        .param("to", ANCHOR.plusDays(1).atStartOfDay(GUYANA).toOffsetDateTime())
                        .query(String.class)
                        .list());
    }

    /** A thread dump of the application and the database's sessions, for a request that runs long. */
    private static void dumpStall(String label) {
        List<String> lines = new ArrayList<>();
        lines.add("still running after " + STALL_DUMP_AFTER_MILLIS + " ms or more: " + label + " at " + Instant.now());
        // Requests run on virtual threads, which Thread.getAllStackTraces does not list: the JDK's own thread dump
        // (as jcmd Thread.dump_to_file) includes them.
        Path threads =
                TIMELINE.resolveSibling("stall-" + label + "-threads-" + STALL_DUMPS.incrementAndGet() + ".json");
        try {
            Files.createDirectories(threads.getParent());
            Files.deleteIfExists(threads);
            java.lang.management.ManagementFactory.getPlatformMXBean(com.sun.management.HotSpotDiagnosticMXBean.class)
                    .dumpThreads(
                            threads.toAbsolutePath().toString(),
                            com.sun.management.HotSpotDiagnosticMXBean.ThreadDumpFormat.JSON);
            lines.add("thread dump (virtual threads included): " + threads);
        } catch (IOException | RuntimeException failure) {
            lines.add("thread dump not written: " + failure.getClass().getName());
        }
        try {
            application
                    .getBean(JdbcClient.class)
                    .sql("""
                            SELECT pid || ' ' || backend_type || ' ' || coalesce(state, '') || ' '
                                   || coalesce(wait_event_type, '') || '/' || coalesce(wait_event, '') || ' age='
                                   || coalesce(CAST(now() - query_start AS text), '') || ': '
                                   || left(regexp_replace(coalesce(query, ''), '\\s+', ' ', 'g'), 160)
                              FROM pg_stat_activity WHERE pid <> pg_backend_pid()
                            """)
                    .query(String.class)
                    .list()
                    .forEach(row -> lines.add("pg " + row));
        } catch (RuntimeException failure) {
            lines.add("pg activity unavailable: " + failure.getClass().getName());
        }
        try {
            Path file = TIMELINE.resolveSibling("stall-" + label + ".txt");
            Files.createDirectories(file.getParent());
            Files.write(file, lines, StandardCharsets.UTF_8);
            System.out.println("[export timing] stall dump written: " + file);
        } catch (IOException failure) {
            System.out.println("[export timing] stall dump not written: "
                    + failure.getClass().getName());
        }
    }

    /** Writes the cold and the warm timings to files of their own and prints them (no identifiers). */
    private static void record(Measurements measured) throws IOException {
        String heading = "Haem/Chem export, " + FIRST + " to " + ANCHOR + " (180 days, seeded), " + measured.rows()
                + " rows; local target " + TARGET_MILLIS + " ms (warm)";
        List<String> cold =
                new ArrayList<>(List.of(heading, "cold (first request after startup): " + line(measured, 0)));
        List<String> warm = new ArrayList<>(List.of(heading));
        for (int attempt = 1; attempt < ATTEMPTS; attempt++) {
            warm.add("warm attempt " + (attempt + 1) + ": " + line(measured, attempt));
        }
        Files.createDirectories(COLD_TIMINGS.getParent());
        Files.write(COLD_TIMINGS, cold, StandardCharsets.UTF_8);
        Files.write(WARM_TIMINGS, warm, StandardCharsets.UTF_8);
        cold.forEach(text -> System.out.println("[export timing] " + text));
        warm.subList(1, warm.size()).forEach(text -> System.out.println("[export timing] " + text));
    }

    private static String line(Measurements measured, int attempt) {
        Timed csv = measured.csv().get(attempt);
        Timed xlsx = measured.xlsx().get(attempt);
        return "csv %d ms (%d bytes), xlsx %d ms (%d bytes)"
                .formatted(csv.millis(), csv.body().length, xlsx.millis(), xlsx.body().length);
    }

    private static List<CSVRecord> csv(byte[] body) throws IOException {
        assertThat(body[0] & 0xFF).isEqualTo(0xEF);
        try (CSVParser parser = CSVParser.parse(
                new InputStreamReader(new ByteArrayInputStream(body, 3, body.length - 3), StandardCharsets.UTF_8),
                CSVFormat.RFC4180)) {
            return parser.getRecords();
        }
    }

    private static long summaryRows(Workbook workbook) {
        for (Row row : workbook.getSheet("Summary")) {
            Cell label = row.getCell(0);
            if (label != null
                    && label.getCellType() == CellType.STRING
                    && label.getStringCellValue().equals("Rows")) {
                return (long) row.getCell(1).getNumericCellValue();
            }
        }
        throw new AssertionError("no Rows line in the summary");
    }

    private static String token(String username) throws Exception {
        String body = JSON.writeValueAsString(Map.of("username", username, "password", PASSWORD));
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(URI.create(base + "/api/v1/auth/login"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        return JSON.readTree(response.body()).get("accessToken").asString();
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("the application did not become ready in time");
            }
            try {
                Thread.sleep(200);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while waiting");
            }
        }
    }
}
