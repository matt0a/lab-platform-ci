package gy.gov.moh.nphrl.labplatform.exports.internal;

import static gy.gov.moh.nphrl.labplatform.AmrKpiLookup.kpi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import gy.gov.moh.nphrl.labplatform.SamplesAndResultsApiSupport;
import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The Microbiology culture export (plan S3b.12; tests first), {@code GET /api/v1/exports/{format}?department=micro},
 * through the real API on PostgreSQL 17: who may export (D50), the facility parameter and the order of checks, both
 * formats parsed back with up to three isolates per culture, the summary against the Microbiology dashboard's own
 * answer for the same period and facility, the first-isolate rule across facilities, the identifier, invisible-character
 * and D51 scans, the audit entry, the row limit (set to {@value #MAX_ROWS} here) and one snapshot.
 *
 * <p>Its own context and database (the small row limit and the writer spy), so the form version, facility and
 * department changes some tests make stay here. Every test works in Guyana days of its own ({@link #nextWindow()}), far
 * from any other data; fixtures are written with plain SQL as result entry stores them (S3b.4).
 *
 * <p>Synthetic only: coded patients, standard organism and phenotype vocabulary, illustrative facility codes.
 */
@TestPropertySource(properties = "labplatform.exports.max-rows=" + CultureExportsIT.MAX_ROWS)
@ExtendWith(OutputCaptureExtension.class)
class CultureExportsIT extends SamplesAndResultsApiSupport {

    static final int MAX_ROWS = 12;

    static final UUID MICRO = SeededDepartments.MICRO_ID;
    static final String MICRO_HEAD = "micro.head";
    static final String MICRO_ENTRY = "micro.entry";

    private static final ZoneId GUYANA = ZoneId.of("America/Guyana");
    private static final String EXPORTS = "/api/v1/exports/";
    private static final AtomicInteger NEXT_WINDOW = new AtomicInteger();
    private static final AtomicInteger NEXT_ACCESSION = new AtomicInteger();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String ACCESSION_DAY = "%06d".formatted(RANDOM.nextInt(1_000_000));
    private static final String PATIENT_CODE_ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final DataFormatter FORMATTER = new DataFormatter();

    private static final List<String> HEADERS =
            Arrays.stream(CultureColumn.values()).map(CultureColumn::header).toList();

    private static final Pattern UUID_PATTERN =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern PATIENT_CODE = Pattern.compile("P-[2-9A-HJKMNP-Z]{6}");
    private static final Pattern ACCESSION = Pattern.compile("NPHRL-[0-9]{6}-[0-9]{4}");
    private static final String WORD_JOINER = String.valueOf((char) 0x2060);

    /**
     * An organism code in the organism list that the isolate's form version does not list (A3). Since migration R5 ("the
     * organism key on isolates", step M6.5) every isolate's code is in the organism list, so the case is a listed code
     * that a test-only form version of this class leaves out ({@link #cultureVersionWithout}); no other culture of this
     * class names it.
     */
    private static final String UNLISTED_ORGANISM = "MORGANELLA_MORGANII";

    /** Klebsiella pneumoniae's label in the later form version this class stores (A3). */
    private static final String LATER_LABEL = "Klebsiella pneumoniae, later form label";

    @MockitoSpyBean
    private CultureWriters cultureWriters;

    /** The dashboard configuration: the real one unless a test says otherwise (reset after each test). */
    @MockitoSpyBean
    private DepartmentDashboards departmentDashboards;

    /** The AMR figures of the summary: the real ones unless a test says otherwise (reset after each test). */
    @MockitoSpyBean
    private AmrSummaries amrSummaries;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private ExportSlots slots;

    /** Every request gives its export slot back, whatever its answer. */
    @AfterEach
    void everySlotIsFreeAgain() {
        assertThat(slots.available()).isEqualTo(Integer.parseInt(ExportProperties.DEFAULT_MAX_CONCURRENT));
        assertThat(slots.activeUsers()).isZero();
    }

    // ---- A1: who may export, and isolation ----

    @ParameterizedTest
    @ValueSource(strings = {"csv", "xlsx"})
    void theHeadOfMicrobiologyAndTheDirectorExportAndNobodyElse(String format) throws Exception {
        LocalDate d0 = nextWindow();
        culture(at(d0, 9), patient("F"), "GPH", "BLOOD", null, "NO_GROWTH");
        culture(at(d0, 10), patient("M"), "NARH", "URINE", null, "ORGANISM_ISOLATED", ec(true, "ESBL"));
        haemChemResult(at(d0, 11), "5.4");
        String period = period(d0, 3);
        long audits = exportAudits();

        for (String user : List.of(MICRO_HEAD, DIRECTOR)) {
            MvcResult ok = exportOk(user, format, period);
            assertThat(dataRows(format, ok)).as(user).hasSize(2);
        }
        assertThat(exportAudits()).isEqualTo(audits + 2);

        long before = exportAudits();
        for (String query : List.of(period, period + "&facility=NOPE", period + "&facility=GPH")) {
            assertThat(status(MICRO_ENTRY, format, query))
                    .as("micro.entry " + query)
                    .isEqualTo(403);
            MvcResult admin = export(ADMIN, format, query);
            assertThat(admin.getResponse().getStatus())
                    .as("Admin " + query + ": access is checked before the facility")
                    .isEqualTo(403);
            assertThat(admin.getResponse().getContentAsString()).doesNotContain("Facility not found");
            assertThat(status(HAEM_CHEM_HEAD, format, query))
                    .as("haemchem.head " + query)
                    .isEqualTo(403);
            assertThat(status(SEROLOGY_HEAD, format, query))
                    .as("serology.head " + query)
                    .isEqualTo(403);
        }
        assertThat(exportAudits()).as("no refusal is audited").isEqualTo(before);

        // The Haem/Chem file keeps the S3.1 layout and holds no culture.
        MvcResult haemChem =
                getAs(HAEM_CHEM_HEAD, EXPORTS + "csv?department=haem-chem&from=" + d0 + "&to=" + d0.plusDays(2));
        assertThat(haemChem.getResponse().getStatus()).isEqualTo(200);
        List<CSVRecord> records = csvRecords(haemChem);
        assertThat(records.getFirst().toList())
                .containsExactlyElementsOf(Arrays.stream(ExportColumn.values())
                        .map(ExportColumn::header)
                        .toList());
        assertThat(records).hasSize(2);
        assertThat(records.get(1).get(ExportColumn.TEST_CODE.ordinal())).isEqualTo("glucose");
        assertThat(new String(haemChem.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8))
                .doesNotContain("culture")
                .doesNotContain("ORGANISM_ISOLATED")
                .doesNotContain("GPH");
    }

    /** A13: wherever a seeded user effectively holds EXPORT, it effectively holds DASHBOARD_READ too. */
    @Test
    void everyoneWhoMayExportADepartmentMayReadItsDashboard() {
        List<String> users = jdbc.sql("SELECT username FROM app_user ORDER BY username")
                .query(String.class)
                .list();
        List<UUID> departments =
                jdbc.sql("SELECT id FROM department").query(UUID.class).list();
        assertThat(users).contains(MICRO_HEAD, MICRO_ENTRY, DIRECTOR, ADMIN);
        int exporting = 0;
        for (String user : users) {
            AccessContext access = accessContextOf(user);
            for (UUID department : departments) {
                Set<Permission> held = access.permissionsIn(department);
                if (held.contains(Permission.EXPORT)) {
                    exporting++;
                    assertThat(held).as("%s in %s", user, department).contains(Permission.DASHBOARD_READ);
                }
            }
        }
        assertThat(exporting).as("the check is not vacuous").isPositive();
        assertThat(accessContextOf(MICRO_HEAD).permissionsIn(MICRO)).contains(Permission.EXPORT);
        assertThat(accessContextOf(ADMIN).permissionsIn(MICRO)).doesNotContain(Permission.EXPORT);
    }

    // ---- A2: the facility parameter and the order of checks ----

    @Test
    void theFacilityParameterIsCheckedAfterAccessAndNeverIgnored() throws Exception {
        LocalDate d0 = nextWindow();
        culture(at(d0, 9), patient("F"), "GPH", "BLOOD", null, "NO_GROWTH");
        String period = period(d0, 2);
        jdbc.sql("""
                        INSERT INTO department (id, code, name, sensitivity, restricted, sealed, identified_view)
                        VALUES (:id, 'restricted-fixture', 'Restricted fixture (test only)', 'SENSITIVE', true, false, false)
                        ON CONFLICT (id) DO NOTHING
                        """)
                .param("id", UUID.fromString("01900000-0000-7000-8000-0000000001f1"))
                .update();
        accessContexts.evictDepartments();
        long audits = exportAudits();

        // A facility on a department without the culture layout: 400 after the access checks, never ignored.
        for (String[] request : List.of(
                new String[] {HAEM_CHEM_HEAD, "haem-chem"},
                new String[] {SEROLOGY_HEAD, "serology"},
                new String[] {DIRECTOR, "restricted-fixture"},
                new String[] {DIRECTOR, "haem-chem"})) {
            MvcResult refused =
                    getAs(request[0], EXPORTS + "csv?department=" + request[1] + "&" + period + "&facility=GPH");
            assertThat(refused.getResponse().getStatus()).as(request[1]).isEqualTo(400);
            assertThat(fieldErrors(refused)).containsExactly("facility: is only available for Microbiology exports");
        }
        // Access first: another department's head asking for Haem/Chem with a facility is 403, not 400.
        assertThat(getAs(SEROLOGY_HEAD, EXPORTS + "csv?department=haem-chem&" + period + "&facility=GPH")
                        .getResponse()
                        .getStatus())
                .isEqualTo(403);

        // Unknown and inactive facilities on micro: 404 "Facility not found.", the AMR API's answer.
        for (String facility : List.of("NOPE", "gph")) {
            MvcResult unknown = export(MICRO_HEAD, "csv", period + "&facility=" + facility);
            assertThat(unknown.getResponse().getStatus()).as(facility).isEqualTo(404);
            assertThat(json(unknown).get("detail").asString()).isEqualTo("Facility not found.");
            assertThat(unknown.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                    .isNull();
        }

        // Over 64 characters: 400, together with every other field error.
        MvcResult tooLong = getAs(
                DIRECTOR,
                EXPORTS + "csv?department=" + "x".repeat(65) + "&from=" + d0 + "&to=" + d0.minusDays(1) + "&facility="
                        + "A".repeat(65));
        assertThat(tooLong.getResponse().getStatus()).isEqualTo(400);
        assertThat(fieldErrors(tooLong))
                .containsExactly("department: is too long", "facility: is too long", "to: must not be before from");
        assertThat(fieldErrors(export(MICRO_HEAD, "csv", period + "&facility=" + "A".repeat(65))))
                .containsExactly("facility: is too long");
        assertThat(exportAudits()).as("none of these is audited").isEqualTo(audits);

        // Blank means national.
        MvcResult blank = exportOk(MICRO_HEAD, "csv", period + "&facility=");
        assertThat(blank.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .isEqualTo("attachment; filename=\"micro-all-facilities-" + d0 + "-" + d0.plusDays(1) + ".csv\"");
        assertThat(lastExportDiff().get("facility").isNull()).isTrue();
    }

    // ---- A3, A5, A6, A7: parse-back, the summary, identifiers and D51 ----

    /**
     * Eight cultures in a week, two outside it (one minute before its first day, at the start of the day after): three
     * isolates in position order, one isolate, no-growth, contaminated and rejected rows, an incomplete screen, an
     * organism named by a later form version, an organism its form version does not list, an "other" specimen with a
     * site, and the Guyana day edges.
     */
    @Test
    void bothFormatsHoldEveryCultureWithItsIsolatesAndNothingElse(CapturedOutput output) throws Exception {
        LocalDate d0 = nextWindow();
        LocalDate last = d0.plusDays(6);
        UUID later = laterCultureVersion();
        UUID withoutUnlisted = cultureVersionWithout(UNLISTED_ORGANISM);
        List<Stored> stored = new ArrayList<>();
        stored.add(culture(
                d0.atStartOfDay(GUYANA).toInstant().minusSeconds(60), patient("F"), "GPH", "BLOOD", null, "NO_GROWTH"));
        stored.add(culture(d0.atStartOfDay(GUYANA).toInstant(), patient("F"), "GPH", "BLOOD", null, "NO_GROWTH"));
        stored.add(culture(
                at(d0, 9),
                patient("M"),
                "GPH",
                "BLOOD",
                null,
                "ORGANISM_ISOLATED",
                kp(true, "ESBL", "CRE"),
                ec(false),
                new Isolate("STAPHYLOCOCCUS_AUREUS", true, List.of("MRSA"))));
        stored.add(culture(at(d0, 10), patient("F"), "NARH", "URINE", null, "ORGANISM_ISOLATED", ec(true)));
        stored.add(culture(at(d0, 11), patient("F"), "GPH", "BLOOD", null, "CONTAMINATED"));
        stored.add(culture(at(d0, 12), patient("U"), "NARH", "OTHER", "WOUND", "REJECTED"));
        stored.add(cultureOn(
                later, at(d0.plusDays(1), 9), patient("F"), "GPH", "BLOOD", null, "ORGANISM_ISOLATED", kp(true)));
        stored.add(cultureOn(
                withoutUnlisted,
                at(d0.plusDays(1), 10),
                patient("F"),
                "NARH",
                "URINE",
                null,
                "ORGANISM_ISOLATED",
                new Isolate(UNLISTED_ORGANISM, false, List.of())));
        stored.add(culture(
                last.atTime(23, 59).atZone(GUYANA).toInstant(), patient("M"), "GPH", "BLOOD", null, "NO_GROWTH"));
        stored.add(culture(
                last.plusDays(1).atStartOfDay(GUYANA).toInstant(), patient("F"), "GPH", "BLOOD", null, "NO_GROWTH"));
        String period = period(d0, 7);
        long audits = exportAudits();

        MvcResult csv = exportOk(MICRO_HEAD, "csv", period);
        MvcResult xlsx = exportOk(MICRO_HEAD, "xlsx", period);

        assertThat(csv.getResponse().getContentType()).isEqualTo("text/csv;charset=UTF-8");
        assertThat(csv.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .isEqualTo("attachment; filename=\"micro-all-facilities-" + d0 + "-" + last + ".csv\"");
        assertThat(csv.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        List<List<String>> csvRows = dataRows("csv", csv);
        List<List<String>> xlsxRows = dataRows("xlsx", xlsx);
        assertThat(csvRows).hasSize(8);
        assertThat(xlsxRows).as("Excel rows equal the CSV records").isEqualTo(csvRows);

        String first = d0.toString();
        String second = d0.plusDays(1).toString();
        assertThat(csvRows)
                .containsExactly(
                        List.of(
                                "1",
                                "GPH",
                                "Georgetown Public Hospital",
                                "BLOOD",
                                "NO_GROWTH",
                                first + "T00:00:00-04:00",
                                first + "T02:00:00-04:00",
                                "F",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "true"),
                        List.of(
                                "2",
                                "GPH",
                                "Georgetown Public Hospital",
                                "BLOOD",
                                "ORGANISM_ISOLATED",
                                first + "T09:00:00-04:00",
                                first + "T11:00:00-04:00",
                                "M",
                                "Klebsiella pneumoniae",
                                "true",
                                "ESBL;CRE",
                                "Escherichia coli",
                                "false",
                                "",
                                "Staphylococcus aureus",
                                "true",
                                "MRSA",
                                "true"),
                        List.of(
                                "3",
                                "NARH",
                                "New Amsterdam Regional Hospital",
                                "URINE",
                                "ORGANISM_ISOLATED",
                                first + "T10:00:00-04:00",
                                first + "T12:00:00-04:00",
                                "F",
                                "Escherichia coli",
                                "true",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "true"),
                        List.of(
                                "4",
                                "GPH",
                                "Georgetown Public Hospital",
                                "BLOOD",
                                "CONTAMINATED",
                                first + "T11:00:00-04:00",
                                first + "T13:00:00-04:00",
                                "F",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "true"),
                        List.of(
                                "5",
                                "NARH",
                                "New Amsterdam Regional Hospital",
                                "OTHER",
                                "REJECTED",
                                first + "T12:00:00-04:00",
                                first + "T14:00:00-04:00",
                                "U",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "true"),
                        List.of(
                                "6",
                                "GPH",
                                "Georgetown Public Hospital",
                                "BLOOD",
                                "ORGANISM_ISOLATED",
                                second + "T09:00:00-04:00",
                                second + "T11:00:00-04:00",
                                "F",
                                LATER_LABEL,
                                "true",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "true"),
                        List.of(
                                "7",
                                "NARH",
                                "New Amsterdam Regional Hospital",
                                "URINE",
                                "ORGANISM_ISOLATED",
                                second + "T10:00:00-04:00",
                                second + "T12:00:00-04:00",
                                "F",
                                UNLISTED_ORGANISM,
                                "false",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "true"),
                        List.of(
                                "8",
                                "GPH",
                                "Georgetown Public Hospital",
                                "BLOOD",
                                "NO_GROWTH",
                                last + "T23:59:00-04:00",
                                last.plusDays(1) + "T01:59:00-04:00",
                                "M",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "",
                                "true"));

        // Excel's native cells: a numeric row number, date cells, boolean cells, no cell for a missing isolate.
        try (Workbook workbook = workbook(xlsx)) {
            Row two = workbook.getSheet("Data").getRow(2);
            assertThat(two.getCell(CultureColumn.ROW.ordinal()).getCellType()).isEqualTo(CellType.NUMERIC);
            Cell received = two.getCell(CultureColumn.RECEIVED_AT.ordinal());
            assertThat(DateUtil.isCellDateFormatted(received)).isTrue();
            assertThat(received.getLocalDateTimeCellValue()).isEqualTo(d0.atTime(9, 0));
            assertThat(two.getCell(CultureColumn.ISOLATE_2_SCREEN.ordinal()).getCellType())
                    .isEqualTo(CellType.BOOLEAN);
            assertThat(two.getCell(CultureColumn.SYNTHETIC.ordinal()).getCellType())
                    .isEqualTo(CellType.BOOLEAN);
            Row noGrowth = workbook.getSheet("Data").getRow(1);
            for (int i = CultureColumn.ISOLATE_1_ORGANISM.ordinal();
                    i <= CultureColumn.ISOLATE_3_PHENOTYPES.ordinal();
                    i++) {
                assertThat(noGrowth.getCell(i))
                        .as("isolate cell %d of a no-growth row", i)
                        .isNull();
            }
            assertThat(workbook.getSheet("Data")
                            .getRow(8)
                            .getCell(CultureColumn.RECEIVED_AT.ordinal())
                            .getLocalDateTimeCellValue())
                    .isEqualTo(LocalDateTime.of(last, java.time.LocalTime.of(23, 59)));

            // A5: every figure equals the dashboard's, nationally; "Cultures received" equals the rows.
            assertSummaryEqualsDashboard(workbook, period, 8);
            Map<String, Cell> summary = summary(workbook);
            assertThat(summary.get("Facility").getStringCellValue()).isEqualTo("All facilities");
            assertThat(texts(workbook.getSheet("Summary")))
                    .contains("Microbiology cultures export", "Synthetic data, not for clinical use.");
        }
        // And for each facility.
        List<MvcResult> facilityFiles = new ArrayList<>();
        for (String facility : List.of("GPH", "NARH")) {
            String query = period + "&facility=" + facility;
            MvcResult filtered = exportOk(MICRO_HEAD, "xlsx", query);
            facilityFiles.add(filtered);
            List<List<String>> rows = dataRows("xlsx", filtered);
            assertThat(rows)
                    .allSatisfy(row -> assertThat(row.get(CultureColumn.FACILITY_CODE.ordinal()))
                            .isEqualTo(facility));
            try (Workbook workbook = workbook(filtered)) {
                assertSummaryEqualsDashboard(workbook, query, rows.size());
            }
        }

        // The "other" specimen's site is never exported.
        String csvText = new String(csv.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        assertThat(csvText).doesNotContain("WOUND").doesNotContain("Wound");
        assertThat(allTexts(xlsx)).noneMatch(text -> text.contains("WOUND") || text.contains("Wound"));
        assertThat(HEADERS).doesNotContain("Age band", "Region", "Test", "Test code");

        // The unlisted organism: one warning naming only the class of problem.
        assertThat(output.getAll()).contains("an isolate's organism code is not on its form version's list");
        for (String line : output.getAll().split("\\R")) {
            if (line.contains("organism code is not on its form version")) {
                assertThat(line).doesNotContain(UNLISTED_ORGANISM);
            }
        }

        // A6: no identifier anywhere (cells, headers, summary, columns sheet, file names, audit diffs, log lines).
        List<String> identifiers = new ArrayList<>();
        stored.forEach(culture -> identifiers.addAll(culture.identifiers()));
        List<String> logins =
                jdbc.sql("SELECT username FROM app_user").query(String.class).list();
        List<String> userIds = jdbc.sql("SELECT CAST(id AS text) FROM app_user")
                .query(String.class)
                .list();
        List<String> everything = new ArrayList<>();
        everything.add(csvText);
        everything.addAll(allTexts(xlsx));
        everything.add(csv.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION));
        everything.add(xlsx.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION));
        everything.addAll(exportDiffsSince(audits));
        // A facility-filtered file and its name (privacy review S3b.12, follow-up 5).
        MvcResult facilityFile = facilityFiles.getFirst();
        everything.addAll(allTexts(facilityFile));
        everything.add(facilityFile.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION));
        // Every log line of the exports module: "Export generated", "Export failed", "Export refused" and the culture
        // lines ("Culture export: an isolate's organism code ...", "Culture export refused"). Matched by the module's
        // own message prefixes, so a line another module logs meanwhile (since S3b.11 an "Alert email to" line, from
        // another context's asynchronous alert listener) is never counted here; AlertLogsIT scans those.
        List<String> exportLogLines = output.getAll()
                .lines()
                .filter(line -> line.contains("Export generated:")
                        || line.contains("Export failed:")
                        || line.contains("Export refused:")
                        || line.contains("Culture export"))
                .toList();
        assertThat(exportLogLines.stream().filter(line -> line.contains("Export generated")))
                .as("one log line per export of this test")
                .hasSize(4)
                .allMatch(line -> line.contains("department=micro"));
        assertThat(exportLogLines)
                .as("the unlisted organism's warning is scanned too")
                .anyMatch(line -> line.contains("Culture export: an isolate's organism code"));
        assertThat(exportLogLines)
                .as("no export of this test failed or was refused")
                .noneMatch(line -> line.contains("Export failed") || line.contains("Export refused"));
        everything.addAll(exportLogLines);
        for (String text : everything) {
            for (String identifier : identifiers) {
                assertThat(text).doesNotContain(identifier);
            }
            for (String login : logins) {
                assertThat(text).doesNotContain(login);
            }
            userIds.forEach(id -> assertThat(text).doesNotContain(id));
            assertThat(UUID_PATTERN.matcher(text).find())
                    .as("a UUID in %s", text)
                    .isFalse();
            assertThat(PATIENT_CODE.matcher(text).find()).isFalse();
            assertThat(ACCESSION.matcher(text).find()).isFalse();
            assertThat(text).doesNotContain(WORD_JOINER);
        }
        String log = output.getAll();
        stored.forEach(culture -> {
            assertThat(log).doesNotContain(culture.patientCode()).doesNotContain(culture.accessionNo());
        });
        assertThat(log).contains("facility=all");

        // A7: D51 in both formats.
        assertD51(csv, xlsx);
    }

    // ---- A4, A18: the first-isolate rule ----

    /**
     * The acceptance case: patient X's Klebsiella pneumoniae without CRE at GPH (facility A) on day 1, then with CRE
     * at NARH (facility B) on day 20. The B export lists the CRE culture but its summary does not count that isolate,
     * nor does the national one; the A export counts the first. A different organism at B (E. coli with CRE, day 21) is
     * X's first E. coli and is counted.
     */
    @Test
    void theFirstIsolateIsCountedOnceAcrossFacilitiesWhileTheRowsListEveryCulture() throws Exception {
        LocalDate d0 = nextWindow();
        Patient x = patient("F");
        culture(at(d0, 9), x, "GPH", "BLOOD", null, "ORGANISM_ISOLATED", kp(true));
        culture(at(d0.plusDays(19), 9), x, "NARH", "BLOOD", null, "ORGANISM_ISOLATED", kp(true, "CRE"));
        String period = period(d0, 25);

        try (Workbook b = workbook(exportOk(MICRO_HEAD, "xlsx", period + "&facility=NARH"))) {
            List<List<String>> rows = xlsxRows(b);
            assertThat(rows).hasSize(1);
            assertThat(rows.getFirst().get(CultureColumn.ISOLATE_1_PHENOTYPES.ordinal()))
                    .isEqualTo("CRE");
            Map<String, Cell> summary = summary(b);
            assertThat(summary.get("CRE among Enterobacterales, resistant").getNumericCellValue())
                    .isZero();
            assertThat(summary.get("CRE among Enterobacterales, screened").getNumericCellValue())
                    .isZero();
            assertThat(summary.get("CRE among Enterobacterales").getStringCellValue())
                    .isEqualTo("No isolates");
            assertSummaryEqualsDashboard(b, period + "&facility=NARH", 1);
        }
        try (Workbook a = workbook(exportOk(MICRO_HEAD, "xlsx", period + "&facility=GPH"))) {
            assertThat(summary(a).get("CRE among Enterobacterales, screened").getNumericCellValue())
                    .isEqualTo(1);
            assertThat(summary(a).get("CRE among Enterobacterales, resistant").getNumericCellValue())
                    .isZero();
            assertSummaryEqualsDashboard(a, period + "&facility=GPH", 1);
        }
        try (Workbook national = workbook(exportOk(MICRO_HEAD, "xlsx", period))) {
            assertThat(xlsxRows(national)).hasSize(2);
            assertThat(summary(national)
                            .get("CRE among Enterobacterales, screened")
                            .getNumericCellValue())
                    .isEqualTo(1);
            assertThat(summary(national)
                            .get("CRE among Enterobacterales, resistant")
                            .getNumericCellValue())
                    .isZero();
            assertSummaryEqualsDashboard(national, period, 2);
        }

        // The rule is per patient and organism: X's first E. coli at B is counted there.
        culture(at(d0.plusDays(20), 9), x, "NARH", "URINE", null, "ORGANISM_ISOLATED", ec(true, "CRE"));
        try (Workbook b = workbook(exportOk(MICRO_HEAD, "xlsx", period + "&facility=NARH"))) {
            List<List<String>> rows = xlsxRows(b);
            assertThat(rows).hasSize(2);
            long creInRows = rows.stream()
                    .filter(row -> row.get(CultureColumn.ISOLATE_1_PHENOTYPES.ordinal())
                            .contains("CRE"))
                    .count();
            Map<String, Cell> summary = summary(b);
            assertThat(summary.get("CRE among Enterobacterales, resistant").getNumericCellValue())
                    .isEqualTo(1);
            assertThat(summary.get("CRE among Enterobacterales, screened").getNumericCellValue())
                    .isEqualTo(1);
            assertThat(creInRows)
                    .as("the rows list every culture: at least the counted resistant isolates")
                    .isEqualTo(2);
            assertSummaryEqualsDashboard(b, period + "&facility=NARH", 2);
        }
    }

    /**
     * A18: X's Klebsiella without CRE on the day before the range and with CRE inside it. Only the culture inside the
     * range is listed, and it is X's first in the period, so the summary counts it, as the dashboard does.
     */
    @Test
    void aFirstIsolateBeforeTheRangeStartsDoesNotHideTheOneInside() throws Exception {
        LocalDate d0 = nextWindow();
        Patient x = patient("M");
        culture(at(d0.minusDays(1), 9), x, "GPH", "BLOOD", null, "ORGANISM_ISOLATED", kp(true));
        culture(at(d0.plusDays(2), 9), x, "GPH", "BLOOD", null, "ORGANISM_ISOLATED", kp(true, "CRE"));
        String period = period(d0, 7);

        try (Workbook workbook = workbook(exportOk(MICRO_HEAD, "xlsx", period))) {
            List<List<String>> rows = xlsxRows(workbook);
            assertThat(rows).hasSize(1);
            assertThat(rows.getFirst().get(CultureColumn.ISOLATE_1_PHENOTYPES.ordinal()))
                    .isEqualTo("CRE");
            Map<String, Cell> summary = summary(workbook);
            assertThat(summary.get("CRE among Enterobacterales, resistant").getNumericCellValue())
                    .isEqualTo(1);
            assertThat(summary.get("CRE among Enterobacterales, screened").getNumericCellValue())
                    .isEqualTo(1);
            assertSummaryEqualsDashboard(workbook, period, 1);
        }
    }

    // ---- A17, A19, A20 ----

    /** A17: no cultures (nationally, and at a facility) gives the header only and the empty figures; audited. */
    @ParameterizedTest
    @ValueSource(strings = {"", "&facility=GPH"})
    void anEmptyPeriodGivesTheHeaderAndEmptyFigures(String facility) throws Exception {
        LocalDate d0 = nextWindow();
        // A culture elsewhere, so the facility case is "a facility with none in the period".
        culture(at(d0, 9), patient("F"), "NARH", "BLOOD", null, "NO_GROWTH");
        String period = period(d0, 3) + facility;
        if (facility.isEmpty()) {
            period = period(d0.plusDays(5), 3);
        }
        long audits = exportAudits();

        assertThat(dataRows("csv", exportOk(MICRO_HEAD, "csv", period))).isEmpty();
        MvcResult xlsx = exportOk(MICRO_HEAD, "xlsx", period);
        try (Workbook workbook = workbook(xlsx)) {
            assertThat(xlsxRows(workbook)).isEmpty();
            Map<String, Cell> summary = summary(workbook);
            assertThat(summary.get("Rows").getNumericCellValue()).isZero();
            assertThat(summary.get("Cultures received").getNumericCellValue()).isZero();
            assertThat(summary.get("Blood cultures positive").getStringCellValue())
                    .isEqualTo("No cultures");
            assertThat(summary.get("Cultures positive").getStringCellValue())
                    .as("S3b.15: the all-specimens positivity block")
                    .isEqualTo("No cultures");
            assertThat(summary.get("Blood cultures possibly contaminated").getStringCellValue())
                    .isEqualTo("No cultures");
            for (String label : List.of(
                    "ESBL among Enterobacterales", "CRE among Enterobacterales", "MRSA among Staphylococcus aureus")) {
                assertThat(summary.get(label).getStringCellValue()).isEqualTo("No isolates");
                for (String count : List.of(", resistant", ", screened", ", not screened")) {
                    assertThat(summary.get(label + count).getNumericCellValue()).isZero();
                }
            }
            assertSummaryEqualsDashboard(workbook, period, 0);
        }
        assertThat(exportAudits()).isEqualTo(audits + 2);
        assertThat(lastExportDiff().get("rowCount").asLong()).isZero();
    }

    /** A19: an inactive facility's cultures stay in the national file; filtering by it is 404, not audited. */
    @Test
    void anInactiveFacilitysCulturesAreListedNationallyButCannotBeFilteredBy() throws Exception {
        LocalDate d0 = nextWindow();
        culture(at(d0, 9), patient("F"), "MRH", "BLOOD", null, "NO_GROWTH");
        String period = period(d0, 2);
        long audits = exportAudits();

        try (Deactivated ignored = deactivated("MRH")) {
            MvcResult filtered = export(MICRO_HEAD, "xlsx", period + "&facility=MRH");
            assertThat(filtered.getResponse().getStatus()).isEqualTo(404);
            assertThat(json(filtered).get("detail").asString()).isEqualTo("Facility not found.");
            assertThat(exportAudits()).isEqualTo(audits);

            List<List<String>> rows = dataRows("csv", exportOk(MICRO_HEAD, "csv", period));
            assertThat(rows).hasSize(1);
            assertThat(rows.getFirst().get(CultureColumn.FACILITY_CODE.ordinal()))
                    .isEqualTo("MRH");
            assertThat(rows.getFirst().get(CultureColumn.FACILITY.ordinal())).isEqualTo("Mabaruma Regional Hospital");
        }
    }

    /**
     * Deactivates a configured facility for the duration of a test and restores it on close, as {@code FacilitiesIT}
     * does, so no other test of this class meets it inactive.
     */
    private Deactivated deactivated(String code) {
        assertThat(jdbc.sql("UPDATE facility SET active = false, version = version + 1 WHERE code = :code AND active")
                        .param("code", code)
                        .update())
                .as("an active configured facility")
                .isEqualTo(1);
        return () -> jdbc.sql("UPDATE facility SET active = true, version = version + 1 WHERE code = :code")
                .param("code", code)
                .update();
    }

    @FunctionalInterface
    private interface Deactivated extends AutoCloseable {
        @Override
        void close();
    }

    /** A20: a sample that names no facility is a national row with empty facility cells, counted by the summary. */
    @Test
    void aCultureWithoutAFacilityIsNationalOnly() throws Exception {
        LocalDate d0 = nextWindow();
        culture(at(d0, 9), patient("F"), null, "BLOOD", null, "ORGANISM_ISOLATED", kp(true));
        culture(at(d0, 10), patient("F"), "GPH", "BLOOD", null, "NO_GROWTH");
        String period = period(d0, 2);

        MvcResult national = exportOk(MICRO_HEAD, "xlsx", period);
        List<List<String>> rows = dataRows("xlsx", national);
        assertThat(rows).hasSize(2);
        assertThat(rows.getFirst().get(CultureColumn.FACILITY_CODE.ordinal())).isEmpty();
        assertThat(rows.getFirst().get(CultureColumn.FACILITY.ordinal())).isEmpty();
        try (Workbook workbook = workbook(national)) {
            assertSummaryEqualsDashboard(workbook, period, 2);
        }
        for (String facility : List.of("GPH", "NARH")) {
            List<List<String>> filtered =
                    dataRows("csv", exportOk(MICRO_HEAD, "csv", period + "&facility=" + facility));
            assertThat(filtered)
                    .noneMatch(row ->
                            row.get(CultureColumn.FACILITY_CODE.ordinal()).isEmpty());
        }
    }

    // ---- failing closed (privacy review S3b.12, follow-ups 1, 4 and 7) ----

    /**
     * A department with culture tests whose dashboard file lost its AMR dashboard never falls back to the S3.1 results
     * layout (age band, region): 500, no file, no writer opened, nothing audited, a log line naming the department
     * code only. Also with a facility (the refusal comes before the facility's 400).
     */
    @Test
    void aCultureDepartmentWithoutItsAmrDashboardFailsClosed(CapturedOutput output) throws Exception {
        LocalDate d0 = nextWindow();
        culture(at(d0, 9), patient("F"), "GPH", "BLOOD", null, "NO_GROWTH");
        doReturn(Optional.empty()).when(departmentDashboards).forDepartment(MICRO);
        long audits = exportAudits();

        for (String query : List.of(period(d0, 1), period(d0, 1) + "&facility=GPH")) {
            for (String format : List.of("csv", "xlsx")) {
                MvcResult refused = export(MICRO_HEAD, format, query);
                assertThat(refused.getResponse().getStatus())
                        .as(format + " " + query)
                        .isEqualTo(500);
                assertThat(refused.getResponse().getContentType()).startsWith("application/problem+json");
                assertThat(refused.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                        .isNull();
                assertThat(json(refused).get("title").asString()).isEqualTo(ExportProblems.FAILED_TITLE);
                assertThat(refused.getResponse().getContentAsString())
                        .doesNotContain("Age band")
                        .doesNotContain("GPH");
            }
        }
        verify(cultureWriters, never()).open(any(), any());
        assertThat(exportAudits()).isEqualTo(audits);
        assertThat(output.getAll())
                .contains("Export refused: department=micro, cause=culture tests without an AMR dashboard");
    }

    /**
     * A culture result on another department's sample (data the foreign keys forbid) fails the whole culture export:
     * 500, no file bytes, nothing audited, and one log line with the exception's class only (never its message).
     */
    @Test
    void aCultureOnAnotherDepartmentsSampleFailsTheWholeExport(CapturedOutput output) throws Exception {
        LocalDate d0 = nextWindow();
        culture(at(d0, 9), patient("F"), "GPH", "BLOOD", null, "NO_GROWTH");
        UUID haemChemSample = haemChemResult(at(d0, 8), "5.1");
        long audits = exportAudits();
        UUID broken = null;
        try {
            broken = cultureOnAnotherDepartmentsSample(haemChemSample, at(d0, 10));
            for (String format : List.of("csv", "xlsx")) {
                MvcResult failed = export(MICRO_HEAD, format, period(d0, 1));

                assertThat(failed.getResponse().getStatus()).as(format).isEqualTo(500);
                assertThat(failed.getResponse().getContentType()).startsWith("application/problem+json");
                assertThat(failed.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                        .isNull();
                assertThat(json(failed).get("title").asString()).isEqualTo(ExportProblems.FAILED_TITLE);
                assertThat(failed.getResponse().getContentAsString())
                        .doesNotContain("GPH")
                        .doesNotContain("NO_GROWTH");
                assertThat(output.getAll())
                        .contains("Export failed: department=micro, format=" + format
                                + ", cause=java.lang.IllegalStateException");
            }
            verify(cultureWriters, never()).open(any(), any());
            assertThat(exportAudits()).isEqualTo(audits);
            assertThat(output.getAll()).doesNotContain("sample outside its department");
        } finally {
            if (broken != null) {
                jdbc.sql("DELETE FROM result WHERE id = :id")
                        .param("id", broken)
                        .update();
            }
        }

        // With the broken row gone, the same export succeeds: the failure was that row alone.
        assertThat(dataRows("csv", exportOk(MICRO_HEAD, "csv", period(d0, 1)))).hasSize(1);
    }

    /**
     * A runtime failure of the summary's figures is a 500 with the class name only in the log (never the message, which
     * could quote data); a refusal (403) and a Problem Details answer (404) keep their status. None is audited.
     */
    @Test
    void aFailureOfTheSummaryIsA500AndRefusalsKeepTheirStatus(CapturedOutput output) throws Exception {
        LocalDate d0 = nextWindow();
        culture(at(d0, 9), patient("F"), "GPH", "BLOOD", null, "NO_GROWTH");
        String period = period(d0, 1);
        long audits = exportAudits();

        doThrow(new IllegalStateException("summary failure quoting P-ABCDEF"))
                .when(amrSummaries)
                .summarise(any(), any(), any());
        MvcResult failed = export(MICRO_HEAD, "xlsx", period);
        assertThat(failed.getResponse().getStatus()).isEqualTo(500);
        assertThat(failed.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .isNull();
        assertThat(json(failed).get("title").asString()).isEqualTo(ExportProblems.FAILED_TITLE);
        assertThat(failed.getResponse().getContentAsString()).doesNotContain("P-ABCDEF");
        assertThat(output.getAll())
                .contains("Export failed: department=micro, format=xlsx, cause=java.lang.IllegalStateException")
                .doesNotContain("P-ABCDEF");

        doThrow(new AccessDeniedException("Not permitted in this department."))
                .when(amrSummaries)
                .summarise(any(), any(), any());
        assertThat(status(MICRO_HEAD, "xlsx", period)).isEqualTo(403);

        doThrow(Problems.notFound(ExportProblems.FACILITY_NOT_FOUND))
                .when(amrSummaries)
                .summarise(any(), any(), any());
        MvcResult notFound = export(MICRO_HEAD, "csv", period + "&facility=GPH");
        assertThat(notFound.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(notFound).get("detail").asString()).isEqualTo("Facility not found.");

        verify(cultureWriters, never()).open(any(), any());
        assertThat(exportAudits()).isEqualTo(audits);
    }

    // ---- A9: audit ----

    @Test
    void aSuccessfulCultureExportIsAuditedOnceWithItsFacility() throws Exception {
        LocalDate d0 = nextWindow();
        List<Stored> stored = List.of(
                culture(at(d0, 9), patient("F"), "GPH", "BLOOD", null, "NO_GROWTH"),
                culture(at(d0, 10), patient("F"), "NARH", "BLOOD", null, "NO_GROWTH"));
        long audits = exportAudits();

        MvcResult file = exportOk(DIRECTOR, "xlsx", period(d0, 2) + "&facility=GPH");

        assertThat(file.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .isEqualTo("attachment; filename=\"micro-GPH-" + d0 + "-" + d0.plusDays(1) + ".xlsx\"");
        assertThat(exportAudits()).isEqualTo(audits + 1);
        Map<String, Object> row = jdbc.sql("""
                        SELECT actor_id, entity_type, entity_id, department_id, CAST(diff AS text) AS diff
                          FROM audit_event WHERE action = 'EXPORT_CREATED' ORDER BY occurred_at DESC, id DESC LIMIT 1
                        """).query().singleRow();
        assertThat(row.get("actor_id")).isEqualTo(userId(DIRECTOR));
        assertThat(row.get("entity_type")).isEqualTo("EXPORT");
        assertThat(row.get("entity_id")).isNull();
        assertThat(row.get("department_id")).isEqualTo(MICRO);
        JsonNode diff = JSON.readTree((String) row.get("diff"));
        assertThat(diff.propertyNames())
                .containsExactlyInAnyOrder("format", "preset", "firstDay", "lastDay", "rowCount", "facility");
        assertThat(diff.get("format").asString()).isEqualTo("xlsx");
        assertThat(diff.get("preset").isNull()).isTrue();
        assertThat(diff.get("firstDay").asString()).isEqualTo(d0.toString());
        assertThat(diff.get("lastDay").asString()).isEqualTo(d0.plusDays(1).toString());
        assertThat(diff.get("rowCount").asLong()).isEqualTo(1);
        assertThat(diff.get("facility").asString()).isEqualTo("GPH");
        String text = (String) row.get("diff");
        stored.forEach(
                culture -> culture.identifiers().forEach(id -> assertThat(text).doesNotContain(id)));

        // Haem/Chem keeps exactly the five S3.1 keys.
        getAs(HAEM_CHEM_HEAD, EXPORTS + "csv?department=haem-chem&from=" + d0 + "&to=" + d0);
        assertThat(lastExportDiff().propertyNames())
                .containsExactlyInAnyOrder("format", "preset", "firstDay", "lastDay", "rowCount");
    }

    @ParameterizedTest
    @ValueSource(strings = {"csv", "xlsx"})
    void aGenerationFailureMidFileGives500WithNoFileAndNoAudit(String format) throws Exception {
        LocalDate d0 = nextWindow();
        culture(at(d0, 9), patient("F"), "GPH", "BLOOD", null, "NO_GROWTH");
        culture(at(d0, 10), patient("F"), "GPH", "BLOOD", null, "CONTAMINATED");
        AtomicBoolean closed = new AtomicBoolean();
        AtomicInteger written = new AtomicInteger();
        doAnswer(invocation -> new FailingWriter((CultureFileWriter) invocation.callRealMethod(), written, closed))
                .when(cultureWriters)
                .open(any(), any());
        long audits = exportAudits();

        MvcResult failed = export(MICRO_HEAD, format, period(d0, 1));

        assertThat(failed.getResponse().getStatus()).isEqualTo(500);
        assertThat(failed.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .isNull();
        assertThat(json(failed).get("title").asString()).isEqualTo(ExportProblems.FAILED_TITLE);
        assertThat(failed.getResponse().getContentAsString()).doesNotContain("GPH");
        assertThat(written.get()).isEqualTo(1);
        assertThat(closed).isTrue();
        assertThat(exportAudits()).isEqualTo(audits);
    }

    /** Delegates to a real culture writer and fails on the second data row. */
    private static final class FailingWriter implements CultureFileWriter {

        private final CultureFileWriter real;
        private final AtomicInteger written;
        private final AtomicBoolean closed;

        FailingWriter(CultureFileWriter real, AtomicInteger written, AtomicBoolean closed) {
            this.real = real;
            this.written = written;
            this.closed = closed;
        }

        @Override
        public void begin(CultureExportSummary.Heading heading) throws IOException {
            real.begin(heading);
        }

        @Override
        public void row(CultureExportRow row) throws IOException {
            if (row.row() == 2) {
                throw new IllegalStateException("injected failure mid-file");
            }
            real.row(row);
            written.incrementAndGet();
        }

        @Override
        public void finish(CultureExportSummary summary) throws IOException {
            real.finish(summary);
        }

        @Override
        public void close() throws IOException {
            closed.set(true);
            real.close();
        }
    }

    // ---- A10: the limit and one snapshot ----

    /**
     * Exactly {@value #MAX_ROWS} cultures at GPH and one at NARH: the GPH export is at the limit and accepted, the
     * national one is over it (422, nothing audited). A GPH culture committed while the GPH export is held is in neither
     * its rows nor its summary, whether it is held between the count and the summary ({@code summary}: the summary's
     * figures come from the count's snapshot) or between the summary and the first row ({@code rows}); a new GPH export
     * then sees it and is over the limit.
     */
    @ParameterizedTest
    @ValueSource(strings = {"summary", "rows"})
    void theLimitCountsWithTheFacilityFilterAndOneSnapshotHoldsTheRowsAndTheSummary(String hold) throws Exception {
        LocalDate d0 = nextWindow();
        for (int i = 0; i < MAX_ROWS; i++) {
            culture(at(d0, 8).plusSeconds(60L * i), patient("F"), "GPH", "BLOOD", null, "NO_GROWTH");
        }
        culture(at(d0, 9), patient("F"), "NARH", "BLOOD", null, "NO_GROWTH");
        String period = period(d0, 2);
        long audits = exportAudits();

        MvcResult over = export(MICRO_HEAD, "xlsx", period);
        assertThat(over.getResponse().getStatus()).isEqualTo(422);
        assertThat(over.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .isNull();
        assertThat(json(over).get("maxRows").asInt()).isEqualTo(MAX_ROWS);
        assertThat(exportAudits()).isEqualTo(audits);

        CountDownLatch paused = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        org.mockito.stubbing.Answer<Object> wait = invocation -> {
            paused.countDown();
            assertThat(resume.await(60, TimeUnit.SECONDS)).isTrue();
            return invocation.callRealMethod();
        };
        if (hold.equals("summary")) {
            // After the count, before the summary's figures are read.
            doAnswer(wait).when(amrSummaries).summarise(any(), any(), any());
        } else {
            // After the summary, before the first row is written.
            doAnswer(wait).when(cultureWriters).open(any(), any());
        }
        MvcResult held;
        ExecutorService thread = Executors.newSingleThreadExecutor();
        try {
            Future<MvcResult> export = thread.submit(() -> export(MICRO_HEAD, "xlsx", period + "&facility=GPH"));
            assertThat(paused.await(30, TimeUnit.SECONDS)).isTrue();
            // Committed now, received before every other GPH culture: it would be row 1, and one over the limit.
            culture(at(d0, 7), patient("F"), "GPH", "BLOOD", null, "ORGANISM_ISOLATED", kp(true, "CRE"));
            resume.countDown();
            held = export.get(60, TimeUnit.SECONDS);
        } finally {
            resume.countDown();
            thread.shutdownNow();
        }
        assertThat(held.getResponse().getStatus())
                .as(held.getResponse().getContentAsString())
                .isEqualTo(200);
        try (Workbook workbook = workbook(held)) {
            List<List<String>> rows = xlsxRows(workbook);
            assertThat(rows).hasSize(MAX_ROWS);
            assertThat(rows)
                    .noneMatch(row ->
                            row.get(CultureColumn.CULTURE_RESULT.ordinal()).equals("ORGANISM_ISOLATED"));
            Map<String, Cell> summary = summary(workbook);
            assertThat(summary.get("Rows").getNumericCellValue()).isEqualTo(MAX_ROWS);
            assertThat(summary.get("Cultures received").getNumericCellValue()).isEqualTo(MAX_ROWS);
            assertThat(summary.get("Blood cultures positive, number positive").getNumericCellValue())
                    .isZero();
            assertThat(summary.get("CRE among Enterobacterales, screened").getNumericCellValue())
                    .isZero();
            assertThat(summary.get("CRE among Enterobacterales, resistant").getNumericCellValue())
                    .isZero();
        }
        assertThat(exportAudits()).isEqualTo(audits + 1);
        assertThat(lastExportDiff().get("rowCount").asLong()).isEqualTo(MAX_ROWS);

        Mockito.reset(cultureWriters, amrSummaries);
        assertThat(status(MICRO_HEAD, "csv", period + "&facility=GPH")).isEqualTo(422);
        assertThat(exportAudits()).isEqualTo(audits + 1);
    }

    // ---- the summary against the dashboard (A5) ----

    /**
     * Every figure of the workbook's summary equals {@code GET /api/v1/departments/micro/dashboard} for the same period
     * and facility: culture counts, both rates with their bounds and counts ("No cultures" for a zero denominator), and
     * each phenotype's counts with its share and bounds or its state; "Cultures received" equals the data rows.
     */
    private void assertSummaryEqualsDashboard(Workbook workbook, String query, long rows) throws Exception {
        MvcResult answer = getAs(MICRO_HEAD, "/api/v1/departments/micro/dashboard?" + query);
        assertThat(answer.getResponse().getStatus())
                .as(answer.getResponse().getContentAsString())
                .isEqualTo(200);
        JsonNode kpis = json(answer).get("kpis");
        Map<String, Cell> summary = summary(workbook);
        assertThat(summary.get("Rows").getNumericCellValue()).isEqualTo(rows);
        assertThat(xlsxRows(workbook)).hasSize(Math.toIntExact(rows));

        JsonNode cultures = kpi(kpis, "amr.cultures", null).at("/amr/value");
        long count = cultures.get("count").asLong();
        long rejected = 0;
        for (JsonNode category : cultures.get("categories")) {
            if (category.get("category").asString().equals("REJECTED")) {
                rejected = category.get("count").asLong();
            }
        }
        assertThat(summary.get("Cultures received").getNumericCellValue()).isEqualTo(count);
        assertThat(count).as("Cultures received equals the rows").isEqualTo(rows);
        assertThat(summary.get("Cultures performed").getNumericCellValue()).isEqualTo(count - rejected);
        assertThat(summary.get("Cultures rejected (not cultured)").getNumericCellValue())
                .isEqualTo(rejected);

        // S3b.15: the all-specimens positivity block, from the dashboard's KPI without a specimen.
        assertRate(
                summary,
                "Cultures positive",
                "number positive",
                "cultures",
                kpi(kpis, "amr.positivity", null).at("/amr/value/rate"));
        assertRate(
                summary,
                "Blood cultures positive",
                "number positive",
                "blood cultures",
                kpi(kpis, "amr.positivity", "BLOOD").at("/amr/value/rate"));
        assertRate(
                summary,
                "Blood cultures possibly contaminated",
                "number possibly contaminated",
                "blood cultures",
                kpi(kpis, "amr.contamination", null).at("/amr/value/rate"));

        Map<String, String> labels = CultureExportSummary.PHENOTYPE_LABELS;
        for (JsonNode share : kpi(kpis, "amr.priority_resistance", null).at("/amr/value/phenotypes")) {
            String label = labels.get(share.get("phenotype").asString());
            long resistant = share.get("resistant").asLong();
            long screened = share.get("screened").asLong();
            long notScreened = share.get("notScreened").asLong();
            assertThat(summary.get(label + ", resistant").getNumericCellValue()).isEqualTo(resistant);
            assertThat(summary.get(label + ", screened").getNumericCellValue()).isEqualTo(screened);
            assertThat(summary.get(label + ", not screened").getNumericCellValue())
                    .isEqualTo(notScreened);
            if (share.get("tooFewIsolates").asBoolean()) {
                String state = screened == 0 && notScreened == 0 ? "No isolates" : "Too few isolates";
                for (String line : List.of(label, label + ", 95% interval, lower", label + ", 95% interval, upper")) {
                    assertThat(summary.get(line).getStringCellValue()).as(line).isEqualTo(state);
                }
            } else {
                assertThat(summary.get(label).getNumericCellValue())
                        .isEqualTo(share.get("share").asDouble());
                assertThat(summary.get(label + ", 95% interval, lower").getNumericCellValue())
                        .isEqualTo(share.get("lower").asDouble());
                assertThat(summary.get(label + ", 95% interval, upper").getNumericCellValue())
                        .isEqualTo(share.get("upper").asDouble());
            }
        }
    }

    private static void assertRate(
            Map<String, Cell> summary, String label, String numeratorLabel, String noun, JsonNode rate) {
        long denominator = rate.get("denominator").asLong();
        if (denominator == 0) {
            for (String line : List.of(label, label + ", 95% interval, lower", label + ", 95% interval, upper")) {
                assertThat(summary.get(line).getStringCellValue()).as(line).isEqualTo("No cultures");
            }
        } else {
            assertThat(summary.get(label).getNumericCellValue())
                    .isEqualTo(rate.get("rate").asDouble());
            assertThat(summary.get(label + ", 95% interval, lower").getNumericCellValue())
                    .isEqualTo(rate.get("lower").asDouble());
            assertThat(summary.get(label + ", 95% interval, upper").getNumericCellValue())
                    .isEqualTo(rate.get("upper").asDouble());
        }
        assertThat(summary.get(label + ", " + numeratorLabel).getNumericCellValue())
                .isEqualTo(rate.get("numerator").asLong());
        assertThat(summary.get(label + ", " + noun + " performed").getNumericCellValue())
                .isEqualTo(denominator);
        // The API's own low-confidence mark (0 < n < 30) writes the note, and only then.
        if (rate.get("lowConfidence").asBoolean()) {
            assertThat(summary.get(label + ", note").getStringCellValue())
                    .isEqualTo("Fewer than 30 performed " + noun + ": the interval is wide.");
        } else {
            assertThat(summary).doesNotContainKey(label + ", note");
        }
    }

    // ---- D51 (A7) ----

    /**
     * (1) Each pinned phenotype meaning appears exactly once in the whole file, in its <i>Columns</i> cell (and never in
     * the CSV). (2) With those six cells left out, no cell, header, summary line or <i>Columns</i> text matches the shared
     * D51 lists (agents and choice wording; treatment, isolation and prescribing words). The lists are the files the
     * frontend tests read too ({@code src/test/resources/d51/}).
     */
    private static void assertD51(MvcResult csv, MvcResult xlsx) throws IOException {
        Pattern banned = D51Lists.pattern(D51Lists.BANNED_WORDS);
        Pattern treatment = D51Lists.pattern(D51Lists.TREATMENT_WORDS);
        List<String> meanings = CultureColumn.PHENOTYPE_MEANINGS.stream()
                .map(CultureColumn.CodeMeaning::meaning)
                .toList();
        assertThat(meanings).hasSize(6);

        String csvText = new String(csv.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        assertThat(banned.matcher(csvText).find()).as("D51 wording in the CSV").isFalse();
        assertThat(treatment.matcher(csvText).find())
                .as("treatment wording in the CSV")
                .isFalse();
        meanings.forEach(meaning -> assertThat(csvText).doesNotContain(meaning));
        // Export-only: clindamycin, methicillin and the carbapenems appear in no CSV text and no file name.
        assertThat(D51Lists.EXPORT_ONLY.matcher(csvText).find())
                .as("a resistance class name in the CSV")
                .isFalse();
        for (MvcResult file : List.of(csv, xlsx)) {
            assertThat(D51Lists.EXPORT_ONLY
                            .matcher(file.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                            .find())
                    .isFalse();
        }

        try (Workbook workbook = workbook(xlsx)) {
            List<String> cells = new ArrayList<>();
            for (Sheet sheet : workbook) {
                for (Row row : sheet) {
                    for (Cell cell : row) {
                        if (cell.getCellType() == CellType.STRING) {
                            cells.add(sheet.getSheetName() + "|" + cell.getStringCellValue());
                        }
                    }
                }
            }
            for (String meaning : meanings) {
                assertThat(cells.stream().filter(cell -> cell.contains(meaning)))
                        .as(meaning)
                        .containsExactly("Columns|" + meaning);
            }
            List<String> rest = cells.stream()
                    .filter(cell -> !meanings.contains(cell.substring(cell.indexOf('|') + 1)))
                    .toList();
            assertThat(rest).hasSize(cells.size() - 6);
            assertThat(rest).isNotEmpty().noneMatch(cell -> banned.matcher(cell).find());
            assertThat(rest).noneMatch(cell -> treatment.matcher(cell).find());
            // Export-only: outside the exact meaning cells, no cell names clindamycin, methicillin or a carbapenem.
            assertThat(rest)
                    .noneMatch(cell -> D51Lists.EXPORT_ONLY.matcher(cell).find());
            assertThat(meanings.stream()
                            .filter(meaning ->
                                    D51Lists.EXPORT_ONLY.matcher(meaning).find()))
                    .as("the check is not vacuous")
                    .hasSize(3);
            // The lists do catch the agents inside the meaning cells, so the check above is not vacuous.
            assertThat(meanings).anyMatch(meaning -> banned.matcher(meaning).find());
        }
    }

    // ---- fixtures ----

    record Isolate(String organism, boolean screenComplete, List<String> phenotypes) {}

    record Patient(UUID id, String code) {}

    /** What one stored culture is known by: the identifiers the privacy checks look for. */
    record Stored(String patientCode, String accessionNo, UUID patientId, UUID resultId, UUID sampleId) {

        List<String> identifiers() {
            return List.of(patientCode, accessionNo, patientId.toString(), resultId.toString(), sampleId.toString());
        }
    }

    static Isolate kp(boolean screenComplete, String... phenotypes) {
        return new Isolate("KLEBSIELLA_PNEUMONIAE", screenComplete, List.of(phenotypes));
    }

    static Isolate ec(boolean screenComplete, String... phenotypes) {
        return new Isolate("ESCHERICHIA_COLI", screenComplete, List.of(phenotypes));
    }

    private Patient patient(String sex) {
        String code = patientCode();
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO patient (id, patient_code, sex, age_band, region, created_at)
                        VALUES (:id, :code, :sex, '25-34', 6, now())
                        """).param("id", id).param("code", code).param("sex", sex).update();
        return new Patient(id, code);
    }

    private Stored culture(
            Instant receivedAt,
            Patient patient,
            String facility,
            String specimen,
            String specimenOther,
            String category,
            Isolate... isolates) {
        return cultureOn(null, receivedAt, patient, facility, specimen, specimenOther, category, isolates);
    }

    /**
     * A Microbiology sample and its culture result with its isolates, as result entry stores them (S3b.4), entered two
     * hours after receipt, on form version {@code formSchema} (null: the current one).
     */
    private Stored cultureOn(
            UUID formSchema,
            Instant receivedAt,
            Patient patient,
            String facility,
            String specimen,
            String specimenOther,
            String category,
            Isolate... isolates) {
        UUID test = cultureTest();
        UUID schema = formSchema != null
                ? formSchema
                : jdbc.sql("SELECT current_form_schema_id FROM test_definition WHERE id = :id")
                        .param("id", test)
                        .query(UUID.class)
                        .single();
        UUID facilityId = facility == null
                ? null
                : jdbc.sql("SELECT id FROM facility WHERE code = :code")
                        .param("code", facility)
                        .query(UUID.class)
                        .single();
        UUID sample = UUID.randomUUID();
        UUID result = UUID.randomUUID();
        String accession = accessionNo();
        OffsetDateTime received = receivedAt.atOffset(ZoneOffset.UTC);
        jdbc.sql("""
                        INSERT INTO sample (id, accession_no, patient_id, department_id, received_at, priority,
                                            created_at, facility_id)
                        VALUES (:id, :accession, :patient, :department, :receivedAt, 'ROUTINE', now(),
                                CAST(:facility AS uuid))
                        """)
                .param("id", sample)
                .param("accession", accession)
                .param("patient", patient.id())
                .param("department", MICRO)
                .param("receivedAt", received)
                .param("facility", facilityId)
                .update();
        ObjectNode attributes = JSON.createObjectNode();
        attributes.put("specimen", specimen);
        if (specimenOther != null) {
            attributes.put("specimen_other", specimenOther);
        }
        attributes.put("category", category);
        if (isolates.length > 0) {
            var entries = attributes.putArray("isolates");
            for (Isolate isolate : isolates) {
                ObjectNode entry = entries.addObject();
                entry.put("organism", isolate.organism());
                entry.put("screen_complete", isolate.screenComplete());
                if (isolate.screenComplete()) {
                    var phenotypes = entry.putArray("phenotypes");
                    isolate.phenotypes().forEach(phenotypes::add);
                }
            }
        }
        jdbc.sql("""
                        INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                            received_at, interpretation, attributes, status, entered_by, entered_at,
                                            released_at)
                        VALUES (:id, :sample, :department, :test, :schema, :receivedAt, :category,
                                CAST(:attributes AS jsonb), 'ENTERED', :enteredBy, :enteredAt, :enteredAt)
                        """)
                .param("id", result)
                .param("sample", sample)
                .param("department", MICRO)
                .param("test", test)
                .param("schema", schema)
                .param("receivedAt", received)
                .param("category", category)
                .param("attributes", JSON.writeValueAsString(attributes))
                .param("enteredBy", userId(MICRO_ENTRY))
                .param("enteredAt", receivedAt.plusSeconds(7200).atOffset(ZoneOffset.UTC))
                .update();
        for (int i = 0; i < isolates.length; i++) {
            jdbc.sql("""
                            INSERT INTO result_isolate (id, result_id, department_id, position, organism_code,
                                                        screen_complete, phenotypes)
                            VALUES (:id, :result, :department, CAST(:position AS smallint), :organism, :screen,
                                    CAST(:phenotypes AS text[]))
                            """)
                    .param("id", UUID.randomUUID())
                    .param("result", result)
                    .param("department", MICRO)
                    .param("position", i + 1)
                    .param("organism", isolates[i].organism())
                    .param("screen", isolates[i].screenComplete())
                    .param("phenotypes", isolates[i].phenotypes().toArray(String[]::new))
                    .update();
        }
        return new Stored(patient.code(), accession, patient.id(), result, sample);
    }

    /**
     * A Microbiology culture result on {@code haemChemSample} (a sample of another department), written with the foreign
     * key triggers off in a transaction of its own (they are back on for the next transaction on the connection), as
     * {@code ExportsIT} writes its broken rows. Returns its id; the caller deletes it.
     */
    private UUID cultureOnAnotherDepartmentsSample(UUID haemChemSample, Instant receivedAt) {
        UUID test = cultureTest();
        UUID schema = jdbc.sql("SELECT current_form_schema_id FROM test_definition WHERE id = :id")
                .param("id", test)
                .query(UUID.class)
                .single();
        UUID id = UuidV7.next();
        UUID enteredBy = userId(MICRO_ENTRY);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.sql("SET LOCAL session_replication_role = replica").update();
            jdbc.sql("""
                            INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                                received_at, interpretation, attributes, status, entered_by,
                                                entered_at, released_at)
                            VALUES (:id, :sample, :department, :test, :schema, :receivedAt, 'NO_GROWTH',
                                    CAST('{"specimen":"BLOOD","category":"NO_GROWTH"}' AS jsonb), 'ENTERED',
                                    :enteredBy, :receivedAt, :receivedAt)
                            """)
                    .param("id", id)
                    .param("sample", haemChemSample)
                    .param("department", MICRO)
                    .param("test", test)
                    .param("schema", schema)
                    .param("receivedAt", receivedAt.atOffset(ZoneOffset.UTC))
                    .param("enteredBy", enteredBy)
                    .update();
        });
        return id;
    }

    /** A Haem/Chem glucose result of a new coded patient, with plain SQL; returns its sample's id. */
    private UUID haemChemResult(Instant receivedAt, String value) {
        UUID test = jdbc.sql("SELECT id FROM test_definition WHERE department_id = :department AND code = 'glucose'")
                .param("department", HAEM_CHEM)
                .query(UUID.class)
                .single();
        UUID schema = jdbc.sql("SELECT current_form_schema_id FROM test_definition WHERE id = :id")
                .param("id", test)
                .query(UUID.class)
                .single();
        Patient patient = patient("F");
        UUID sample = UUID.randomUUID();
        OffsetDateTime received = receivedAt.atOffset(ZoneOffset.UTC);
        jdbc.sql("""
                        INSERT INTO sample (id, accession_no, patient_id, department_id, received_at, priority,
                                            created_at)
                        VALUES (:id, :accession, :patient, :department, :receivedAt, 'ROUTINE', now())
                        """)
                .param("id", sample)
                .param("accession", accessionNo())
                .param("patient", patient.id())
                .param("department", HAEM_CHEM)
                .param("receivedAt", received)
                .update();
        jdbc.sql("""
                        INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                            received_at, value_numeric, status, entered_by, entered_at, released_at)
                        VALUES (:id, :sample, :department, :test, :schema, :receivedAt, :value, 'ENTERED',
                                :enteredBy, :receivedAt, :receivedAt)
                        """)
                .param("id", UUID.randomUUID())
                .param("sample", sample)
                .param("department", HAEM_CHEM)
                .param("test", test)
                .param("schema", schema)
                .param("receivedAt", received)
                .param("value", new java.math.BigDecimal(value))
                .param("enteredBy", userId(HAEM_CHEM_ENTRY))
                .update();
        return sample;
    }

    private UUID cultureTest() {
        return jdbc.sql("SELECT id FROM test_definition WHERE department_id = :department AND code = 'culture'")
                .param("department", MICRO)
                .query(UUID.class)
                .single();
    }

    /**
     * A later version of the culture form, stored for this class's database only (never the test's current version):
     * the current schema with Klebsiella pneumoniae labelled {@value #LATER_LABEL}. Returns its id.
     */
    private UUID laterCultureVersion() {
        UUID test = cultureTest();
        UUID current = jdbc.sql("SELECT current_form_schema_id FROM test_definition WHERE id = :id")
                .param("id", test)
                .query(UUID.class)
                .single();
        String schemaText = jdbc.sql("SELECT CAST(schema AS text) FROM form_schema WHERE id = :id")
                .param("id", current)
                .query(String.class)
                .single();
        ObjectNode schema = (ObjectNode) JSON.readTree(schemaText);
        ((ObjectNode) schema.at("/properties/isolates/items/properties/organism/x-enum-labels"))
                .put("KLEBSIELLA_PNEUMONIAE", LATER_LABEL);
        int version = jdbc.sql("SELECT max(version) + 1 FROM form_schema WHERE test_definition_id = :test")
                .param("test", test)
                .query(Integer.class)
                .single();
        UUID id = UuidV7.next();
        jdbc.sql("""
                        INSERT INTO form_schema
                            (id, department_id, test_definition_id, version, schema, ui, checksum, created_at)
                        SELECT :id, department_id, test_definition_id, :version, CAST(:schema AS jsonb), ui,
                               :checksum, now()
                          FROM form_schema WHERE id = :current
                        """)
                .param("id", id)
                .param("version", version)
                .param("schema", JSON.writeValueAsString(schema))
                .param("checksum", "e".repeat(64))
                .param("current", current)
                .update();
        return id;
    }

    /**
     * A version of the culture form that does not list {@code organism}, stored for this class's database only (never
     * the test's current version), as {@link #laterCultureVersion()} stores its copy: the current schema without the
     * organism in the organism list's {@code enum}, {@code x-enum-labels} and {@code x-enum-groups}, and without its
     * {@code x-panel-exclusions} key. Since migration R5 ("the organism key on isolates", step M6.5) an isolate's code
     * must be in the organism list, so "an organism its form version does not list" is a code of the organism list that
     * the isolate's stored version leaves out. Returns its id.
     */
    private UUID cultureVersionWithout(String organism) {
        UUID test = cultureTest();
        UUID current = jdbc.sql("SELECT current_form_schema_id FROM test_definition WHERE id = :id")
                .param("id", test)
                .query(UUID.class)
                .single();
        String schemaText = jdbc.sql("SELECT CAST(schema AS text) FROM form_schema WHERE id = :id")
                .param("id", current)
                .query(String.class)
                .single();
        ObjectNode schema = (ObjectNode) JSON.readTree(schemaText);
        ObjectNode entry = (ObjectNode) schema.at("/properties/isolates/items/properties/organism");
        tools.jackson.databind.node.ArrayNode codes = (tools.jackson.databind.node.ArrayNode) entry.get("enum");
        for (int i = codes.size() - 1; i >= 0; i--) {
            if (codes.get(i).asString().equals(organism)) {
                codes.remove(i);
            }
        }
        ((ObjectNode) entry.get("x-enum-labels")).remove(organism);
        ((ObjectNode) entry.get("x-enum-groups")).remove(organism);
        JsonNode exclusions = schema.at("/properties/isolates/items/properties/susceptibility/x-panel-exclusions");
        if (exclusions.isObject()) {
            ((ObjectNode) exclusions).remove(organism);
        }
        int version = jdbc.sql("SELECT max(version) + 1 FROM form_schema WHERE test_definition_id = :test")
                .param("test", test)
                .query(Integer.class)
                .single();
        UUID id = UuidV7.next();
        jdbc.sql("""
                        INSERT INTO form_schema
                            (id, department_id, test_definition_id, version, schema, ui, checksum, created_at)
                        SELECT :id, department_id, test_definition_id, :version, CAST(:schema AS jsonb), ui,
                               :checksum, now()
                          FROM form_schema WHERE id = :current
                        """)
                .param("id", id)
                .param("version", version)
                .param("schema", JSON.writeValueAsString(schema))
                .param("checksum", "f".repeat(64))
                .param("current", current)
                .update();
        return id;
    }

    // ---- requests and parsing ----

    /** A period of Guyana days of its own (40 days apart, far from any other test's data). */
    private static LocalDate nextWindow() {
        return LocalDate.of(2005, 1, 3).plusDays(40L * NEXT_WINDOW.getAndIncrement());
    }

    private static Instant at(LocalDate day, int hour) {
        return day.atTime(hour, 0).atZone(GUYANA).toInstant();
    }

    private static String period(LocalDate first, int days) {
        return "from=" + first + "&to=" + first.plusDays(days - 1L);
    }

    private static String accessionNo() {
        return "NPHRL-%s-%04d".formatted(ACCESSION_DAY, NEXT_ACCESSION.incrementAndGet());
    }

    private static String patientCode() {
        StringBuilder code = new StringBuilder("P-");
        for (int i = 0; i < 6; i++) {
            code.append(PATIENT_CODE_ALPHABET.charAt(RANDOM.nextInt(PATIENT_CODE_ALPHABET.length())));
        }
        return code.toString();
    }

    private MvcResult export(String user, String format, String query) throws Exception {
        return getAs(user, EXPORTS + format + "?department=micro&" + query);
    }

    private int status(String user, String format, String query) throws Exception {
        return export(user, format, query).getResponse().getStatus();
    }

    private MvcResult exportOk(String user, String format, String query) throws Exception {
        MvcResult result = export(user, format, query);
        assertThat(result.getResponse().getStatus())
                .as("%s %s %s: %s", user, format, query, result.getResponse().getContentAsString())
                .isEqualTo(200);
        return result;
    }

    private long exportAudits() {
        return jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'EXPORT_CREATED'")
                .query(Long.class)
                .single();
    }

    private JsonNode lastExportDiff() {
        String diff = jdbc.sql("""
                        SELECT CAST(diff AS text) FROM audit_event WHERE action = 'EXPORT_CREATED'
                         ORDER BY occurred_at DESC, id DESC LIMIT 1
                        """).query(String.class).single();
        return JSON.readTree(diff);
    }

    /** The diffs of the export audit rows after the first {@code skip}, as text. */
    private List<String> exportDiffsSince(long skip) {
        return jdbc.sql("""
                        SELECT CAST(diff AS text) FROM audit_event WHERE action = 'EXPORT_CREATED'
                         ORDER BY occurred_at, id OFFSET :skip
                        """).param("skip", skip).query(String.class).list();
    }

    private List<String> fieldErrors(MvcResult problem) throws Exception {
        assertThat(problem.getResponse().getStatus()).isEqualTo(400);
        List<String> errors = new ArrayList<>();
        json(problem)
                .get("errors")
                .forEach(error -> errors.add(error.get("field").asString() + ": "
                        + error.get("message").asString()));
        return errors;
    }

    /** Every record of a CSV export, header included, after checking and removing the byte order mark. */
    private static List<CSVRecord> csvRecords(MvcResult result) throws IOException {
        byte[] bytes = result.getResponse().getContentAsByteArray();
        assertThat(Arrays.copyOf(bytes, 3)).containsExactly(0xEF, 0xBB, 0xBF);
        try (CSVParser parser = CSVParser.parse(
                new InputStreamReader(new ByteArrayInputStream(bytes, 3, bytes.length - 3), StandardCharsets.UTF_8),
                CSVFormat.RFC4180)) {
            return parser.getRecords();
        }
    }

    /** The data rows of either format as text (header checked and removed; Excel cells as the CSV writes them). */
    private static List<List<String>> dataRows(String format, MvcResult result) throws IOException {
        if (format.equals("csv")) {
            List<CSVRecord> records = csvRecords(result);
            assertThat(records.getFirst().toList()).containsExactlyElementsOf(HEADERS);
            return records.subList(1, records.size()).stream()
                    .map(CSVRecord::toList)
                    .toList();
        }
        try (Workbook workbook = workbook(result)) {
            return xlsxRows(workbook);
        }
    }

    private static Workbook workbook(MvcResult result) throws IOException {
        return new XSSFWorkbook(new ByteArrayInputStream(result.getResponse().getContentAsByteArray()));
    }

    /** The data rows of a workbook, each cell as the CSV writes it (header checked and removed). */
    private static List<List<String>> xlsxRows(Workbook workbook) {
        Sheet data = workbook.getSheet("Data");
        List<String> headers = new ArrayList<>();
        data.getRow(0).forEach(cell -> headers.add(cell.getStringCellValue()));
        assertThat(headers).containsExactlyElementsOf(HEADERS);
        List<List<String>> rows = new ArrayList<>();
        for (int i = 1; i <= data.getLastRowNum(); i++) {
            Row row = data.getRow(i);
            List<String> cells = new ArrayList<>();
            for (int c = 0; c < HEADERS.size(); c++) {
                cells.add(asCsv(row.getCell(c)));
            }
            rows.add(cells);
        }
        return rows;
    }

    /** An Excel cell as the CSV writer writes the same value. */
    private static String asCsv(Cell cell) {
        if (cell == null) {
            return "";
        }
        return switch (cell.getCellType()) {
            case NUMERIC ->
                DateUtil.isCellDateFormatted(cell)
                        ? TextCells.CSV_TIME.format(
                                cell.getLocalDateTimeCellValue().atZone(GUYANA))
                        : Long.toString((long) cell.getNumericCellValue());
            case BOOLEAN -> Boolean.toString(cell.getBooleanCellValue());
            case STRING -> cell.getStringCellValue();
            case BLANK -> "";
            default -> throw new AssertionError("unexpected cell type " + cell.getCellType());
        };
    }

    /** Every text of every sheet (raw strings and formatted values). */
    private static List<String> allTexts(MvcResult xlsx) throws IOException {
        try (Workbook workbook = workbook(xlsx)) {
            List<String> texts = new ArrayList<>();
            for (Sheet sheet : workbook) {
                texts.add(sheet.getSheetName());
                texts.addAll(texts(sheet));
            }
            return texts;
        }
    }

    private static List<String> texts(Sheet sheet) {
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
        for (Row row : workbook.getSheet("Summary")) {
            Cell label = row.getCell(0);
            Cell value = row.getCell(1);
            if (label != null && value != null && label.getCellType() == CellType.STRING) {
                lines.put(label.getStringCellValue(), value);
            }
        }
        return lines;
    }
}
