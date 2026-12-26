package gy.gov.moh.nphrl.labplatform.exports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.LabPlatformApplication;
import gy.gov.moh.nphrl.labplatform.analytics.RollupReadiness;
import gy.gov.moh.nphrl.labplatform.qc.QcReadiness;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.json.JsonMapper;

/**
 * Preview files of the PDF summary for the reviews (plan S3.10, U1c and decision point 2), opt-in with
 * {@code -Dlabplatform.pdf.preview=true}: the made-up fixture documents at their widest and fullest
 * ({@link SummaryFixtures}) and the summaries of the seeded 180 days over real HTTP, each written as a PDF and as one
 * 110 dpi PNG per page (PDFBox's {@link PDFRenderer}) to {@code .verification/stage3b-s3b.13/pdf/} at the repository
 * root (gitignored; S3b.13's owner previews, row 37: Microbiology nationally and at DEMO-A over 180 days and nationally
 * over 30 days). Synthetic data only; no assertion beyond "written, with the page count its layout gives" (two for a
 * results file, three or more for Microbiology with its antibiogram, D118), because the files are for people to read.
 */
@Testcontainers
@EnabledIfSystemProperty(named = "labplatform.pdf.preview", matches = "true")
class PdfPreviewIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");

    static final Path OUT = Path.of("..", ".verification", "stage3b-s3b.13", "pdf");

    static final float DPI = 110;

    /** The last seeded day. */
    private static final LocalDate ANCHOR = LocalDate.parse("2026-11-16");

    private static final LocalDate FIRST = ANCHOR.minusDays(179);

    private static final String PASSWORD = "fake-test-only-pdf-preview-password";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** The fixture documents: the widest strings at 366 days, the fullest trend column, the longest labels. */
    @Test
    void fixturePreviews() throws IOException {
        LocalDate today = SummaryPdfWriterTest.TODAY;
        Map<String, SummaryDocument> documents = new LinkedHashMap<>();
        documents.put(
                "fixture-serology-30d",
                SummaryPdfWriterTest.results(
                        "Serology", SummaryFixtures.serology(today.minusDays(29), today, false, "READY")));
        documents.put(
                "fixture-serology-366d-widest",
                SummaryPdfWriterTest.results(
                        "Serology", SummaryFixtures.serology(today.minusDays(365), today, true, "READY")));
        documents.put(
                "fixture-haem-chem-90d-not-permitted",
                SummaryPdfWriterTest.results(
                        "Haematology/Chemistry",
                        SummaryFixtures.haemChem(today.minusDays(89), today, false, "NOT_PERMITTED")));
        // With the charts (U2): the plain 90 days of both results departments, and a year.
        documents.put(
                "fixture-haem-chem-90d",
                SummaryPdfWriterTest.results(
                        "Haematology/Chemistry", SummaryFixtures.haemChem(today.minusDays(89), today, false, "READY")));
        documents.put(
                "fixture-serology-90d",
                SummaryPdfWriterTest.results(
                        "Serology", SummaryFixtures.serology(today.minusDays(89), today, false, "READY")));
        documents.put(
                "fixture-serology-366d",
                SummaryPdfWriterTest.results(
                        "Serology", SummaryFixtures.serology(today.minusDays(365), today, false, "READY")));
        documents.put("fixture-serology-fullest-trend", SummaryPdfWriterTest.fullestTrendColumn());
        documents.put("fixture-haem-chem-longest-labels", SummaryPdfWriterTest.longestLabels());
        SummaryFixtures.Micro widest = SummaryFixtures.micro(today.minusDays(365), today, true);
        documents.put(
                "fixture-micro-366d-widest",
                CultureSummaryContent.of(
                        SummaryFixtures.microHeading(today.minusDays(365), today, null, SummaryPdfWriterTest.GENERATED),
                        widest.figures(),
                        widest.months(),
                        widest.antibiogram(),
                        SummaryFixtures.referenceCodes()));
        SummaryFixtures.Micro quarter = SummaryFixtures.micro(today.minusDays(89), today, false);
        documents.put(
                "fixture-micro-90d-facility",
                CultureSummaryContent.of(
                        SummaryFixtures.microHeading(
                                today.minusDays(89),
                                today,
                                new CultureExportSummary.FacilityName("DEMO-B", "Demo Hospital B (made-up)"),
                                SummaryPdfWriterTest.GENERATED),
                        quarter.figures(),
                        quarter.months(),
                        quarter.antibiogram(),
                        SummaryFixtures.referenceCodes()));
        // The fixtures are deterministic (fixed dates), so each page count is pinned (Codex review of U6): results
        // files two; the widest Microbiology fixture four (Enterobacterales on page 3, the rest with the key on page
        // 4);
        // the 90-day fixture three (one organism per panel: every table, the key and the note fit page 3).
        Map<String, Integer> pages = Map.of("fixture-micro-366d-widest", 4, "fixture-micro-90d-facility", 3);
        for (Map.Entry<String, SummaryDocument> entry : documents.entrySet()) {
            int expected = pages.getOrDefault(entry.getKey(), SummaryPdf.RESULTS_PAGES);
            assertThat(SummaryPdfWriterTest.WRITER.layout(entry.getValue()).pages())
                    .as(entry.getKey())
                    .isEqualTo(expected);
            write(entry.getKey(), SummaryPdfWriterTest.write(entry.getValue()), expected);
        }
    }

    /** The seeded half year, over real HTTP after a real start with the synthetic seed. */
    @Test
    void seededPreviews() throws Exception {
        SpringApplication app = new SpringApplication(LabPlatformApplication.class);
        app.setRegisterShutdownHook(false);
        try (ConfigurableApplicationContext application = app.run(
                "--spring.profiles.active=ci",
                "--labplatform.identity.mode=local",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.docker.compose.enabled=false",
                "--server.port=0",
                "--labplatform.jobs.worker.enabled=false",
                "--labplatform.security.jwt-secret=fake-test-only-pdf-preview-jwt-secret-00000000000000000",
                "--labplatform.seed.user-password=" + PASSWORD,
                "--labplatform.seed.enabled=true",
                "--labplatform.seed.anchor=" + ANCHOR)) {
            await(application.getBean(RollupReadiness.class)::isReady);
            await(application.getBean(QcReadiness.class)::isReady);
            String base =
                    "http://localhost" + ":" + application.getEnvironment().getProperty("local.server.port");
            HttpClient http = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(10))
                    .build();
            String halfYear = "from=" + FIRST + "&to=" + ANCHOR;
            List<List<String>> cases = List.of(
                    List.of("seeded-haem-chem-180d", "haemchem.head", "haem-chem", halfYear),
                    List.of(
                            "seeded-serology-year",
                            "serology.head",
                            "serology",
                            "from=" + ANCHOR.minusDays(364) + "&to=" + ANCHOR),
                    List.of("seeded-micro-180d-all-facilities", "micro.head", "micro", halfYear),
                    List.of("seeded-micro-180d-demo-a", "micro.head", "micro", halfYear + "&facility=DEMO-A"),
                    List.of("seeded-micro-180d-demo-b", "micro.head", "micro", halfYear + "&facility=DEMO-B"),
                    List.of(
                            "seeded-micro-30d-all-facilities",
                            "micro.head",
                            "micro",
                            "from=" + ANCHOR.minusDays(29) + "&to=" + ANCHOR));
            for (List<String> one : cases) {
                String token = token(http, base, one.get(1));
                HttpResponse<byte[]> response = http.send(
                        HttpRequest.newBuilder(URI.create(
                                        base + "/api/v1/exports/pdf?department=" + one.get(2) + "&" + one.get(3)))
                                .header("Authorization", "Bearer " + token)
                                .timeout(Duration.ofMinutes(2))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                assertThat(response.statusCode()).as(one.getFirst()).isEqualTo(200);
                // The seed at the fixed anchor is deterministic, so each page count is pinned (Codex review of U6):
                // results files two; every Microbiology file four. All facilities over 180 and 30 days and DEMO-A over
                // 180 days: Enterobacterales on page 3 (after the short-range line at DEMO-A and over 30 days), the
                // four
                // small tables, the key and the note on page 4; DEMO-B: Enterobacterales and P. aeruginosa on page 3.
                write(one.getFirst(), response.body(), one.get(2).equals("micro") ? 4 : SummaryPdf.RESULTS_PAGES);
            }
        }
    }

    /**
     * Writes the PDF and one PNG per page.
     *
     * @param pages the page count the file must have (pinned per scenario; every scenario here has fixed dates)
     */
    private static void write(String name, byte[] pdf, int pages) throws IOException {
        Files.createDirectories(OUT);
        Files.write(OUT.resolve(name + ".pdf"), pdf);
        try (PDDocument document = Loader.loadPDF(pdf)) {
            assertThat(document.getNumberOfPages()).as(name).isEqualTo(pages);
            PDFRenderer renderer = new PDFRenderer(document);
            for (int page = 0; page < document.getNumberOfPages(); page++) {
                BufferedImage image = renderer.renderImageWithDPI(page, DPI);
                ImageIO.write(
                        image,
                        "png",
                        OUT.resolve(name + "-page-" + (page + 1) + ".png").toFile());
            }
        }
        System.out.println(
                "[pdf preview] " + OUT.resolve(name + ".pdf").toAbsolutePath().normalize());
    }

    private static String token(HttpClient http, String base, String username) throws Exception {
        String body = JSON.writeValueAsString(Map.of("username", username, "password", PASSWORD));
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(URI.create(base + "/api/v1/auth/login"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        return JSON.readTree(response.body()).get("accessToken").asString();
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("the application did not become ready in time");
            }
            Thread.sleep(200);
        }
    }
}
