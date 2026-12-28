package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.LabPlatformApplication;
import gy.gov.moh.nphrl.labplatform.analytics.RollupReadiness;
import gy.gov.moh.nphrl.labplatform.qc.QcReadiness;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The config contract (plan S2.5): every KPI and chart request in {@code haem-chem.json} and {@code serology.json} is
 * executed against the seeded 180 days (a real application start with the synthetic seed, the QC backfill and the
 * rollup build) over real HTTP, and succeeds with a non-empty, well-formed payload, for the department's lab head and
 * for the Director; the dashboard returns the same figures; the planted QC problems are visible in the QC metrics.
 */
@Testcontainers
class DashboardConfigContractIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");

    /** The last seeded day. */
    private static final LocalDate ANCHOR = LocalDate.parse("2026-11-16");

    /** The KPI and chart period: the 30 days ending on the anchor. */
    private static final LocalDate FROM = ANCHOR.minusDays(29);

    private static final String PASSWORD = "fake-test-only-dashboard-contract-password";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final Map<String, String> HEADS = Map.of("haem-chem", "haemchem.head", "serology", "serology.head");

    private static ConfigurableApplicationContext application;
    private static HttpClient http;
    private static String base;
    private static final Map<String, String> TOKENS = new HashMap<>();

    @BeforeAll
    static void seedAndStart() {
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
                "--labplatform.security.jwt-secret=fake-test-only-dashboard-contract-jwt-secret-0000000",
                "--labplatform.seed.user-password=" + PASSWORD,
                "--labplatform.seed.enabled=true",
                "--labplatform.seed.anchor=" + ANCHOR);
        await(application.getBean(RollupReadiness.class)::isReady);
        await(application.getBean(QcReadiness.class)::isReady);
        String port = application.getEnvironment().getProperty("local.server.port");
        base = "http://localhost:" + port;
        http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    }

    @AfterAll
    static void stop() {
        if (application != null) {
            application.close();
        }
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"haem-chem", "serology"})
    void everyConfiguredKpiAndChartSucceedsWithANonEmptyWellFormedPayload(String department) throws Exception {
        JsonNode config = departmentFile(department);
        // S2.15: a retired test is a "by test" point only with results in the period, and the seed writes none.
        int tests = (int) config.get("tests").values().stream()
                .filter(test -> !test.path("retired").asBoolean(false))
                .count();
        int checked = 0;
        for (String user : List.of(HEADS.get(department), "director")) {
            for (String list : List.of("kpis", "charts")) {
                for (JsonNode entry : config.at("/dashboard/" + list)) {
                    JsonNode metric = get(
                            user, "/api/v1/metrics/" + entry.get("metric").asString() + "?" + query(department, entry));
                    assertWellFormed(entry, metric, department, tests);
                    checked++;
                }
            }
        }
        assertThat(checked)
                .isEqualTo(2
                        * (config.at("/dashboard/kpis").size()
                                + config.at("/dashboard/charts").size()));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"haem-chem", "serology"})
    void theDashboardReturnsTheSameFiguresAsEachMetric(String department) throws Exception {
        JsonNode config = departmentFile(department);
        String user = HEADS.get(department);
        JsonNode dashboard =
                get(user, "/api/v1/departments/" + department + "/dashboard?from=" + FROM + "&to=" + ANCHOR);

        for (String list : List.of("kpis", "charts")) {
            JsonNode configured = config.at("/dashboard/" + list);
            JsonNode returned = dashboard.get(list);
            assertThat(returned).hasSize(configured.size());
            for (int i = 0; i < configured.size(); i++) {
                JsonNode entry = configured.get(i);
                JsonNode got = returned.get(i);
                String name = entry.get("metric").asString();
                assertThat(got.get("metric").asString()).isEqualTo(name);
                JsonNode figures = name.startsWith("qc.") ? got.at("/qc/result") : got.get("result");
                if (name.startsWith("qc.")) {
                    assertThat(got.at("/qc/available").asBoolean()).isTrue();
                    assertThat(got.at("/qc/state").asString()).isEqualTo("READY");
                }
                assertThat(figures)
                        .as("%s %s", list, name)
                        .isEqualTo(get(user, "/api/v1/metrics/" + name + "?" + query(department, entry)));
            }
        }
    }

    /** The planted QC problems of the seed, over its 180 days (synthetic-data skill, golden file of S2.3b). */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"director"})
    void thePlantedQcProblemsAreVisibleInTheQcMetrics(String user) throws Exception {
        String all = "from=" + ANCHOR.minusDays(179) + "&to=" + ANCHOR;
        long haemRejected = get(user, "/api/v1/metrics/qc.status?department=haem-chem&" + all)
                .at("/value/qcStatus/rejected")
                .asLong();
        long serologyRejected = get(user, "/api/v1/metrics/qc.status?department=serology&" + all)
                .at("/value/qcStatus/rejected")
                .asLong();
        // S3.13 U4a4b: the HIV ELISA's two planted runs (days 103 and 137) join the 16 of Stage 2.
        assertThat(haemRejected + serologyRejected)
                .as("18 rejected runs in the seed")
                .isEqualTo(16 + 2);
        assertThat(serologyRejected)
                .as("the dengue IgM kit control on day 140 and the two HIV ELISA runs")
                .isEqualTo(1 + 2);
        assertThat(haemRejected).as("Haem/Chem's planted runs are unchanged").isEqualTo(15);

        JsonNode byTest = get(user, "/api/v1/metrics/qc.violations?department=haem-chem&groupBy=test&" + all);
        JsonNode glucose = MetricsIT.point(byTest, "glucose").at("/value/qcViolations/byRule");
        assertThat(rule(glucose, "4-1s")).as("the glucose level 2 shift").isPositive();
        assertThat(rule(glucose, "10x")).isPositive();
        assertThat(rule(MetricsIT.point(byTest, "creatinine").at("/value/qcViolations/byRule"), "1-3s"))
                .isEqualTo(1);
        assertThat(rule(MetricsIT.point(byTest, "haemoglobin").at("/value/qcViolations/byRule"), "2-2s"))
                .isPositive();

        JsonNode precision = get(user, "/api/v1/metrics/qc.precision?department=haem-chem&test=glucose&" + all)
                .at("/value/qcPrecision");
        assertThat(precision)
                .as("two levels, each with a lot change on day 90: four series")
                .hasSize(4);
        long readings = 0;
        long excluded = 0;
        for (JsonNode series : precision) {
            assertThat(series.get("n").asLong()).isPositive();
            assertThat(series.get("excludedRejected").asLong()).isNotNegative();
            assertThat(series.get("cvPercent").asDouble())
                    .as("one lot and level at a time: a few percent, never pooled")
                    .isLessThan(10);
            readings +=
                    series.get("n").asLong() + series.get("excludedRejected").asLong();
            excluded += series.get("excludedRejected").asLong();
        }
        // S2.5b (D47): the readings of rejected runs are left out, whole runs, and counted.
        String glucoseQuery = "department=haem-chem&test=glucose&" + all;
        assertThat(readings)
                .as("n + excludedRejected over the series: every glucose reading of the period")
                .isEqualTo(get(user, "/api/v1/metrics/qc.violations?" + glucoseQuery)
                        .at("/value/qcViolations/readings")
                        .asLong());
        long rejectedRuns = get(user, "/api/v1/metrics/qc.status?" + glucoseQuery)
                .at("/value/qcStatus/rejected")
                .asLong();
        assertThat(rejectedRuns).as("the glucose level 2 shift rejects runs").isPositive();
        assertThat(excluded)
                .as("both levels of every rejected two-level glucose run")
                .isEqualTo(2 * rejectedRuns);
    }

    /**
     * S3.14 (D117): the seeded HIV Ag/Ab ELISA patient results reach Serology's "Positivity by test" (a point with a
     * positive denominator) for the lab head and the Director, over the contract's 30 days; its volume is at most 3 a
     * working day. The dengue IgM tiles' requests are the configured ones, unchanged (the tests above).
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"serology.head", "director"})
    void theHivElisaHasPatientResultsInPositivityByTest(String user) throws Exception {
        String range = "department=serology&from=" + FROM + "&to=" + ANCHOR;
        JsonNode byTest = get(user, "/api/v1/metrics/results.positivity_rate?" + range + "&groupBy=test");
        assertThat(MetricsIT.point(byTest, "hiv_elisa")
                        .at("/value/rate/denominator")
                        .asLong())
                .as("the HIV Ag/Ab ELISA point of Positivity by test")
                .isPositive();

        long workingDays = FROM.datesUntil(ANCHOR.plusDays(1))
                .filter(day -> day.getDayOfWeek() != DayOfWeek.SATURDAY && day.getDayOfWeek() != DayOfWeek.SUNDAY)
                .count();
        long volume = get(user, "/api/v1/metrics/results.volume?" + range + "&test=hiv_elisa")
                .at("/value/count")
                .asLong();
        assertThat(volume).isPositive().isLessThanOrEqualTo(3 * workingDays);
    }

    // ---- requests ----

    /** The metric request of a dashboard entry over the 30 days ending on the anchor. */
    private static String query(String department, JsonNode entry) {
        StringBuilder query = new StringBuilder("department=" + department + "&from=" + FROM + "&to=" + ANCHOR);
        if (entry.has("test")) {
            query.append("&test=").append(entry.get("test").asString());
        }
        if (entry.has("groupBy")) {
            query.append("&groupBy=").append(entry.get("groupBy").asString());
        }
        if (entry.has("compare")) {
            query.append("&compare=").append(entry.get("compare").asString());
        }
        return query.toString();
    }

    private static void assertWellFormed(JsonNode entry, JsonNode metric, String department, int tests) {
        String name = entry.get("metric").asString();
        String what = department + " " + entry;
        assertThat(metric.get("metric").asString()).as(what).isEqualTo(name);
        assertThat(metric.get("department").asString()).isEqualTo(department);
        assertThat(metric.at("/range/days").asLong()).isEqualTo(30);
        JsonNode value = metric.get("value");
        List<String> set = new ArrayList<>();
        value.properties().forEach(member -> {
            if (!member.getValue().isNull()) {
                set.add(member.getKey());
            }
        });
        assertThat(set).as("%s: exactly one value member", what).hasSize(1);
        switch (name) {
            case "results.volume" ->
                assertThat(value.get("count").asLong()).as(what).isPositive();
            case "results.positivity_rate", "results.abnormal_rate" -> {
                assertThat(value.at("/rate/denominator").asLong()).as(what).isPositive();
                assertThat(value.at("/rate/rate").isNumber()).isTrue();
                assertThat(value.at("/rate/lower").asDouble())
                        .isLessThanOrEqualTo(value.at("/rate/upper").asDouble());
            }
            case "results.tat_median", "results.tat_p90" -> {
                assertThat(value.at("/duration/n").asLong()).as(what).isPositive();
                assertThat(value.at("/duration/minutes").asDouble()).isPositive();
            }
            case "qc.status" ->
                assertThat(value.at("/qcStatus/runs").asLong()).as(what).isPositive();
            case "qc.violations" ->
                assertThat(value.at("/qcViolations/readings").asLong()).as(what).isPositive();
            case "qc.precision" -> assertThat(value.get("qcPrecision")).as(what).isNotEmpty();
            default -> throw new AssertionError("unknown metric " + name);
        }
        if (entry.has("compare")) {
            assertThat(metric.get("previous").isObject()).as(what).isTrue();
            assertThat(metric.get("change").isObject()).as(what).isTrue();
            assertThat(metric.at("/previousRange/lastDay").asString())
                    .isEqualTo(FROM.minusDays(1).toString());
        }
        if (entry.has("groupBy")) {
            int expected = switch (entry.get("groupBy").asString()) {
                case "day" -> 30;
                case "week" -> weeks();
                case "region" -> 10;
                case "test" -> entry.has("test") ? 1 : tests;
                default -> throw new AssertionError(what);
            };
            assertThat(metric.get("series")).as(what).hasSize(expected);
            boolean anyData = false;
            for (JsonNode point : metric.get("series")) {
                assertThat(point.get("key").asString()).isNotBlank();
                anyData |= hasData(point.get("value"));
            }
            assertThat(anyData).as("%s: the series has data", what).isTrue();
        } else {
            assertThat(metric.get("series")).isEmpty();
        }
    }

    private static boolean hasData(JsonNode value) {
        return value.path("count").asLong(0) > 0
                || value.at("/rate/denominator").asLong(0) > 0
                || value.at("/duration/n").asLong(0) > 0
                || value.at("/qcStatus/runs").asLong(0) > 0
                || value.at("/qcViolations/readings").asLong(0) > 0;
    }

    private static int weeks() {
        LocalDate monday = FROM.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        int weeks = 0;
        for (; !monday.isAfter(ANCHOR); monday = monday.plusWeeks(1)) {
            weeks++;
        }
        return weeks;
    }

    private static long rule(JsonNode byRule, String code) {
        for (JsonNode rule : byRule) {
            if (rule.get("rule").asString().equals(code)) {
                return rule.get("count").asLong();
            }
        }
        throw new AssertionError("no rule " + code);
    }

    private static JsonNode get(String user, String path) throws Exception {
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(URI.create(base + path))
                        .header("Authorization", "Bearer " + token(user))
                        .timeout(Duration.ofSeconds(60))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode())
                .as("%s %s: %s", user, path, response.body())
                .isEqualTo(200);
        return JSON.readTree(response.body());
    }

    private static String token(String user) throws Exception {
        String cached = TOKENS.get(user);
        if (cached != null) {
            return cached;
        }
        String body = JSON.writeValueAsString(Map.of("username", user, "password", PASSWORD));
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(URI.create(base + "/api/v1/auth/login"))
                        .header("Content-Type", "application/json")
                        .timeout(Duration.ofSeconds(30))
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("login " + user).isEqualTo(200);
        String token = JSON.readTree(response.body()).get("accessToken").asString();
        TOKENS.put(user, token);
        return token;
    }

    private static JsonNode departmentFile(String department) throws IOException {
        try (InputStream in =
                DashboardConfigContractIT.class.getResourceAsStream("/config/departments/" + department + ".json")) {
            assertThat(in).isNotNull();
            return JSON.readTree(in);
        }
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(300);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("not ready within 300 s");
            }
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }
}
