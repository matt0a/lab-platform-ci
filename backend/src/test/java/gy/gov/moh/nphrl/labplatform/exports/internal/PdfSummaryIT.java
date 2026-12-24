package gy.gov.moh.nphrl.labplatform.exports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;

import gy.gov.moh.nphrl.labplatform.SamplesAndResultsApiSupport;
import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries;
import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries;
import gy.gov.moh.nphrl.labplatform.analytics.RollupReadiness;
import gy.gov.moh.nphrl.labplatform.analytics.internal.SummaryTestFixtures;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryDocument.Cell;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryDocument.Table;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryDocument.Text;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;

/**
 * The PDF summary through the real API on PostgreSQL 17 (plan S3.10, U1c: rows U1-1 to U1-4, U1-7, U1-9 to U1-16,
 * U1-24 and U1-25): who may export, the order of checks and answers, the file and its headers, the key figures and
 * tables against the dashboard's and the metric endpoints' own answers (the expected PDF is built from those answers by
 * the same content code, {@link PdfExpected}, and the two must read the same, text for text), one snapshot, text safety,
 * the identifier and D51 scans, audit and log.
 *
 * <p>Its own context and database: a fixed clock ({@link #NOW}, a Sunday in 2010) so presets are reproducible, a
 * switchable rollup readiness, a row limit of 1 (a PDF has no rows, so it never answers 422) and spies on the
 * analytics API (the hold points), the department files (relabelled KPIs), the export writers (a held Excel export)
 * and the PDF writer (the document it writes, and a failure after page 1). Haem/Chem's data starts on
 * {@link #DATA_FROM} (no Haem/Chem result of any test is stored before it); every test works in Guyana days of its own.
 *
 * <p>Synthetic only: coded patients, role logins, illustrative facility codes.
 */
@TestPropertySource(properties = {"labplatform.exports.max-rows=1", "labplatform.rollups.lock-timeout=PT60S"})
@ExtendWith(OutputCaptureExtension.class)
@Import(PdfSummaryIT.Overrides.class)
class PdfSummaryIT extends SamplesAndResultsApiSupport {

    /** Sunday 21 Nov 2010, 15:00 in Guyana. */
    static final Instant NOW = Instant.parse("2010-11-21T19:00:00Z");

    static final ZoneId GUYANA = ZoneId.of("America/Guyana");

    static final LocalDate TODAY = LocalDate.ofInstant(NOW, GUYANA);

    /** Haem/Chem's first stored result: Wednesday 26 May 2010. */
    static final LocalDate DATA_FROM = LocalDate.of(2010, 5, 26);

    /** The literal fixture's week (U1-4): Monday 6 to Sunday 12 Sep 2010. */
    static final LocalDate LITERAL = LocalDate.of(2010, 9, 6);

    /** Seven empty days long before every fixture (U1-25). */
    static final LocalDate EMPTY = LocalDate.of(2009, 2, 2);

    static final UUID MICRO = SeededDepartments.MICRO_ID;
    static final String MICRO_HEAD = "micro.head";
    static final String MICRO_ENTRY = "micro.entry";

    private static final String EXPORTS = "/api/v1/exports/";
    private static final AtomicBoolean FIXTURES = new AtomicBoolean();
    private static final AtomicInteger NEXT_WINDOW = new AtomicInteger();
    private static final AtomicInteger NEXT_ACCESSION = new AtomicInteger();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String ACCESSION_DAY = "%06d".formatted(RANDOM.nextInt(1_000_000));
    private static final String PATIENT_CODE_ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";

    private static final Pattern UUID_PATTERN =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern PATIENT_CODE = Pattern.compile("P-[2-9A-HJKMNP-Z]{6}");
    private static final Pattern ACCESSION = Pattern.compile("NPHRL-[0-9]{6}-[0-9]{4}");
    private static final String WORD_JOINER = String.valueOf((char) 0x2060);

    /** The fixed clock, and a rollup readiness a test can switch to "being built". */
    @TestConfiguration(proxyBeanMethods = false)
    static class Overrides {

        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }

        @Bean
        @Primary
        SwitchableReadiness switchableReadiness(@Qualifier("rollupBuilds") RollupReadiness real) {
            return new SwitchableReadiness(real);
        }
    }

    /** The real rollup readiness unless a test says the rollups are being built. */
    static final class SwitchableReadiness implements RollupReadiness {

        private final RollupReadiness real;
        private volatile boolean building;

        SwitchableReadiness(RollupReadiness real) {
            this.real = real;
        }

        @Override
        public boolean isReady() {
            return !building && real.isReady();
        }

        void building(boolean building) {
            this.building = building;
        }
    }

    @MockitoSpyBean
    private DashboardSummaries dashboardSummaries;

    @MockitoSpyBean
    private AmrSummaries amrSummaries;

    @MockitoSpyBean
    private SummaryPdfWriter pdfWriter;

    @MockitoSpyBean
    private ExportWriters exportWriters;

    @MockitoSpyBean
    private DepartmentDashboards departmentDashboards;

    @Autowired
    private ExportSlots slots;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private SwitchableReadiness readiness;

    @Autowired
    private ApplicationContext context;

    /** Every document the PDF writer was given in this test, in order. */
    private final List<SummaryDocument> written = new CopyOnWriteArrayList<>();

    private ExecutorService threads;

    @BeforeEach
    void captureAndFixtures() throws Exception {
        doAnswer(invocation -> {
                    written.add(invocation.getArgument(0));
                    return invocation.callRealMethod();
                })
                .when(pdfWriter)
                .write(any(), any());
        threads = Executors.newFixedThreadPool(2);
        if (FIXTURES.compareAndSet(false, true)) {
            sharedFixtures();
        }
    }

    @AfterEach
    void everySlotIsFreeAgain() {
        threads.shutdownNow();
        readiness.building(false);
        assertThat(slots.available()).isEqualTo(Integer.parseInt(ExportProperties.DEFAULT_MAX_CONCURRENT));
        assertThat(slots.activeUsers()).isZero();
    }

    /**
     * Haem/Chem's first result on {@link #DATA_FROM}; the literal week: 40 Haem/Chem results, 10 of them flagged, all
     * released after 252 minutes (4.2 hours), and 40 Dengue IgM results, 10 positive.
     */
    private void sharedFixtures() {
        List<NewResult> results = new ArrayList<>();
        results.add(NewResult.numeric(HAEM_CHEM, "glucose", at(DATA_FROM, 9), 60, "5.1"));
        for (int i = 0; i < 40; i++) {
            LocalDate day = LITERAL.plusDays(i % 7);
            results.add(
                    i < 10
                            ? NewResult.numeric(HAEM_CHEM, "glucose", at(day, 8 + i % 5), 252, "9.9", "HIGH")
                            : NewResult.numeric(HAEM_CHEM, "glucose", at(day, 8 + i % 5), 252, "5.0"));
            results.add(NewResult.qualitative(
                    SEROLOGY, "dengue_igm", at(day, 9 + i % 5), i < 10 ? "POSITIVE" : "NEGATIVE"));
        }
        store(results.toArray(NewResult[]::new));
    }

    // ---- U1-1: who may export ----

    @Test
    void theHeadsTheDirectorAndTheAdminMayExportAsOnTheirDashboardsAndNobodyElse() throws Exception {
        LocalDate day = nextWindow();
        store(
                NewResult.numeric(HAEM_CHEM, "glucose", at(day, 9), 60, "5.0"),
                NewResult.numeric(HAEM_CHEM, "glucose", at(day, 10), 60, "5.1"),
                NewResult.numeric(HAEM_CHEM, "creatinine", at(day, 11), 60, "80"),
                NewResult.qualitative(SEROLOGY, "dengue_igm", at(day, 9), "POSITIVE"),
                NewResult.qualitative(SEROLOGY, "dengue_igm", at(day, 10), "NEGATIVE"),
                NewResult.qualitative(SEROLOGY, "hiv_rapid", at(day, 11), "NEGATIVE"),
                NewResult.qualitative(SEROLOGY, "syphilis_rpr", at(day, 12), "NEGATIVE"),
                NewResult.qualitative(SEROLOGY, "dengue_igm", at(day, 13), "NEGATIVE"));
        String period = custom(day, day);
        long audits = exportAudits();

        for (String user : List.of(HAEM_CHEM_HEAD, ADMIN, DIRECTOR)) {
            pdfOk(user, "haem-chem", period);
            assertThat(cell(last().keyFigures(), "Tests completed", 1))
                    .as("%s: Haem/Chem's own count, not Serology's", user)
                    .isEqualTo("3");
        }
        pdfOk(SEROLOGY_HEAD, "serology", period);
        assertThat(cell(last().keyFigures(), "Tests completed", 1)).isEqualTo("5");
        assertThat(exportAudits()).isEqualTo(audits + 4);

        assertThat(status(SEROLOGY_HEAD, "haem-chem", period)).isEqualTo(403);
        assertThat(status(HAEM_CHEM_ENTRY, "haem-chem", period)).isEqualTo(403);
        assertThat(status(SEROLOGY_ENTRY, "serology", period)).isEqualTo(403);
        assertThat(status(ADMIN, "micro", period))
                .as("D50: the Admin is not a Microbiology reader")
                .isEqualTo(403);
        assertThat(status(MICRO_ENTRY, "micro", period)).isEqualTo(403);
        assertThat(exportAudits()).as("nothing audited on a refusal").isEqualTo(audits + 4);
        for (String user : List.of(MICRO_HEAD, DIRECTOR)) {
            assertThat(status(user, "micro", period)).as(user).isEqualTo(200);
        }
        assertThat(exportAudits()).isEqualTo(audits + 6);
    }

    // ---- U1-2: order of checks and answers ----

    @Test
    void theOrderOfChecksAndAnswers() throws Exception {
        LocalDate day = nextWindow();
        String period = custom(day, day);
        long audits = exportAudits();

        // Both slots held by two Excel exports (an empty day: the row limit here is 1).
        CountDownLatch held = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
                    held.countDown();
                    assertThat(release.await(60, TimeUnit.SECONDS)).isTrue();
                    return invocation.callRealMethod();
                })
                .when(exportWriters)
                .open(any(), any());
        Future<MvcResult> first =
                threads.submit(() -> getAs(DIRECTOR, EXPORTS + "xlsx?department=haem-chem&" + period));
        Future<MvcResult> second =
                threads.submit(() -> getAs(SEROLOGY_HEAD, EXPORTS + "xlsx?department=serology&" + period));
        try {
            assertThat(held.await(30, TimeUnit.SECONDS)).isTrue();
            assertThat(slots.available()).isZero();
            // 1. No EXPORT anywhere: 403, before the slot.
            assertThat(status(HAEM_CHEM_ENTRY, "haem-chem", period)).isEqualTo(403);
            // 2. The slot: the Director's own Excel export is held, so the PDF is 503 busy.
            MvcResult busy = pdf(DIRECTOR, "haem-chem", period);
            assertThat(busy.getResponse().getStatus()).isEqualTo(503);
            assertThat(busy.getResponse().getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("5");
            assertThat(json(busy).get("title").asString()).isEqualTo("Exports are busy");
        } finally {
            release.countDown();
        }
        assertThat(first.get(60, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(200);
        assertThat(second.get(60, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(200);
        org.mockito.Mockito.reset(exportWriters);
        long afterHeld = exportAudits();
        assertThat(afterHeld).isEqualTo(audits + 2);

        // 3. Format: pdf is known; another code is 404.
        MvcResult docx = getAs(DIRECTOR, EXPORTS + "docx?department=haem-chem&" + period);
        assertThat(docx.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(docx).get("detail").asString()).isEqualTo("Export format not found.");
        // 4. Every field error in one 400.
        MvcResult invalid = getAs(DIRECTOR, EXPORTS + "pdf?from=2010-11-10&to=2010-11-01");
        assertThat(invalid.getResponse().getStatus()).isEqualTo(400);
        assertThat(fields(json(invalid))).containsExactlyInAnyOrder("department", "to");
        // 5. Unknown department: 404.
        assertThat(status(DIRECTOR, "nope", period)).isEqualTo(404);
        // 6, 7. Access before the facility: the Admin with an unknown facility on micro is 403; micro.head 404.
        assertThat(getAs(ADMIN, EXPORTS + "pdf?department=micro&facility=NOPE&" + period)
                        .getResponse()
                        .getStatus())
                .isEqualTo(403);
        MvcResult unknownFacility = getAs(MICRO_HEAD, EXPORTS + "pdf?department=micro&facility=NOPE&" + period);
        assertThat(unknownFacility.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(unknownFacility).get("detail").asString()).isEqualTo("Facility not found.");
        jdbc.sql("UPDATE facility SET active = false WHERE code = 'FWH'").update();
        try {
            assertThat(getAs(MICRO_HEAD, EXPORTS + "pdf?department=micro&facility=FWH&" + period)
                            .getResponse()
                            .getStatus())
                    .as("an inactive facility")
                    .isEqualTo(404);
        } finally {
            jdbc.sql("UPDATE facility SET active = true WHERE code = 'FWH'").update();
        }
        // 9. A facility on a results department: 400, field facility.
        MvcResult facility = getAs(DIRECTOR, EXPORTS + "pdf?department=haem-chem&facility=GPH&" + period);
        assertThat(facility.getResponse().getStatus()).isEqualTo(400);
        assertThat(fields(json(facility))).containsExactly("facility");
        // 10. Rollups being built: 503 Statistics are being prepared, results only.
        readiness.building(true);
        try {
            MvcResult preparing = pdf(HAEM_CHEM_HEAD, "haem-chem", period);
            assertThat(preparing.getResponse().getStatus()).isEqualTo(503);
            assertThat(json(preparing).get("title").asString()).isEqualTo("Statistics are being prepared");
            assertThat(preparing.getResponse().getHeader(HttpHeaders.RETRY_AFTER))
                    .isNotBlank();
            assertThat(status(MICRO_HEAD, "micro", period))
                    .as("Microbiology needs no rollups")
                    .isEqualTo(200);
        } finally {
            readiness.building(false);
        }
        assertThat(exportAudits()).as("only the Microbiology PDF").isEqualTo(afterHeld + 1);
        // No 422 for a PDF: the row limit is 1 here, and the literal week holds 40 Haem/Chem results.
        pdfOk(HAEM_CHEM_HEAD, "haem-chem", custom(LITERAL, LITERAL.plusDays(6)));
        assertThat(exportAudits()).isEqualTo(afterHeld + 2);
        assertThat(lastDiff().get("rowCount").asLong()).isEqualTo(40);
    }

    // ---- U1-3: the file ----

    /**
     * The file, its headers and its A4 pages: two for Haem/Chem; for Microbiology the page count its layout gives
     * (S3b.13, D118: the antibiogram from page 3 on as many pages as it needs, so at least three), not a fixed number.
     */
    @Test
    void theFileItsHeadersAndItsA4Pages() throws Exception {
        String period = custom(LITERAL, LITERAL.plusDays(6));
        MvcResult haemChem = pdfOk(HAEM_CHEM_HEAD, "haem-chem", period);
        assertFile(haemChem, "haem-chem-2010-09-06-2010-09-12.pdf", SummaryPdf.RESULTS_PAGES);
        MvcResult national = pdfOk(MICRO_HEAD, "micro", period);
        assertFile(national, "micro-all-facilities-2010-09-06-2010-09-12.pdf", layoutPages(last()));
        MvcResult gph = pdfOk(MICRO_HEAD, "micro", period + "&facility=GPH");
        assertFile(gph, "micro-GPH-2010-09-06-2010-09-12.pdf", layoutPages(last()));
        assertThat(layoutPages(last())).isGreaterThanOrEqualTo(SummaryPdf.FIRST_ANTIBIOGRAM_PAGE);
    }

    /** The page count the writer's layout gives a document (D118: it depends on the antibiogram's tables). */
    private static int layoutPages(SummaryDocument document) {
        return new SummaryPdfWriter(new PdfFonts()).layout(document).pages();
    }

    private static void assertFile(MvcResult result, String name, int pages) throws IOException {
        byte[] body = result.getResponse().getContentAsByteArray();
        assertThat(result.getResponse().getContentType()).isEqualTo("application/pdf");
        assertThat(result.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .isEqualTo("attachment; filename=\"" + name + "\"");
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(result.getResponse().getContentLength()).isEqualTo(body.length);
        assertThat(new String(body, 0, 5, StandardCharsets.ISO_8859_1)).isEqualTo("%PDF-");
        try (PDDocument document = Loader.loadPDF(body)) {
            // The page count its layout gave (two for a results file), no longer a constant 2 (S3b.13, D118).
            assertThat(document.getNumberOfPages()).isEqualTo(pages);
            for (PDPage page : document.getPages()) {
                assertThat(page.getMediaBox().getWidth()).isEqualTo(PDRectangle.A4.getWidth());
                assertThat(page.getMediaBox().getHeight()).isEqualTo(PDRectangle.A4.getHeight());
                assertThat(page.getRotation()).isZero();
            }
        }
    }

    // ---- U1-4: results key figures equal the dashboard ----

    /**
     * For Haem/Chem and Serology over 7d, 30d, 90d, quarter, year and a custom 180-day range: the PDF's key figures
     * equal those {@link KpiStates} builds from the dashboard's answer, and the whole PDF reads exactly as the one built
     * from the dashboard's and the metric endpoints' answers. Then the literal figures of the fixture.
     */
    @Test
    void resultsKeyFiguresEqualTheDashboard() throws Exception {
        List<String> periods =
                new ArrayList<>(List.of("range=7d", "range=30d", "range=90d", "range=quarter", "range=year"));
        periods.add(custom(TODAY.minusDays(179), TODAY));
        for (String code : List.of("haem-chem", "serology")) {
            for (String period : periods) {
                assertEqualsTheApi(code.equals("haem-chem") ? HAEM_CHEM_HEAD : SEROLOGY_HEAD, code, period);
            }
        }

        String week = custom(LITERAL, LITERAL.plusDays(6));
        pdfOk(HAEM_CHEM_HEAD, "haem-chem", week);
        Table haemChem = last().keyFigures();
        assertThat(haemChem.columns())
                .extracting(SummaryDocument.Column::header)
                .as("no 95% CI column for Haem/Chem")
                .containsExactly(
                        "Figure",
                        "This period",
                        "Previous period, 30 Aug" + NumberText.RANGE_DASH + "5 Sep 2010",
                        "Change",
                        "Note");
        assertThat(cell(haemChem, "Tests completed", 1)).isEqualTo("40");
        assertThat(cell(haemChem, "Abnormal results", 1)).isEqualTo("25.0%");
        assertThat(cell(haemChem, "Abnormal results", 4))
                .as("no low-confidence note")
                .isEmpty();
        assertThat(cell(haemChem, "Median turnaround time", 1)).isEqualTo("4.2 hours");
        assertThat(last().notes()).doesNotContain(SummaryPdf.NOTE_CI);

        pdfOk(SEROLOGY_HEAD, "serology", week);
        Table serology = last().keyFigures();
        assertThat(serology.columns().get(2).header()).isEqualTo("95% CI");
        assertThat(cell(serology, "Dengue IgM positivity", 1)).isEqualTo("25.0%");
        assertThat(cell(serology, "Dengue IgM positivity", 2)).isEqualTo("14.2% to 40.2%");
        assertThat(last().notes()).contains(SummaryPdf.NOTE_CI);
        pdfOk(MICRO_HEAD, "micro", week);
        assertThat(last().notes()).anyMatch(note -> note.startsWith("95% CI:"));
    }

    // ---- U1-24: the volume table ----

    @Test
    void theVolumeTableFollowsTheDashboardsConstruction() throws Exception {
        // The year: weeks before the data are "before data", the start week counts 5 of its 7 days, today's week so
        // far.
        pdfOk(HAEM_CHEM_HEAD, "haem-chem", "range=year");
        SummaryDocument year = last();
        Table weeks = year.page2().side();
        assertThat(weeks.title()).isEqualTo("Tests completed per week");
        assertThat(weeks.columns().getFirst().header()).isEqualTo("Week starting");
        assertThat(column(weeks, 1)).first().isEqualTo("before data");
        int start = column(weeks, 0).indexOf("24 May 2010");
        assertThat(start).as("the week of 24 May 2010").isPositive();
        assertThat(column(weeks, 1).subList(0, start)).containsOnly("before data");
        assertThat(column(weeks, 2).subList(0, start)).containsOnly(NumberText.NO_VALUE);
        assertThat(column(weeks, 1).get(start)).isEqualTo("5/7");
        assertThat(column(weeks, 1).getLast()).isEqualTo("so far, 7/7");
        assertThat(year.page2().under()).extracting(Text::full).contains(SummaryTexts.KEY_LINE);
        // With the charts "Data starts ..." is printed once, under the chart, not under the table (decision 4, U2).
        assertThat(year.charts().getFirst().notes()).contains("Data starts 26 May 2010.");
        assertThat(year.page2().under()).extracting(Text::full).doesNotContain("Data starts 26 May 2010.");
        assertThat(tableTotal(weeks))
                .as("the table's total is the Tests completed KPI")
                .isEqualTo(Long.parseLong(
                        cell(year.keyFigures(), "Tests completed", 1).replace(",", "")));

        // By day across the start of the data.
        pdfOk(HAEM_CHEM_HEAD, "haem-chem", custom(LocalDate.of(2010, 5, 20), LocalDate.of(2010, 6, 5)));
        Table days = last().page2().side();
        assertThat(days.columns().getFirst().header()).isEqualTo("Date");
        assertThat(column(days, 1).subList(0, 6)).containsOnly("before data");
        assertThat(column(days, 2).get(6)).isEqualTo("1");
        assertThat(last().charts().getFirst().notes()).contains("Data starts 26 May 2010.");
        assertThat(last().page2().under()).extracting(Text::full).doesNotContain("Data starts 26 May 2010.");

        // 31 days by day, 32 by week; today "so far".
        pdfOk(HAEM_CHEM_HEAD, "haem-chem", custom(LocalDate.of(2010, 10, 1), LocalDate.of(2010, 10, 31)));
        assertThat(last().page2().side().title()).isEqualTo("Tests completed per day");
        assertThat(last().page2().side().rows()).hasSize(31);
        pdfOk(HAEM_CHEM_HEAD, "haem-chem", custom(LocalDate.of(2010, 10, 1), LocalDate.of(2010, 11, 1)));
        assertThat(last().page2().side().title()).isEqualTo("Tests completed per week");
        pdfOk(HAEM_CHEM_HEAD, "haem-chem", "range=7d");
        assertThat(column(last().page2().side(), 1).getLast()).isEqualTo("so far");
        assertThat(last().afterKeyFigures()).extracting(Text::full).containsExactly(SummaryTexts.TODAY_COUNTS_NOTE);
        for (String period : List.of("range=year", custom(LocalDate.of(2010, 5, 20), LocalDate.of(2010, 6, 5)))) {
            assertEqualsTheApi(HAEM_CHEM_HEAD, "haem-chem", period);
        }
    }

    // ---- U1-25: the trend table ----

    @Test
    void theTrendTableFollowsTheWeeklyMetric() throws Exception {
        String quarter = "range=quarter";
        assertEqualsTheApi(SEROLOGY_HEAD, "serology", quarter);
        assertEqualsTheApi(HAEM_CHEM_HEAD, "haem-chem", quarter);

        // Positivity with its interval, part weeks marked, the asterisk for fewer than 30 eligible results.
        pdfOk(SEROLOGY_HEAD, "serology", custom(LocalDate.of(2010, 9, 2), LocalDate.of(2010, 9, 8)));
        SummaryDocument.TrendColumn wednesday = last().page2().trend();
        assertThat(wednesday.title()).isEqualTo("Dengue IgM positivity by week");
        assertThat(wednesday.lines()).extracting(Text::full).hasSize(2);
        assertThat(wednesday.lines().get(0).full())
                .startsWith("Dengue IgM positivity for the whole period: ")
                .contains("(95% confidence interval ");
        assertThat(wednesday.lines().get(1).full()).isEqualTo(SummaryTexts.NEEDS_WHOLE_WEEK);
        assertThat(column(wednesday.table(), 1)).containsExactly("4/7", "3/7");
        assertThat(column(wednesday.table(), 4).getLast()).endsWith("*");
        assertThat(last().page2().under()).extracting(Text::full).contains(SummaryTexts.ASTERISK_LINE);

        // Haem/Chem: median and P90 by week, never an asterisk.
        pdfOk(HAEM_CHEM_HEAD, "haem-chem", custom(LocalDate.of(2010, 9, 2), LocalDate.of(2010, 9, 8)));
        assertThat(last().page2().trend().title()).isEqualTo("Turnaround time by week (median and 90th percentile)");
        assertThat(last().page2().trend().table().columns())
                .extracting(SummaryDocument.Column::header)
                .containsExactly("Week starting", "Days", "Results released", "Median (hours)", "P90 (hours)");
        assertThat(last().page2().under()).extracting(Text::full).doesNotContain(SummaryTexts.ASTERISK_LINE);

        // No data: only the no-data line.
        String empty = custom(EMPTY, EMPTY.plusDays(6));
        pdfOk(SEROLOGY_HEAD, "serology", empty);
        assertThat(last().page2().trend().lines())
                .extracting(Text::full)
                .containsExactly("No eligible results in 2 Feb" + NumberText.RANGE_DASH + "8 Feb 2009.");
        assertThat(last().page2().trend().table()).isNull();
        pdfOk(HAEM_CHEM_HEAD, "haem-chem", empty);
        assertThat(last().page2().trend().lines())
                .extracting(Text::full)
                .containsExactly("No results released in 2 Feb" + NumberText.RANGE_DASH + "8 Feb 2009.");
        pdfOk(SEROLOGY_HEAD, "serology", custom(EMPTY, EMPTY));
        assertThat(last().page2().trend().lines())
                .extracting(Text::full)
                .containsExactly("No eligible results on 2 Feb 2009.");
    }

    // ---- U1-7: Microbiology ----

    /**
     * Microbiology's figures equal the dashboard's and {@code amr.cultures} by month, nationally and per facility: a
     * share at 30 screened (GPH), too few from 1 screened (NARH) and from none screened with one not screened (FWH), 29
     * screened (GPH, the next fortnight), no isolates (MRSA), and the first isolate counted once nationally: a patient's
     * Klebsiella at NARH, then again at GPH, counts at NARH only.
     */
    @Test
    void microbiologyFiguresEqualTheDashboard() throws Exception {
        LocalDate d0 = nextWindow(2);
        UUID test = testId(MICRO, "culture");
        UUID entered = userId(MICRO_ENTRY);
        for (int i = 0; i < 30; i++) {
            // S3b.13 U6c: letters, so the antibiogram has figures: CIP 20 S of 30, NIT S (urine).
            culture(
                    d0.plusDays(i % 5),
                    "GPH",
                    "URINE",
                    "ORGANISM_ISOLATED",
                    "ESCHERICHIA_COLI",
                    true,
                    Map.of("CIP", i < 20 ? "S" : "R", "NIT", "S"),
                    i < 5 ? new String[] {"ESBL"} : new String[0]);
        }
        UUID repeat = SummaryTestFixtures.patient(jdbc, test, entered);
        SummaryTestFixtures.culture(
                jdbc,
                test,
                entered,
                repeat,
                at(d0, 8),
                "NARH",
                "BLOOD",
                "ORGANISM_ISOLATED",
                "KLEBSIELLA_PNEUMONIAE",
                true,
                "CRE");
        SummaryTestFixtures.culture(
                jdbc,
                test,
                entered,
                repeat,
                at(d0.plusDays(2), 8),
                "GPH",
                "BLOOD",
                "ORGANISM_ISOLATED",
                "KLEBSIELLA_PNEUMONIAE",
                true,
                "CRE");
        culture(d0.plusDays(1), "NARH", "BLOOD", "ORGANISM_ISOLATED", "KLEBSIELLA_PNEUMONIAE", false);
        culture(d0.plusDays(1), "FWH", "BLOOD", "ORGANISM_ISOLATED", "KLEBSIELLA_PNEUMONIAE", false);
        culture(d0.plusDays(2), "GPH", "BLOOD", "NO_GROWTH", null, false);
        culture(d0.plusDays(3), "GPH", "BLOOD", "CONTAMINATED", null, false);
        culture(d0.plusDays(3), "NARH", "BLOOD", "REJECTED", null, false);
        for (int i = 0; i < 29; i++) {
            // 29 tested against CIP (10 S, 5 I, 14 R): too few; the PDF prints "Too few" and 29, never 10, 5 or 14.
            culture(
                    d0.plusDays(14 + i % 5),
                    "GPH",
                    "URINE",
                    "ORGANISM_ISOLATED",
                    "ESCHERICHIA_COLI",
                    true,
                    Map.of("CIP", i < 10 ? "S" : i < 15 ? "I" : "R"));
        }
        String first = custom(d0, d0.plusDays(6));
        String second = custom(d0.plusDays(14), d0.plusDays(20));
        String both = custom(d0.minusDays(20), d0.plusDays(30));

        for (String period : List.of(first, second, both)) {
            for (String facility : java.util.Arrays.asList(null, "GPH", "NARH", "FWH")) {
                assertMicroEqualsTheApi(period + (facility == null ? "" : "&facility=" + facility), facility);
            }
        }

        pdfOk(MICRO_HEAD, "micro", first + "&facility=GPH");
        Table gph = last().keyFigures();
        assertThat(cell(gph, "ESBL among Enterobacterales", 1)).isEqualTo("16.7%");
        assertThat(cell(gph, "ESBL among Enterobacterales", 3)).isEqualTo("5 of 30 screened, 0 not screened");
        assertThat(cell(gph, "CRE among Enterobacterales", 3))
                .as("the repeat Klebsiella at GPH is not counted again")
                .isEqualTo("0 of 30 screened, 0 not screened");
        assertThat(cell(gph, "MRSA among Staphylococcus aureus", 1)).isEqualTo("No isolates");
        assertThat(column(gph, 0)).noneMatch(label -> label.contains("all facilities"));
        // The antibiogram (S3b.13 U6c), for the same period and facility: E. coli CIP 20 of 30 S, NIT 30 of 30 S.
        assertThat(antibiogramCell(last(), "Escherichia coli", "CIP")).containsExactly("66.7%", "30");
        assertThat(antibiogramCell(last(), "Escherichia coli", "NIT")).containsExactly("100.0%", "30");
        pdfOk(MICRO_HEAD, "micro", first + "&facility=NARH");
        assertThat(cell(last().keyFigures(), "ESBL among Enterobacterales", 1)).isEqualTo("Too few isolates");
        assertThat(cell(last().keyFigures(), "ESBL among Enterobacterales", 3))
                .isEqualTo("0 of 1 screened, 1 not screened");
        pdfOk(MICRO_HEAD, "micro", first + "&facility=FWH");
        assertThat(cell(last().keyFigures(), "ESBL among Enterobacterales", 1)).isEqualTo("Too few isolates");
        assertThat(cell(last().keyFigures(), "ESBL among Enterobacterales", 3))
                .isEqualTo("None screened, 1 not screened");
        pdfOk(MICRO_HEAD, "micro", second + "&facility=GPH");
        // Under 30 tested: "Too few" over the number tested only, never the S, I or R counts (U3 review).
        assertThat(antibiogramCell(last(), "Escherichia coli", "CIP"))
                .containsExactly(AntibiogramCells.TOO_FEW, "29")
                .doesNotContain("10", "5", "14");
        assertThat(cell(last().keyFigures(), "ESBL among Enterobacterales", 1)).isEqualTo("Too few isolates");
        assertThat(cell(last().keyFigures(), "ESBL among Enterobacterales", 3))
                .isEqualTo("0 of 29 screened, 0 not screened");
        pdfOk(MICRO_HEAD, "micro", first);
        assertThat(cell(last().keyFigures(), "Cultures received", 1)).isEqualTo("37");
        assertThat(last().page2().side().title()).isEqualTo("Cultures received by month, all facilities");
        assertThat(lastDiff().get("rowCount").asLong()).isEqualTo(37);
        assertThat(lastDiff().get("facility").isNull()).isTrue();
    }

    // ---- U1-9: one snapshot ----

    /**
     * The export is held after its transaction's first statement (the department list, {@code DepartmentDirectory
     * .findAll()}, which takes the REPEATABLE READ snapshot) and before the dashboard figures are read; another thread
     * commits a result, and the test waits until a separate transaction sees the changed rollup and metric. Released,
     * the PDF leaves the change out everywhere; a fresh PDF afterwards includes it. The same for Microbiology, held
     * between its KPI row and its months: the culture saved meanwhile is an E. coli with a CIP letter (S3b.13 U6c), which
     * the held file's antibiogram (read after the months) leaves out and the control file's counts.
     */
    @Test
    void aPdfStatesOneSnapshot() throws Exception {
        LocalDate day = nextWindow();
        store(
                NewResult.numeric(HAEM_CHEM, "glucose", at(day, 9), 60, "5.0"),
                NewResult.numeric(HAEM_CHEM, "glucose", at(day, 10), 60, "5.1"),
                NewResult.numeric(HAEM_CHEM, "glucose", at(day, 11), 60, "5.2"));
        String period = custom(day, day.plusDays(6));
        String metric = "/api/v1/metrics/results.volume?department=haem-chem&" + period;
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
                    reached.countDown();
                    assertThat(release.await(60, TimeUnit.SECONDS)).isTrue();
                    return invocation.callRealMethod();
                })
                .when(dashboardSummaries)
                .summarise(any(), any());
        Future<MvcResult> held = threads.submit(() -> pdf(HAEM_CHEM_HEAD, "haem-chem", period));
        try {
            assertThat(reached.await(30, TimeUnit.SECONDS)).isTrue();
            store(NewResult.numeric(HAEM_CHEM, "glucose", at(day.plusDays(1), 9), 60, "5.3"));
            awaitCount(metric, 4);
        } finally {
            release.countDown();
        }
        assertThat(held.get(60, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(200);
        SummaryDocument old = written.getLast();
        assertThat(cell(old.keyFigures(), "Tests completed", 1)).isEqualTo("3");
        assertThat(tableTotal(old.page2().side())).isEqualTo(3);
        assertThat(lastDiff().get("rowCount").asLong()).isEqualTo(3);
        org.mockito.Mockito.reset(dashboardSummaries);
        pdfOk(HAEM_CHEM_HEAD, "haem-chem", period);
        assertThat(cell(last().keyFigures(), "Tests completed", 1))
                .as("control")
                .isEqualTo("4");
        assertThat(tableTotal(last().page2().side())).isEqualTo(4);

        LocalDate d0 = nextWindow();
        culture(d0, "GPH", "BLOOD", "NO_GROWTH", null, false);
        culture(d0, "GPH", "BLOOD", "NO_GROWTH", null, false);
        String microPeriod = custom(d0, d0.plusDays(6));
        String cultures = "/api/v1/metrics/amr.cultures?department=micro&" + microPeriod;
        CountDownLatch microReached = new CountDownLatch(1);
        CountDownLatch microRelease = new CountDownLatch(1);
        doAnswer(invocation -> {
                    microReached.countDown();
                    assertThat(microRelease.await(60, TimeUnit.SECONDS)).isTrue();
                    return invocation.callRealMethod();
                })
                .when(amrSummaries)
                .culturesByMonth(any(), any(), any());
        Future<MvcResult> microHeld = threads.submit(() -> pdf(MICRO_HEAD, "micro", microPeriod));
        try {
            assertThat(microReached.await(30, TimeUnit.SECONDS)).isTrue();
            culture(d0.plusDays(1), "GPH", "BLOOD", "ORGANISM_ISOLATED", "ESCHERICHIA_COLI", true, Map.of("CIP", "S"));
            awaitCount(cultures, 3);
        } finally {
            microRelease.countDown();
        }
        assertThat(microHeld.get(60, TimeUnit.SECONDS).getResponse().getStatus())
                .isEqualTo(200);
        SummaryDocument microOld = written.getLast();
        assertThat(cell(microOld.keyFigures(), "Cultures received", 1)).isEqualTo("2");
        assertThat(tableTotal(microOld.page2().side()))
                .as("the months, read after the save")
                .isEqualTo(2);
        // The antibiogram is read after the months, in the same snapshot: only the two NO_GROWTH cultures, no E. coli.
        assertThat(microOld.antibiogram().tables()).as("no organism, no table").isEmpty();
        assertThat(microOld.antibiogram().empty()).isNotNull();
        org.mockito.Mockito.reset(amrSummaries);
        pdfOk(MICRO_HEAD, "micro", microPeriod);
        assertThat(cell(last().keyFigures(), "Cultures received", 1))
                .as("control")
                .isEqualTo("3");
        assertThat(tableTotal(last().page2().side())).isEqualTo(3);
        assertThat(antibiogramRow(last(), "Escherichia coli").firstIsolates()).isEqualTo("1");
        assertThat(antibiogramCell(last(), "Escherichia coli", "CIP")).containsExactly(AntibiogramCells.TOO_FEW, "1");
    }

    // ---- U1-10: text safety ----

    @Test
    void textIsDrawnLiterallyAndARefusedCharacterFailsTheWholeExport(CapturedOutput output) throws Exception {
        String period = custom(LITERAL, LITERAL.plusDays(6));
        relabelFirstKpi("<b>&amp;</b>");
        PdfChecks.Read read = PdfChecks.read(
                pdfOk(HAEM_CHEM_HEAD, "haem-chem", period).getResponse().getContentAsByteArray());
        assertThat(read.pageTexts().getFirst()).contains("<b>&amp;</b>");
        assertThat(read.names()).doesNotContainAnyElementsOf(PdfChecks.ACTIVE);

        long audits = exportAudits();
        List<String> refused = new ArrayList<>();
        for (int codePoint : List.of(0x07, 0x2060, 0x202E, 0x4E00)) {
            String label = "Tests" + Character.toString(codePoint) + "completed";
            refused.add(label);
            relabelFirstKpi(label);
            MvcResult failed = pdf(HAEM_CHEM_HEAD, "haem-chem", period);
            assertThat(failed.getResponse().getStatus()).isEqualTo(500);
            assertThat(failed.getResponse().getContentType()).startsWith("application/problem+json");
            assertThat(failed.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                    .isNull();
            assertThat(json(failed).get("title").asString()).isEqualTo(ExportProblems.FAILED_TITLE);
        }
        assertThat(exportAudits()).isEqualTo(audits);
        String log = output.getAll();
        assertThat(log)
                .contains("Export failed: department=haem-chem, format=pdf,"
                        + " cause=gy.gov.moh.nphrl.labplatform.exports.internal.PdfText$UnsafeText");
        // No refused label, character for character, anywhere in the log.
        for (String label : refused) {
            assertThat(log)
                    .as("the refused label with U+%04X", label.codePointAt(5))
                    .doesNotContain(label);
        }

        // A word wider than its cell: refused the same way (500, nothing audited, the class only in the log).
        String tooWide = "Tests" + "Unbreakable".repeat(8);
        relabelFirstKpi(tooWide);
        MvcResult wide = pdf(HAEM_CHEM_HEAD, "haem-chem", period);
        assertThat(wide.getResponse().getStatus()).isEqualTo(500);
        assertThat(wide.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .isNull();
        assertThat(json(wide).get("title").asString()).isEqualTo(ExportProblems.FAILED_TITLE);
        assertThat(exportAudits()).isEqualTo(audits);
        assertThat(output.getAll())
                .contains("Export failed: department=haem-chem, format=pdf, cause=java.lang.IllegalStateException")
                .doesNotContain(tooWide)
                .doesNotContain(SummaryPdfWriter.WIDER_THAN_ITS_CELL);
    }

    // ---- U1-11: the document ----

    @Test
    void theDocumentsMetadataAndFonts() throws Exception {
        byte[] body = pdfOk(MICRO_HEAD, "micro", custom(LITERAL, LITERAL.plusDays(6)) + "&facility=GPH")
                .getResponse()
                .getContentAsByteArray();
        try (PDDocument document = Loader.loadPDF(body)) {
            assertThat(document.getDocumentInformation().getTitle())
                    .isEqualTo("Microbiology summary, GPH, 6 Sep 2010 to 12 Sep 2010");
            // Microbiology's own Subject (S3b.13 U6c); the results files keep SUBJECT (below).
            assertThat(document.getDocumentInformation().getSubject()).isEqualTo(SummaryPdf.MICRO_SUBJECT);
            assertThat(document.getDocumentInformation().getCreator()).isEqualTo(SummaryPdf.PRODUCT);
            assertThat(document.getDocumentInformation().getProducer()).isEqualTo(SummaryPdf.PRODUCT);
            assertThat(document.getDocumentInformation().getAuthor()).isNull();
            assertThat(document.getDocumentInformation().getCreationDate().toInstant())
                    .isEqualTo(NOW);
            assertThat(document.getDocumentCatalog().getLanguage()).isEqualTo("en");
            assertThat(document.getDocumentCatalog().getViewerPreferences().displayDocTitle())
                    .isTrue();
            assertThat(document.getDocumentCatalog().getMarkInfo()).isNull();
            // No XMP metadata stream (the structure scan does not read stream contents).
            assertThat(document.getDocumentCatalog().getMetadata()).isNull();
            assertThat(document.getDocumentCatalog().getCOSObject().containsKey(org.apache.pdfbox.cos.COSName.METADATA))
                    .isFalse();
            for (PDPage page : document.getPages()) {
                for (org.apache.pdfbox.cos.COSName name : page.getResources().getFontNames()) {
                    org.apache.pdfbox.pdmodel.font.PDFont font =
                            page.getResources().getFont(name);
                    assertThat(font.getName()).matches("[A-Z]{6}\\+PublicSans-(Regular|SemiBold|Italic)");
                    assertThat(font.isEmbedded()).isTrue();
                }
            }
        }
        PdfChecks.Read read = PdfChecks.read(body);
        // Every page, "Page N of M" with M the file's own count (S3b.13, D118: no longer a constant 2).
        assertThat(read.pages()).isGreaterThanOrEqualTo(SummaryPdf.FIRST_ANTIBIOGRAM_PAGE);
        for (int page = 0; page < read.pages(); page++) {
            assertThat(read.pageTexts().get(page))
                    .contains(SummaryPdf.FOOTER)
                    .contains("Page " + (page + 1) + " of " + read.pages());
        }
        assertThat(read.pageTexts().getFirst()).contains("Generated: 21 Nov 2010, 15:00 GYT");
        try (PDDocument results =
                Loader.loadPDF(pdfOk(HAEM_CHEM_HEAD, "haem-chem", custom(LITERAL, LITERAL.plusDays(6)))
                        .getResponse()
                        .getContentAsByteArray())) {
            assertThat(results.getDocumentInformation().getSubject()).isEqualTo(SummaryPdf.SUBJECT);
            assertThat(results.getNumberOfPages()).isEqualTo(SummaryPdf.RESULTS_PAGES);
        }
    }

    // ---- U1-13 and U1-14: identifiers and D51 ----

    @Test
    void noPdfHoldsAnIdentifierOrNamesAMedicine(CapturedOutput output) throws Exception {
        LocalDate day = nextWindow();
        List<StoredResult> stored = store(
                NewResult.numeric(HAEM_CHEM, "glucose", at(day, 9), 60, "5.0"),
                NewResult.qualitative(SEROLOGY, "dengue_igm", at(day, 9), "POSITIVE"));
        UUID test = testId(MICRO, "culture");
        UUID entered = userId(MICRO_ENTRY);
        UUID patient = SummaryTestFixtures.patient(jdbc, test, entered);
        UUID culture = SummaryTestFixtures.culture(
                jdbc,
                test,
                entered,
                patient,
                at(day, 9),
                "GPH",
                "BLOOD",
                "ORGANISM_ISOLATED",
                "KLEBSIELLA_PNEUMONIAE",
                true,
                Map.of("CXM", "R", "CIP", "S"),
                "CRE",
                "ESBL");
        String microCode = jdbc.sql("SELECT p.patient_code FROM patient p WHERE p.id = :id")
                .param("id", patient)
                .query(String.class)
                .single();
        String microAccession = jdbc.sql(
                        "SELECT s.accession_no FROM result r JOIN sample s ON s.id = r.sample_id" + " WHERE r.id = :id")
                .param("id", culture)
                .query(String.class)
                .single();
        List<String> forbidden = new ArrayList<>(
                List.of(microCode, microAccession, patient.toString(), culture.toString(), WORD_JOINER));
        for (StoredResult row : stored) {
            forbidden.addAll(List.of(
                    row.patientCode(),
                    row.accessionNo(),
                    row.resultId().toString(),
                    row.sampleId().toString()));
        }
        for (String user : List.of(
                ADMIN,
                DIRECTOR,
                HAEM_CHEM_HEAD,
                HAEM_CHEM_ENTRY,
                SEROLOGY_HEAD,
                SEROLOGY_ENTRY,
                MICRO_HEAD,
                MICRO_ENTRY)) {
            forbidden.add(user);
            forbidden.add(userId(user).toString());
        }
        List<Pattern> d51 = List.of(
                D51Lists.pattern(D51Lists.BANNED_WORDS),
                D51Lists.pattern(D51Lists.TREATMENT_WORDS),
                D51Lists.EXPORT_ONLY);
        String period = custom(day, day);
        long before = exportAudits();
        List<MvcResult> files = List.of(
                pdfOk(DIRECTOR, "haem-chem", period),
                pdfOk(DIRECTOR, "serology", period),
                pdfOk(DIRECTOR, "micro", period),
                pdfOk(MICRO_HEAD, "micro", period + "&facility=GPH"));
        // S3b.13 U6c: the key draws antibiotic names, so Microbiology files are scanned as counts; the names the key
        // draws come from the amr.antibiogram answer for the same period and facility, the reference names from the
        // API's reference list, never from the files.
        List<String> referenceNames = PdfExpected.referenceNames(path -> apiOk(DIRECTOR, path));
        List<java.util.Set<String>> keyNames = new ArrayList<>();
        keyNames.add(null);
        keyNames.add(null);
        for (String query : List.of(period, period + "&facility=GPH")) {
            keyNames.add(SummaryCases.keyNames(SummaryCases.antibiogram(
                    apiOk(DIRECTOR, "/api/v1/metrics/amr.antibiogram?department=micro&" + query))));
        }
        assertThat(keyNames.get(2))
                .as("the day's Klebsiella has a table, so the key draws names")
                .isNotEmpty();
        int index = 0;
        for (MvcResult file : files) {
            java.util.Set<String> drawnNames = keyNames.get(index++);
            PdfChecks.Read read = PdfChecks.read(file.getResponse().getContentAsByteArray());
            List<String> texts = new ArrayList<>(read.everything());
            texts.add(file.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION));
            assertThat(read.text()).isNotBlank();
            // U2-7: the scans cover the charts' text (a category axis title, on page 1 only from the chart), and the
            // charts are vector paths and glyphs in PdfTokens colours only.
            assertThat(read.pageTexts().getFirst())
                    .contains(
                            file.getResponse()
                                            .getHeader(HttpHeaders.CONTENT_DISPOSITION)
                                            .contains("micro")
                                    ? SummaryPdf.AXIS_PHENOTYPE
                                    : SummaryPdf.AXIS_DATE);
            // Rotated text is not covered here: PDFBox's text stripper returns a value axis title (set upwards) in
            // fragments ("Te", "st", "s", "pe", "r d", "ay" for "Tests per day"), so a scan of the read-back text
            // cannot
            // see it whole. The guard for rotated text is the layout-level scan: CultureSummaryContentTest
            // .noTextNamesAMedicine checks allTexts and every Drawn string of the writer's layout, vertical titles
            // included (they are fixed SummaryPdf.AXIS_* constants).
            PdfChecks.Paint paint = PdfChecks.paint(file.getResponse().getContentAsByteArray());
            assertThat(paint.problems()).isEmpty();
            assertThat(PdfChecks.tokenColours()).containsAll(paint.colours());
            for (String text : texts) {
                assertNoIdentifier(text, forbidden);
            }
            if (drawnNames == null) {
                // A results file: no text is exempt.
                for (String text : texts) {
                    for (Pattern pattern : d51) {
                        assertThat(pattern.matcher(text).find())
                                .as("%s in [%s]", pattern, text)
                                .isFalse();
                    }
                }
            } else {
                assertThat(PdfChecks.d51Problems(
                                read,
                                List.of(file.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION)),
                                drawnNames,
                                referenceNames,
                                d51))
                        .isEmpty();
            }
        }
        for (String diff : exportDiffsSince(before)) {
            assertNoIdentifier(diff, forbidden);
        }
        // The export's own log lines hold no identifier, login, user id or UUID at all; no line of the whole log holds
        // a
        // stored patient code, accession number or record id.
        String log = output.getAll();
        List<String> exportLines = log.lines()
                .filter(line -> line.contains("Export generated:") || line.contains("Export failed:"))
                .map(line -> line.substring(line.indexOf("Export ")))
                .toList();
        assertThat(exportLines).hasSizeGreaterThanOrEqualTo(4);
        exportLines.forEach(line -> assertNoIdentifier(line, forbidden));
        List<String> records =
                new ArrayList<>(List.of(microCode, microAccession, patient.toString(), culture.toString()));
        stored.forEach(row -> records.addAll(List.of(
                row.patientCode(),
                row.accessionNo(),
                row.resultId().toString(),
                row.sampleId().toString())));
        records.forEach(value -> assertThat(log).doesNotContain(value));
    }

    private static void assertNoIdentifier(String text, List<String> forbidden) {
        assertThat(UUID_PATTERN.matcher(text).find()).as("a UUID in [%s]", text).isFalse();
        assertThat(PATIENT_CODE.matcher(text).find())
                .as("a patient code in [%s]", text)
                .isFalse();
        assertThat(ACCESSION.matcher(text).find())
                .as("an accession number in [%s]", text)
                .isFalse();
        forbidden.forEach(value -> assertThat(text).doesNotContain(value));
    }

    // ---- U1-15 and U1-16: audit and log ----

    @Test
    void onePdfOneAuditRowAndOneLogLineAndNoneOnAFailure(CapturedOutput output) throws Exception {
        String week = custom(LITERAL, LITERAL.plusDays(6));
        long audits = exportAudits();
        pdfOk(HAEM_CHEM_HEAD, "haem-chem", week);
        assertThat(exportAudits()).isEqualTo(audits + 1);
        JsonNode diff = lastDiff();
        assertThat(diff.propertyNames())
                .containsExactlyInAnyOrder("format", "preset", "firstDay", "lastDay", "rowCount");
        assertThat(diff.get("format").asString()).isEqualTo("pdf");
        assertThat(diff.get("preset").isNull()).isTrue();
        assertThat(diff.get("firstDay").asString()).isEqualTo("2010-09-06");
        assertThat(diff.get("lastDay").asString()).isEqualTo("2010-09-12");
        assertThat(diff.get("rowCount").asLong())
                .as("the results its figures cover")
                .isEqualTo(40);
        assertThat(output.getAll())
                .containsPattern("Export generated: department=haem-chem, format=pdf, rows=40, pages=2, millis=\\d+");

        pdfOk(MICRO_HEAD, "micro", "range=7d");
        int nationalPages = layoutPages(last());
        JsonNode micro = lastDiff();
        assertThat(micro.get("format").asString()).isEqualTo("pdf");
        assertThat(micro.get("preset").asString()).isEqualTo("7d");
        assertThat(micro.has("facility")).isTrue();
        assertThat(micro.get("facility").isNull()).isTrue();
        pdfOk(MICRO_HEAD, "micro", week + "&facility=GPH");
        int gphPages = layoutPages(last());
        assertThat(lastDiff().get("facility").asString()).isEqualTo("GPH");
        // The log's page count is the one the layout gave (S3b.13, D118), three or more for Microbiology.
        assertThat(List.of(nationalPages, gphPages)).allMatch(pages -> pages >= SummaryPdf.FIRST_ANTIBIOGRAM_PAGE);
        assertThat(output.getAll())
                .containsPattern("Export generated: department=micro, format=pdf, facility=all, rows=\\d+, pages="
                        + nationalPages + ", millis=\\d+")
                .containsPattern("Export generated: department=micro, format=pdf, facility=GPH, rows=\\d+, pages="
                        + gphPages + ", millis=\\d+");
        assertThat(exportAudits()).isEqualTo(audits + 3);

        // A failure after page 1: 500, nothing sent, no audit row, the class only in the log.
        doAnswer(invocation -> {
                    throw new IllegalStateException("injected after page 1 " + PATIENT_CODE_ALPHABET);
                })
                .when(pdfWriter)
                .paintPage(any(), any(), any(), eq(2), any());
        MvcResult failed = pdf(HAEM_CHEM_HEAD, "haem-chem", week);
        assertThat(failed.getResponse().getStatus()).isEqualTo(500);
        assertThat(failed.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .isNull();
        assertThat(exportAudits()).isEqualTo(audits + 3);
        assertThat(output.getAll())
                .contains("Export failed: department=haem-chem, format=pdf, cause=java.lang.IllegalStateException")
                .doesNotContain("injected after page 1");
    }

    // ---- privacy review S3.10 U1c, S2 and S5: the time limit and failures while reading ----

    /**
     * The PDF's figures are read in a transaction with the 60-second limit (the connection holder JdbcClient's statements
     * take their query timeout from carries the deadline), and the Excel export's rows in one without a limit, as
     * before.
     */
    @Test
    void thePdfIsReadWithinItsTimeLimitAndTheRowExportsWithoutOne() throws Exception {
        String week = custom(LITERAL, LITERAL.plusDays(6));
        List<ConnectionHolder> pdfHolders = new CopyOnWriteArrayList<>();
        doAnswer(invocation -> {
                    pdfHolders.add((ConnectionHolder) TransactionSynchronizationManager.getResource(dataSource));
                    return invocation.callRealMethod();
                })
                .when(dashboardSummaries)
                .summarise(any(), any());
        doAnswer(invocation -> {
                    pdfHolders.add((ConnectionHolder) TransactionSynchronizationManager.getResource(dataSource));
                    return invocation.callRealMethod();
                })
                .when(amrSummaries)
                .culturesByMonth(any(), any(), any());
        pdfOk(HAEM_CHEM_HEAD, "haem-chem", week);
        pdfOk(MICRO_HEAD, "micro", week);
        assertThat(pdfHolders).hasSize(2);
        for (ConnectionHolder holder : pdfHolders) {
            assertThat(holder).isNotNull();
            assertThat(holder.hasTimeout()).isTrue();
            assertThat(holder.getTimeToLiveInSeconds()).isBetween(1, ExportService.PDF_TIMEOUT_SECONDS);
        }

        List<ConnectionHolder> rowHolders = new CopyOnWriteArrayList<>();
        doAnswer(invocation -> {
                    rowHolders.add((ConnectionHolder) TransactionSynchronizationManager.getResource(dataSource));
                    return invocation.callRealMethod();
                })
                .when(exportWriters)
                .open(any(), any());
        LocalDate empty = nextWindow();
        MvcResult excel = getAs(DIRECTOR, EXPORTS + "xlsx?department=haem-chem&" + custom(empty, empty));
        assertThat(excel.getResponse().getStatus()).isEqualTo(200);
        assertThat(rowHolders).hasSize(1);
        assertThat(rowHolders.getFirst()).isNotNull();
        assertThat(rowHolders.getFirst().hasTimeout()).isFalse();
    }

    /**
     * The time limit reached while the figures are read (injected: a statement cancelled by its query timeout, or
     * refused after the deadline): 503 "Exports are busy" with Retry-After, as when every slot is taken; nothing sent,
     * nothing audited, the exception class only in the log.
     */
    @Test
    void aTimedOutPdfIsBusyAndNotAudited(CapturedOutput output) throws Exception {
        String week = custom(LITERAL, LITERAL.plusDays(6));
        String secret = "injected timeout " + PATIENT_CODE_ALPHABET;
        long audits = exportAudits();
        doAnswer(invocation -> {
                    throw new QueryTimeoutException(secret);
                })
                .when(dashboardSummaries)
                .summarise(any(), any());
        doAnswer(invocation -> {
                    throw new TransactionTimedOutException(secret);
                })
                .when(amrSummaries)
                .culturesByMonth(any(), any(), any());
        for (String department : List.of("haem-chem", "micro")) {
            MvcResult busy = pdf(DIRECTOR, department, week);
            assertThat(busy.getResponse().getStatus()).as(department).isEqualTo(503);
            assertThat(busy.getResponse().getContentType()).startsWith("application/problem+json");
            assertThat(busy.getResponse().getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("5");
            assertThat(busy.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                    .isNull();
            assertThat(json(busy).get("title").asString()).isEqualTo(ExportProblems.BUSY_TITLE);
        }
        assertThat(exportAudits()).isEqualTo(audits);
        String log = output.getAll();
        assertThat(log)
                .contains("Export timed out: department=haem-chem, format=pdf,"
                        + " cause=org.springframework.dao.QueryTimeoutException")
                .contains("Export timed out: department=micro, format=pdf,"
                        + " cause=org.springframework.transaction.TransactionTimedOutException")
                .doesNotContain("injected timeout")
                .doesNotContain("Export failed: department=haem-chem")
                .doesNotContain("Export failed: department=micro");
        // Every slot is free again (checked after each test).
    }

    /**
     * The time limit reached outside the summary's own reads (injected: the deadline passed when the department's
     * dashboard configuration is looked up, before the results or culture path is chosen), caught by {@code
     * exportPdf} itself: 503 "Exports are busy" with Retry-After; nothing sent, nothing audited, and its own log line
     * with the exception class only (no department, no message).
     */
    @Test
    void aTimeoutOutsideTheSummarysReadsIsBusyAndNotAudited(CapturedOutput output) throws Exception {
        String week = custom(LITERAL, LITERAL.plusDays(6));
        String secret = "injected outer timeout " + PATIENT_CODE_ALPHABET;
        long audits = exportAudits();
        doAnswer(invocation -> {
                    throw new TransactionTimedOutException(secret);
                })
                .when(departmentDashboards)
                .forDepartment(any());
        MvcResult busy = pdf(DIRECTOR, "haem-chem", week);
        assertThat(busy.getResponse().getStatus()).isEqualTo(503);
        assertThat(busy.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(busy.getResponse().getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("5");
        assertThat(busy.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .isNull();
        assertThat(json(busy).get("title").asString()).isEqualTo(ExportProblems.BUSY_TITLE);
        assertThat(exportAudits()).isEqualTo(audits);
        assertThat(written).as("nothing given to the PDF writer").isEmpty();
        assertThat(output.getAll())
                .contains("Export timed out: format=pdf,"
                        + " cause=org.springframework.transaction.TransactionTimedOutException")
                .doesNotContain("Export timed out: department=")
                .doesNotContain("Export failed:")
                .doesNotContain("injected outer timeout")
                .doesNotContain(PATIENT_CODE_ALPHABET);
        // Every slot is free again (checked after each test).
    }

    /**
     * Any other failure while Microbiology's figures are read (injected in the cultures by month): 500, nothing sent,
     * nothing audited, the exception class only in the log.
     */
    @Test
    void aFailureWhileReadingTheFiguresIsA500AndNotAudited(CapturedOutput output) throws Exception {
        String week = custom(LITERAL, LITERAL.plusDays(6));
        long audits = exportAudits();
        doAnswer(invocation -> {
                    throw new RuntimeException("injected while reading " + PATIENT_CODE_ALPHABET);
                })
                .when(amrSummaries)
                .culturesByMonth(any(), any(), any());
        MvcResult failed = pdf(MICRO_HEAD, "micro", week + "&facility=GPH");
        assertThat(failed.getResponse().getStatus()).isEqualTo(500);
        assertThat(failed.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(failed.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .isNull();
        assertThat(json(failed).get("title").asString()).isEqualTo(ExportProblems.FAILED_TITLE);
        assertThat(exportAudits()).isEqualTo(audits);
        assertThat(output.getAll())
                .contains("Export failed: department=micro, format=pdf, cause=java.lang.RuntimeException")
                .doesNotContain("injected while reading")
                .doesNotContain(PATIENT_CODE_ALPHABET);
    }

    // ---- helpers: expected PDFs ----

    /**
     * The PDF of {@code code} and {@code period} equals the one built from the dashboard's and the metric endpoints'
     * answers: the same key figures (U1-4), and the same text on both pages, word for word (tables, notes, U1-24, U1-25).
     */
    private void assertEqualsTheApi(String user, String code, String period) throws Exception {
        byte[] actual = pdfOk(user, code, period).getResponse().getContentAsByteArray();
        SummaryDocument document = last();
        DashboardSummaries.Summary figures = PdfExpected.results(path -> apiOk(user, path), code, period);
        List<KpiStates.State> states = new ArrayList<>();
        figures.kpis()
                .forEach(kpi -> KpiStates.of(kpi, figures.range(), figures.previousRange())
                        .ifPresent(states::add));
        boolean ci = states.stream().anyMatch(state -> state instanceof KpiStates.Figure figure && figure.ci());
        assertThat(document.keyFigures())
                .as("%s %s: the key figures KpiStates builds from the dashboard", code, period)
                .isEqualTo(ResultsSummaryContent.keyFigures(states, ci, figures.previousRange()));
        Instant generated = PdfExpected.generatedAt(actual);
        SummaryDocument expected = ResultsSummaryContent.of(
                code.equals("haem-chem") ? "Haematology/Chemistry" : "Serology",
                figures,
                generated,
                LocalDate.ofInstant(generated, GUYANA));
        assertThat(document).as("%s %s", code, period).isEqualTo(expected);
        assertThat(PdfChecks.read(actual).pageTexts())
                .as("%s %s: the text of both pages", code, period)
                .isEqualTo(PdfChecks.read(PdfExpected.pdf(new SummaryPdfWriter(new PdfFonts()), expected))
                        .pageTexts());
        assertThat(PdfChecks.read(actual).pages()).isEqualTo(2);
    }

    private void assertMicroEqualsTheApi(String query, String facility) throws Exception {
        byte[] actual = pdfOk(MICRO_HEAD, "micro", query).getResponse().getContentAsByteArray();
        SummaryDocument document = last();
        SummaryFixtures.Micro figures = PdfExpected.micro(path -> apiOk(MICRO_HEAD, path), query);
        Instant generated = PdfExpected.generatedAt(actual);
        String name = facility == null
                ? null
                : jdbc.sql("SELECT name FROM facility WHERE code = :code")
                        .param("code", facility)
                        .query(String.class)
                        .single();
        java.util.regex.Matcher dates =
                Pattern.compile("from=([0-9-]+)&to=([0-9-]+)").matcher(query);
        assertThat(dates.find()).isTrue();
        CultureExportSummary.Heading heading = new CultureExportSummary.Heading(
                "micro",
                "Microbiology",
                facility == null ? null : new CultureExportSummary.FacilityName(facility, name),
                new gy.gov.moh.nphrl.labplatform.analytics.ReportingPeriods.Period(
                        null,
                        gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison.Window.of(
                                LocalDate.parse(dates.group(1)), LocalDate.parse(dates.group(2)))),
                generated);
        SummaryDocument expected = CultureSummaryContent.of(
                heading,
                figures.figures(),
                figures.months(),
                figures.antibiogram(),
                PdfExpected.referenceCodes(path -> apiOk(MICRO_HEAD, path)));
        assertThat(document).as(query).isEqualTo(expected);
        assertThat(PdfChecks.read(actual).pageTexts())
                .as(query)
                .isEqualTo(PdfChecks.read(PdfExpected.pdf(new SummaryPdfWriter(new PdfFonts()), expected))
                        .pageTexts());
        long months =
                figures.months().stream().mapToLong(AmrSummaries.Month::count).sum();
        assertThat(Long.parseLong(cell(document.keyFigures(), "Cultures received", 1)
                        .replace(",", "")
                        .replace("No cultures received", "0")))
                .as("%s: the months sum to Cultures received", query)
                .isEqualTo(months);
    }

    private JsonNode apiOk(String user, String path) throws Exception {
        MvcResult result = getAs(user, path);
        assertThat(result.getResponse().getStatus())
                .as("%s: %s", path, result.getResponse().getContentAsString())
                .isEqualTo(200);
        return json(result);
    }

    // ---- helpers: requests ----

    private MvcResult pdf(String user, String department, String period) throws Exception {
        return getAs(user, EXPORTS + "pdf?department=" + department + "&" + period);
    }

    private MvcResult pdfOk(String user, String department, String period) throws Exception {
        MvcResult result = pdf(user, department, period);
        assertThat(result.getResponse().getStatus())
                .as(
                        "%s %s %s: %s",
                        user, department, period, result.getResponse().getContentAsString())
                .isEqualTo(200);
        return result;
    }

    private int status(String user, String department, String period) throws Exception {
        return pdf(user, department, period).getResponse().getStatus();
    }

    private static String custom(LocalDate first, LocalDate last) {
        return "from=" + first + "&to=" + last;
    }

    /** The document the last successful PDF was written from. */
    private SummaryDocument last() {
        assertThat(written).isNotEmpty();
        return written.getLast();
    }

    /** One cell's text (its texts joined by " / "), in the row whose first cell is {@code label}. */
    static String cell(Table table, String label, int column) {
        for (List<Cell> row : table.rows()) {
            if (text(row.getFirst()).equals(label)) {
                return text(row.get(column));
            }
        }
        throw new AssertionError("no row " + label);
    }

    static List<String> column(Table table, int column) {
        return table.rows().stream().map(row -> text(row.get(column))).toList();
    }

    private static String text(Cell cell) {
        return String.join(" / ", cell.texts().stream().map(Text::full).toList());
    }

    /** The antibiogram row of {@code organism} (its runs joined), in whichever table holds it. */
    static SummaryDocument.OrganismRow antibiogramRow(SummaryDocument document, String organism) {
        for (SummaryDocument.AntibiogramTable table : document.antibiogram().tables()) {
            for (SummaryDocument.OrganismRow row : table.rows()) {
                if (row.name().stream()
                        .map(SummaryDocument.Run::text)
                        .collect(java.util.stream.Collectors.joining())
                        .equals(organism)) {
                    return row;
                }
            }
        }
        throw new AssertionError("no antibiogram row " + organism);
    }

    /** The lines of the antibiogram cell of {@code organism} and antibiotic {@code code}. */
    static List<String> antibiogramCell(SummaryDocument document, String organism, String code) {
        for (SummaryDocument.AntibiogramTable table : document.antibiogram().tables()) {
            for (SummaryDocument.OrganismRow row : table.rows()) {
                if (row.name().stream()
                        .map(SummaryDocument.Run::text)
                        .collect(java.util.stream.Collectors.joining())
                        .equals(organism)) {
                    for (int index = 0; index < table.antibiotics().size(); index++) {
                        if (table.antibiotics().get(index).code().equals(code)) {
                            return row.cells().get(index).lines();
                        }
                    }
                }
            }
        }
        throw new AssertionError("no antibiogram cell " + organism + " " + code);
    }

    /** The sum of the last column's counts (en dashes left out). */
    static long tableTotal(Table table) {
        long total = 0;
        for (String count : column(table, table.columns().size() - 1)) {
            if (!count.equals(NumberText.NO_VALUE)) {
                total += Long.parseLong(count.replace(",", ""));
            }
        }
        return total;
    }

    private void awaitCount(String metricPath, long expected) throws Exception {
        long seen = -1;
        for (int attempt = 0; attempt < 120 && seen != expected; attempt++) {
            JsonNode answer = apiOk(DIRECTOR, metricPath);
            seen = answer.at("/value/count").asLong();
            if (seen != expected) {
                Thread.sleep(250);
            }
        }
        assertThat(seen)
                .as("a separate transaction sees the committed change before the release")
                .isEqualTo(expected);
    }

    private void relabelFirstKpi(String label) {
        doAnswer(invocation -> {
                    @SuppressWarnings("unchecked")
                    java.util.Optional<DepartmentDashboards.Dashboard> real =
                            (java.util.Optional<DepartmentDashboards.Dashboard>) invocation.callRealMethod();
                    if (!HAEM_CHEM.equals(invocation.getArgument(0)) || real.isEmpty()) {
                        return real;
                    }
                    List<DepartmentDashboards.Kpi> kpis =
                            new ArrayList<>(real.get().kpis());
                    DepartmentDashboards.Kpi first = kpis.getFirst();
                    kpis.set(
                            0,
                            new DepartmentDashboards.Kpi(
                                    first.metric(),
                                    label,
                                    first.test(),
                                    first.comparePrevious(),
                                    first.ci(),
                                    first.specimen()));
                    return java.util.Optional.of(
                            new DepartmentDashboards.Dashboard(kpis, real.get().charts()));
                })
                .when(departmentDashboards)
                .forDepartment(any());
    }

    private long exportAudits() {
        return jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'EXPORT_CREATED'")
                .query(Long.class)
                .single();
    }

    private JsonNode lastDiff() throws Exception {
        String diff = jdbc.sql("""
                        SELECT CAST(diff AS text) FROM audit_event WHERE action = 'EXPORT_CREATED'
                         ORDER BY occurred_at DESC, id DESC LIMIT 1
                        """).query(String.class).single();
        return jsonMapper.readTree(diff);
    }

    private List<String> exportDiffsSince(long skip) {
        return jdbc.sql("""
                        SELECT CAST(diff AS text) FROM audit_event WHERE action = 'EXPORT_CREATED'
                         ORDER BY occurred_at, id OFFSET :skip
                        """).param("skip", skip).query(String.class).list();
    }

    private static List<String> fields(JsonNode problem) {
        List<String> fields = new ArrayList<>();
        problem.get("errors").forEach(error -> fields.add(error.get("field").asString()));
        return fields;
    }

    // ---- helpers: fixtures ----

    /** A fortnight of its own between the start of the data and today, clear of the literal week. */
    private static LocalDate nextWindow() {
        return nextWindow(1);
    }

    /**
     * {@code fortnights} fortnights of their own (a Monday first) between the start of the data and today, clear of the
     * literal week and its previous week.
     */
    private static synchronized LocalDate nextWindow(int fortnights) {
        while (true) {
            int index = NEXT_WINDOW.getAndAdd(fortnights);
            LocalDate window = LocalDate.of(2010, 6, 14).plusDays(14L * index);
            LocalDate end = window.plusDays(14L * fortnights - 1);
            if (end.isAfter(TODAY.minusDays(14))) {
                throw new IllegalStateException("The test windows ran out before today.");
            }
            boolean clearOfLiteral = end.isBefore(LITERAL.minusDays(7)) || window.isAfter(LITERAL.plusDays(6));
            if (clearOfLiteral) {
                return window;
            }
        }
    }

    private static Instant at(LocalDate day, int hour) {
        return day.atTime(hour, 0).atZone(GUYANA).toInstant();
    }

    private UUID testId(UUID department, String code) {
        return jdbc.sql("SELECT id FROM test_definition WHERE department_id = :department AND code = :code")
                .param("department", department)
                .param("code", code)
                .query(UUID.class)
                .single();
    }

    private void culture(
            LocalDate day,
            String facility,
            String specimen,
            String category,
            String organism,
            boolean screened,
            String... phenotypes) {
        culture(day, facility, specimen, category, organism, screened, Map.of(), phenotypes);
    }

    /** One culture of a new coded patient, its isolate with susceptibility letters (S3b.13 U6c). */
    private void culture(
            LocalDate day,
            String facility,
            String specimen,
            String category,
            String organism,
            boolean screened,
            Map<String, String> letters,
            String... phenotypes) {
        UUID test = testId(MICRO, "culture");
        UUID entered = userId(MICRO_ENTRY);
        UUID patient = SummaryTestFixtures.patient(jdbc, test, entered);
        SummaryTestFixtures.culture(
                jdbc,
                test,
                entered,
                patient,
                at(day, 10),
                facility,
                specimen,
                category,
                organism,
                screened,
                letters,
                phenotypes);
    }

    /** What a stored result is known by: the identifiers the scans look for. */
    record StoredResult(UUID resultId, UUID sampleId, String patientCode, String accessionNo) {}

    /** A result to store; released {@code releasedAfter} minutes after receipt (null: not released). */
    record NewResult(
            UUID department,
            String test,
            Instant receivedAt,
            Integer releasedAfter,
            String interpretation,
            BigDecimal value,
            List<String> flags) {

        static NewResult numeric(
                UUID department, String test, Instant receivedAt, int releasedAfter, String value, String... flags) {
            return new NewResult(
                    department, test, receivedAt, releasedAfter, null, new BigDecimal(value), List.of(flags));
        }

        static NewResult qualitative(UUID department, String test, Instant receivedAt, String interpretation) {
            return new NewResult(department, test, receivedAt, 60, interpretation, null, List.of());
        }
    }

    /** Stores the results with plain SQL, then recomputes every rollup key touched (as the listener would). */
    private List<StoredResult> store(NewResult... results) {
        List<StoredResult> stored = new ArrayList<>();
        Map<String, Runnable> keys = new java.util.LinkedHashMap<>();
        UUID enteredBy = userId(ADMIN);
        for (NewResult result : results) {
            UUID test = testId(result.department(), result.test());
            UUID schema = jdbc.sql("SELECT current_form_schema_id FROM test_definition WHERE id = :id")
                    .param("id", test)
                    .query(UUID.class)
                    .single();
            String patientCode = patientCode();
            String accession = "NPHRL-%s-%04d".formatted(ACCESSION_DAY, NEXT_ACCESSION.incrementAndGet());
            UUID patient = UUID.randomUUID();
            jdbc.sql("""
                            INSERT INTO patient (id, patient_code, sex, age_band, region, created_at)
                            VALUES (:id, :code, 'F', '25-34', 4, now())
                            """).param("id", patient).param("code", patientCode).update();
            UUID sample = UUID.randomUUID();
            jdbc.sql("""
                            INSERT INTO sample (id, accession_no, patient_id, department_id, received_at, priority,
                                                created_at)
                            VALUES (:id, :accession, :patient, :department, :receivedAt, 'ROUTINE', now())
                            """)
                    .param("id", sample)
                    .param("accession", accession)
                    .param("patient", patient)
                    .param("department", result.department())
                    .param("receivedAt", utc(result.receivedAt()))
                    .update();
            UUID id = UUID.randomUUID();
            Instant released = result.releasedAfter() == null
                    ? null
                    : result.receivedAt().plusSeconds(60L * result.releasedAfter());
            jdbc.sql("""
                            INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                                received_at, value_numeric, interpretation, flags, status, entered_by,
                                                entered_at, released_at)
                            VALUES (:id, :sample, :department, :test, :schema, :receivedAt, :value, :interpretation,
                                    CAST(:flags AS text[]), 'ENTERED', :enteredBy, :receivedAt, :releasedAt)
                            """)
                    .param("id", id)
                    .param("sample", sample)
                    .param("department", result.department())
                    .param("test", test)
                    .param("schema", schema)
                    .param("receivedAt", utc(result.receivedAt()))
                    .param("value", result.value())
                    .param("interpretation", result.interpretation())
                    .param("flags", result.flags().toArray(String[]::new))
                    .param("enteredBy", enteredBy)
                    .param("releasedAt", released == null ? null : utc(released))
                    .update();
            stored.add(new StoredResult(id, sample, patientCode, accession));
            LocalDate day = LocalDate.ofInstant(result.receivedAt(), GUYANA);
            keys.put(
                    result.department() + "/" + test + "/" + day,
                    () -> SummaryTestFixtures.recompute(context, result.department(), test, day));
        }
        keys.values().forEach(Runnable::run);
        return stored;
    }

    private static String patientCode() {
        StringBuilder code = new StringBuilder("P-");
        for (int i = 0; i < 6; i++) {
            code.append(PATIENT_CODE_ALPHABET.charAt(RANDOM.nextInt(PATIENT_CODE_ALPHABET.length())));
        }
        return code.toString();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
