package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.within;

import gy.gov.moh.nphrl.labplatform.LabPlatformApplication;
import gy.gov.moh.nphrl.labplatform.analytics.Descriptive;
import gy.gov.moh.nphrl.labplatform.analytics.WilsonInterval;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.boot.health.contributor.Status;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * The rollup builds across real application starts on one seeded PostgreSQL 17 database (plan S2.4a). The first start
 * seeds the 180 days and rebuilds; every test then empties the rollup tables, which is the state of a database seeded
 * before rollups existed, and starts the application without the seed.
 *
 * <p>S2.15: after the seeding start, results of the retired Dengue NS1 and HIV screen tests are added to seeded days
 * (as on a database that holds results entered before they were retired, with Dengue NS1 equivocal and HIV screen
 * indeterminate results left out of positivity), so every later start builds, resumes (with the progress markers of an
 * interrupted build) or skips over retired and current tests' results mixed on the same days.
 *
 * <p>A build is held at a known point by taking a key's advisory lock from the test, the same lock every recompute
 * takes, so the interrupted build below stops at an exact key without any test hook in the build itself.
 */
@Testcontainers
class RollupStartupIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");

    private static final String ANCHOR = "2026-11-16";

    private static final int DAYS = 180;

    /** Stored rollups right after the start that seeded the database. */
    private static List<String> storedAfterSeeding;

    /** The raw aggregate right after the start that seeded the database (before the retired tests' results). */
    private static List<String> rawAfterSeeding;

    /** Interpretations of the retired tests' results added after seeding, on three seeded days (S2.15). */
    private static final List<List<String>> RETIRED_RESULTS = List.of(
            List.of("dengue_ns1", "POS"),
            List.of("dengue_ns1", "NEG"),
            List.of("dengue_ns1", "EQV"),
            List.of("hiv_screen", "REACTIVE"),
            List.of("hiv_screen", "NON_REACTIVE"),
            List.of("hiv_screen", "INDETERMINATE"));

    private static JdbcClient jdbc;

    @BeforeAll
    static void seedTheDatabase() {
        jdbc = JdbcClient.create(
                new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        try (ConfigurableApplicationContext seeded =
                start("--labplatform.seed.enabled=true", "--labplatform.seed.anchor=" + ANCHOR)) {
            awaitReady(seeded);
            storedAfterSeeding = RollupRawAggregate.stored(jdbc);
            rawAfterSeeding = RollupRawAggregate.raw(jdbc);
        }
        addRetiredTestsResults();
    }

    /**
     * Results of the retired tests on three seeded days (S2.15), each on a sample of its own, next to the seeded
     * dengue IgM, HIV rapid and RPR results of the same days.
     */
    private static void addRetiredTestsResults() {
        LocalDate anchor = LocalDate.parse(ANCHOR);
        int number = 0;
        for (LocalDate day : List.of(anchor.minusDays(100), anchor.minusDays(40), anchor.minusDays(2))) {
            for (List<String> result : RETIRED_RESULTS) {
                number++;
                java.time.Instant received = day.atTime(9, 0)
                        .atZone(java.time.ZoneId.of("America/Guyana"))
                        .toInstant();
                UUID patient = UUID.randomUUID();
                jdbc.sql("""
                                INSERT INTO patient (id, patient_code, sex, age_band, region, created_at)
                                VALUES (:id, :code, 'F', '25-34', 4, now())
                                """)
                        .param("id", patient)
                        .param("code", "P-ZZZZ" + "23456789ABCDEFGHJKMNPQRSTUVWXYZ".charAt(number) + "Z")
                        .update();
                UUID sample = UUID.randomUUID();
                jdbc.sql("""
                                INSERT INTO sample (id, accession_no, patient_id, department_id, received_at, priority,
                                                    created_at)
                                VALUES (:id, :accession, :patient, :department, :receivedAt, 'ROUTINE', now())
                                """)
                        .param("id", sample)
                        .param(
                                "accession",
                                "NPHRL-%s-%04d"
                                        .formatted(
                                                day.format(java.time.format.DateTimeFormatter.ofPattern("yyMMdd")),
                                                9000 + number))
                        .param("patient", patient)
                        .param("department", SeededDepartments.SEROLOGY_ID)
                        .param("receivedAt", java.time.OffsetDateTime.ofInstant(received, java.time.ZoneOffset.UTC))
                        .update();
                jdbc.sql("""
                                INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                                    received_at, interpretation, status, entered_by, entered_at,
                                                    released_at)
                                SELECT :id, :sample, t.department_id, t.id, t.current_form_schema_id, :receivedAt,
                                       :interpretation, 'ENTERED', u.id, :receivedAt, :receivedAt
                                  FROM test_definition t, app_user u
                                 WHERE t.department_id = :department AND t.code = :test AND u.username = 'admin'
                                """)
                        .param("id", UUID.randomUUID())
                        .param("sample", sample)
                        .param("department", SeededDepartments.SEROLOGY_ID)
                        .param("receivedAt", java.time.OffsetDateTime.ofInstant(received, java.time.ZoneOffset.UTC))
                        .param("interpretation", result.get(1))
                        .param("test", result.get(0))
                        .update();
            }
        }
    }

    @BeforeEach
    void emptyTheRollupTables() {
        jdbc.sql("DELETE FROM rollup_build_progress").update();
        jdbc.sql("DELETE FROM daily_result_stats").update();
    }

    // ---- D66: the seed's made-up facilities across a restart without the seed ----

    /**
     * Plan S3b.8 (D66): the application started again on the seeded database <b>without</b>
     * {@code labplatform.seed.enabled} (profile {@code ci}) starts, and the seed's three made-up facilities are still
     * listed and active next to the ten real ones from {@code facilities.json}.
     */
    @Test
    void aRestartWithoutTheSeedKeepsTheMadeUpFacilitiesListedAndActive() {
        try (ConfigurableApplicationContext application = start()) {
            List<gy.gov.moh.nphrl.labplatform.config.Facilities.Facility> listed = application
                    .getBean(gy.gov.moh.nphrl.labplatform.config.Facilities.class)
                    .list(false);
            assertThat(listed)
                    .extracting(gy.gov.moh.nphrl.labplatform.config.Facilities.Facility::code)
                    .hasSize(13)
                    .contains("DEMO-A", "DEMO-B", "DEMO-C", "GPH", "NARH", "MDRH");
            assertThat(listed)
                    .filteredOn(facility -> facility.code().startsWith("DEMO-"))
                    .extracting(gy.gov.moh.nphrl.labplatform.config.Facilities.Facility::name)
                    .containsExactlyInAnyOrder(
                            "Demo Hospital A (made-up)", "Demo Hospital B (made-up)", "Demo Health Centre C (made-up)");
        }
        assertThat(jdbc.sql("SELECT count(*) FROM facility WHERE is_synthetic AND active")
                        .query(Long.class)
                        .single())
                .isEqualTo(3);
    }

    // ---- raw = rebuild over the seeded data ----

    @Test
    void theRebuildAfterSeedingEqualsTheRawAggregateRowForRow() {
        assertThat(storedAfterSeeding).isNotEmpty().isEqualTo(rawAfterSeeding);
        assertThat(RollupRawAggregate.raw(jdbc))
                .as("the retired tests' results added afterwards are rows of their own")
                .hasSize(rawAfterSeeding.size() + 3 * 2)
                .containsAll(rawAfterSeeding);
    }

    /**
     * S2.15: the seed writes the current tests only; the retired tests' rows here are the ones added after it, and the
     * rebuild over the mixed days applies each test's own positivity rule.
     */
    @Test
    void retiredAndCurrentTestsResultsOnTheSameDaysAreRolledUpWithTheirOwnRules() {
        try (ConfigurableApplicationContext application = start()) {
            awaitReady(application);
        }

        assertThat(RollupRawAggregate.stored(jdbc)).isEqualTo(RollupRawAggregate.raw(jdbc));
        Map<String, Object> retired = jdbc.sql("""
                        SELECT sum(d.total_count) AS total, sum(d.eligible_count) AS eligible,
                               sum(d.positive_count) AS positive, count(DISTINCT d.day) AS days
                          FROM daily_result_stats d JOIN test_definition t ON t.id = d.test_definition_id
                         WHERE t.code IN ('dengue_ns1', 'hiv_screen')
                        """).query().singleRow();
        assertThat(count(retired, "total")).isEqualTo(3L * RETIRED_RESULTS.size());
        assertThat(count(retired, "eligible"))
                .as("Dengue NS1 EQV and HIV screen INDETERMINATE left out on each day")
                .isEqualTo(3L * (RETIRED_RESULTS.size() - 2));
        assertThat(count(retired, "positive"))
                .as("POS and REACTIVE on each day")
                .isEqualTo(3L * 2);
        assertThat(count(retired, "days")).isEqualTo(3);
        List<String> seededCodes = jdbc.sql("""
                        SELECT DISTINCT t.code FROM result r JOIN test_definition t ON t.id = r.test_definition_id
                          JOIN sample s ON s.id = r.sample_id
                         WHERE split_part(s.accession_no, '-', 3)::int < 9000 ORDER BY t.code
                        """).query(String.class).list();
        // The eight clinical tests (the HIV Ag/Ab ELISA since S3.14) and, since S3b.8, the Microbiology culture; never
        // a retired test.
        assertThat(seededCodes)
                .containsExactly(
                        "creatinine",
                        "culture",
                        "dengue_igm",
                        "glucose",
                        "haemoglobin",
                        "hiv_elisa",
                        "hiv_rapid",
                        "syphilis_rpr",
                        "wbc");
    }

    @Test
    void volumePositivityAndWilsonIntervalFromTheRollupsEqualTheRawResults() {
        try (ConfigurableApplicationContext application = start()) {
            awaitReady(application);
        }

        List<Map<String, Object>> fromRollups = jdbc.sql("""
                        SELECT t.code, d.day, sum(d.total_count) AS volume, sum(d.eligible_count) AS eligible,
                               sum(d.positive_count) AS positive
                          FROM daily_result_stats d JOIN test_definition t ON t.id = d.test_definition_id
                         GROUP BY t.code, d.day ORDER BY t.code, d.day
                        """).query().listOfRows();
        List<Map<String, Object>> fromRaw = jdbc.sql("""
                        SELECT t.code, CAST(r.received_at AT TIME ZONE 'America/Guyana' AS date) AS day,
                               count(*) AS volume,
                               count(*) FILTER (WHERE (t.code = 'dengue_ns1' AND r.interpretation <> 'EQV')
                                   OR (t.code = 'hiv_screen' AND r.interpretation <> 'INDETERMINATE')
                                   OR (t.code IN ('syphilis_rpr', 'dengue_igm', 'hiv_rapid', 'hiv_elisa')
                                       AND r.interpretation IS NOT NULL)
                                   OR (t.code = 'culture' AND r.interpretation <> 'REJECTED')) AS eligible,
                               count(*) FILTER (WHERE (t.code = 'dengue_ns1' AND r.interpretation = 'POS')
                                   OR (t.code IN ('hiv_screen', 'syphilis_rpr') AND r.interpretation = 'REACTIVE')
                                   OR (t.code IN ('dengue_igm', 'hiv_rapid', 'hiv_elisa')
                                       AND r.interpretation = 'POSITIVE')
                                   OR (t.code = 'culture' AND r.interpretation = 'ORGANISM_ISOLATED'))
                                   AS positive
                          FROM result r JOIN test_definition t ON t.id = r.test_definition_id
                         GROUP BY 1, 2 ORDER BY 1, 2
                        """).query().listOfRows();

        assertThat(fromRollups).hasSameSizeAs(fromRaw).isNotEmpty();
        for (int i = 0; i < fromRaw.size(); i++) {
            Map<String, Object> rollup = fromRollups.get(i);
            Map<String, Object> raw = fromRaw.get(i);
            assertThat(rollup.get("code")).isEqualTo(raw.get("code"));
            assertThat(rollup.get("day")).isEqualTo(raw.get("day"));
            assertThat(count(rollup, "volume")).isEqualTo(count(raw, "volume"));
            assertThat(WilsonInterval.of(count(rollup, "positive"), count(rollup, "eligible")))
                    .isEqualTo(WilsonInterval.of(count(raw, "positive"), count(raw, "eligible")));
        }
        long dengueVolume = fromRaw.stream()
                .filter(row -> "dengue_ns1".equals(row.get("code")))
                .mapToLong(row -> count(row, "volume"))
                .sum();
        long dengueEligible = fromRaw.stream()
                .filter(row -> "dengue_ns1".equals(row.get("code")))
                .mapToLong(row -> count(row, "eligible"))
                .sum();
        assertThat(dengueEligible)
                .as("the retired test's stored equivocal results are excluded")
                .isLessThan(dengueVolume);
        long igmVolume = fromRaw.stream()
                .filter(row -> "dengue_igm".equals(row.get("code")))
                .mapToLong(row -> count(row, "volume"))
                .sum();
        long igmEligible = fromRaw.stream()
                .filter(row -> "dengue_igm".equals(row.get("code")))
                .mapToLong(row -> count(row, "eligible"))
                .sum();
        assertThat(igmVolume).as("the seed writes dengue IgM").isPositive();
        assertThat(igmEligible).as("dengue IgM has no exclusions").isEqualTo(igmVolume);
        // S3.14: the seeded HIV Ag/Ab ELISA results are rolled up with their own rule (POSITIVE, no exclusions), and
        // the rollup's counts equal the raw ones (checked row by row above).
        long elisaVolume = sum(fromRaw, "hiv_elisa", "volume");
        assertThat(elisaVolume).as("the seed writes HIV Ag/Ab ELISA results").isPositive();
        assertThat(sum(fromRaw, "hiv_elisa", "eligible"))
                .as("the HIV Ag/Ab ELISA has no exclusions")
                .isEqualTo(elisaVolume)
                .isEqualTo(sum(fromRollups, "hiv_elisa", "eligible"));
        assertThat(sum(fromRaw, "hiv_elisa", "positive"))
                .as("positive HIV Ag/Ab ELISA results")
                .isPositive()
                .isEqualTo(sum(fromRollups, "hiv_elisa", "positive"));
    }

    private static long sum(List<Map<String, Object>> rows, String code, String column) {
        return rows.stream()
                .filter(row -> code.equals(row.get("code")))
                .mapToLong(row -> count(row, column))
                .sum();
    }

    @Test
    void numericStatisticsFromTheRollupsEqualTheRawValues() {
        try (ConfigurableApplicationContext application = start()) {
            awaitReady(application);
        }
        UUID glucose = jdbc.sql("SELECT id FROM test_definition WHERE code = 'glucose'")
                .query(UUID.class)
                .single();

        Map<String, Object> sums = jdbc.sql("""
                        SELECT sum(numeric_count) AS n, sum(numeric_sum) AS total, sum(numeric_sum_sq) AS squares
                          FROM daily_result_stats WHERE test_definition_id = :test
                        """).param("test", glucose).query().singleRow();
        List<BigDecimal> values = jdbc.sql("SELECT value_numeric FROM result WHERE test_definition_id = :test")
                .param("test", glucose)
                .query(BigDecimal.class)
                .list();

        Descriptive fromRollup = Descriptive.fromRollup(
                count(sums, "n"), (BigDecimal) sums.get("total"), (BigDecimal) sums.get("squares"));
        Descriptive fromValues = Descriptive.of(values);
        assertThat(fromRollup.n()).isEqualTo(values.size());
        assertThat(fromRollup.mean()).isCloseTo(fromValues.mean(), within(1e-9));
        assertThat(fromRollup.sd()).isCloseTo(fromValues.sd(), within(1e-9));
        assertThat(fromRollup.cvPercent()).isCloseTo(fromValues.cvPercent(), within(1e-9));
    }

    // ---- upgrade ----

    @Test
    void anAlreadySeededDatabaseWithoutRollupsBuildsAll180DaysAtStartup() throws Exception {
        RollupKey firstKey = keyInBuildOrder(0);
        ConfigurableApplicationContext application;
        try (HeldLock held = new HeldLock(firstKey)) {
            application = start();

            assertThat(application.getBean(RollupBuilds.class).isReady()).isFalse();
            assertThat(application
                            .getBean(HealthEndpoint.class)
                            .healthForPath("readiness")
                            .getStatus())
                    .isEqualTo(Status.OUT_OF_SERVICE);
            assertThat(readinessHttpStatus(application)).isEqualTo(503);
        }
        try (application) {
            awaitReady(application);

            assertThat(application
                            .getBean(HealthEndpoint.class)
                            .healthForPath("readiness")
                            .getStatus())
                    .isEqualTo(Status.UP);
            assertThat(readinessHttpStatus(application)).isEqualTo(200);
        }

        assertThat(RollupRawAggregate.stored(jdbc)).isEqualTo(RollupRawAggregate.raw(jdbc));
        List<LocalDate> haemChemDays = jdbc.sql("""
                        SELECT DISTINCT day FROM daily_result_stats WHERE department_id = :department ORDER BY day
                        """)
                .param("department", SeededDepartments.HAEM_CHEM_ID)
                .query(LocalDate.class)
                .list();
        assertThat(haemChemDays).hasSize(DAYS);
        assertThat(haemChemDays.getFirst()).isEqualTo(LocalDate.parse(ANCHOR).minusDays(DAYS - 1L));
        assertThat(haemChemDays.getLast()).isEqualTo(LocalDate.parse(ANCHOR));
        assertThat(markerCount()).isEqualTo(rawKeyCount());
    }

    // ---- interrupted build ----

    @Test
    void aBuildInterruptedByAShutdownResumesAtTheNextStartWithoutRedoingFinishedKeys() throws Exception {
        int finishedBeforeTheHeldKey = 50;
        RollupKey heldKey = keyInBuildOrder(finishedBeforeTheHeldKey);
        ConfigurableApplicationContext interrupted;
        CompletableFuture<Void> closing;
        try (HeldLock held = new HeldLock(heldKey)) {
            interrupted = start();
            await(() -> markerCount() == finishedBeforeTheHeldKey);
            RollupBuilds builds = interrupted.getBean(RollupBuilds.class);

            closing = CompletableFuture.runAsync(interrupted::close);
            await(builds::isStopping);
        }
        closing.get(120, TimeUnit.SECONDS);

        long total = rawKeyCount();
        assertThat(markerCount())
                .as("the key in progress finished; no further key started")
                .isEqualTo(finishedBeforeTheHeldKey + 1L);
        assertThat(total).isGreaterThan(finishedBeforeTheHeldKey + 1L);
        List<String> finished = markers();

        try (ConfigurableApplicationContext resumed = start()) {
            awaitReady(resumed);
        }

        assertThat(markerCount()).isEqualTo(total);
        assertThat(markers()).as("finished keys were not rebuilt").containsAll(finished);
        assertThat(RollupRawAggregate.stored(jdbc)).isEqualTo(RollupRawAggregate.raw(jdbc));
    }

    // ---- health while building, and recovery from a failed key ----

    @Test
    void whileABuildIsBlockedTheApplicationIsAliveButNotReady() throws Exception {
        ConfigurableApplicationContext application;
        try (HeldLock held = new HeldLock(keyInBuildOrder(0))) {
            application = start();

            assertThat(healthHttpStatus(application, "liveness")).isEqualTo(200);
            assertThat(healthHttpStatus(application, "readiness")).isEqualTo(503);
        }
        try (application) {
            awaitReady(application);

            assertThat(healthHttpStatus(application, "liveness")).isEqualTo(200);
            assertThat(healthHttpStatus(application, "readiness")).isEqualTo(200);
        }
    }

    /**
     * A database trigger makes one key's recompute fail until the test removes it. The failure counter is a sequence
     * because sequences keep counting when the failing transaction rolls back.
     */
    @Test
    void aFailedKeyKeepsReadinessDownUntilTheAutomaticRetrySucceeds() throws Exception {
        RollupKey failing = keyInBuildOrder(0);
        try {
            execute("CREATE SEQUENCE rollup_test_failures");
            execute("""
                    CREATE FUNCTION rollup_test_fail() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN
                        PERFORM nextval('rollup_test_failures');
                        RAISE EXCEPTION 'injected rollup failure';
                    END $$
                    """);
            execute("""
                    CREATE TRIGGER rollup_test_fail BEFORE INSERT ON rollup_build_progress FOR EACH ROW
                    WHEN (NEW.department_id = '%s' AND NEW.test_definition_id = '%s' AND NEW.day = '%s')
                    EXECUTE FUNCTION rollup_test_fail()
                    """.formatted(failing.departmentId(), failing.testDefinitionId(), failing.day()));

            try (ConfigurableApplicationContext application = start()) {
                RollupBuilds builds = application.getBean(RollupBuilds.class);
                // Two failures: the first attempt and the first automatic retry.
                await(() -> injectedFailures() >= 2);

                assertThat(builds.isReady()).isFalse();
                assertThat(healthHttpStatus(application, "readiness")).isEqualTo(503);

                execute("DROP TRIGGER rollup_test_fail ON rollup_build_progress");
                awaitReady(application);

                assertThat(healthHttpStatus(application, "readiness")).isEqualTo(200);
            }

            assertThat(RollupRawAggregate.stored(jdbc)).isEqualTo(RollupRawAggregate.raw(jdbc));
            assertThat(markerCount()).isEqualTo(rawKeyCount());
        } finally {
            execute("DROP TRIGGER IF EXISTS rollup_test_fail ON rollup_build_progress");
            execute("DROP FUNCTION IF EXISTS rollup_test_fail()");
            execute("DROP SEQUENCE IF EXISTS rollup_test_failures");
        }
    }

    // ---- on-demand full rebuild ----

    @Test
    void theRebuildOptionRecomputesEveryKeyEvenWhenAllAreMarked() {
        try (ConfigurableApplicationContext first = start()) {
            awaitReady(first);
        }
        List<String> before = markers();
        jdbc.sql("UPDATE daily_result_stats SET total_count = total_count + 1").update();

        try (ConfigurableApplicationContext rebuilt = start("--labplatform.rollups.rebuild=full")) {
            awaitReady(rebuilt);
        }

        assertThat(RollupRawAggregate.stored(jdbc)).isEqualTo(RollupRawAggregate.raw(jdbc));
        assertThat(markers()).hasSameSizeAs(before).doesNotContainAnyElementsOf(before);
    }

    @Test
    void aStartWithAllKeysMarkedIsReadyAtOnceAndChangesNothing() {
        try (ConfigurableApplicationContext first = start()) {
            awaitReady(first);
        }
        List<String> before = markers();

        try (ConfigurableApplicationContext second = start()) {
            assertThat(second.getBean(RollupBuilds.class).isReady()).isTrue();
        }

        assertThat(markers()).isEqualTo(before);
    }

    @Test
    void anUnknownRebuildValueFailsStartup() {
        Throwable failure = catchThrowable(() -> start("--labplatform.rollups.rebuild=everything"));

        List<String> messages = new ArrayList<>();
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            messages.add(String.valueOf(cause.getMessage()));
        }
        assertThat(messages).contains(RollupProperties.INVALID_REBUILD);
    }

    // ---- helpers ----

    /** Holds a key's advisory lock on a connection of its own until closed, so a build waits on that key. */
    private static final class HeldLock implements AutoCloseable {

        private final Connection connection;

        HeldLock(RollupKey key) throws SQLException {
            connection =
                    DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
            connection.setAutoCommit(false);
            try (PreparedStatement lock =
                    connection.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
                lock.setString(1, key.lockName());
                lock.execute();
            }
        }

        @Override
        public void close() throws SQLException {
            connection.rollback();
            connection.close();
        }
    }

    /** Starts the application on the shared database; the {@code ci} profile allows the seed and its logins. */
    private static ConfigurableApplicationContext start(String... extra) {
        SpringApplication application = new SpringApplication(LabPlatformApplication.class);
        application.setRegisterShutdownHook(false);
        List<String> args = new ArrayList<>(List.of(
                "--spring.profiles.active=ci",
                "--labplatform.identity.mode=local",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.docker.compose.enabled=false",
                "--server.port=0",
                "--labplatform.jobs.worker.enabled=false",
                "--labplatform.security.jwt-secret=fake-test-only-rollup-startup-jwt-secret-000000000000",
                "--labplatform.seed.user-password=fake-test-only-rollup-startup-password",
                // These tests hold a key's lock on purpose; the limit itself is covered by RollupLockTimeoutIT.
                "--labplatform.rollups.lock-timeout=PT5M"));
        args.addAll(List.of(extra));
        return application.run(args.toArray(String[]::new));
    }

    private static void awaitReady(ConfigurableApplicationContext application) {
        await(application.getBean(RollupBuilds.class)::isReady);
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(180);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("condition not met in time");
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted while waiting");
            }
        }
    }

    private static int readinessHttpStatus(ConfigurableApplicationContext application) throws Exception {
        return healthHttpStatus(application, "readiness");
    }

    /** The HTTP status of the public health group {@code group} ({@code liveness} or {@code readiness}). */
    private static int healthHttpStatus(ConfigurableApplicationContext application, String group) throws Exception {
        String port = application.getEnvironment().getProperty("local.server.port");
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(
                            HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health/" + group))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.discarding())
                    .statusCode();
        }
    }

    private static long injectedFailures() {
        return jdbc.sql("SELECT CASE WHEN is_called THEN last_value ELSE 0 END FROM rollup_test_failures")
                .query(Long.class)
                .single();
    }

    /** Runs test-only DDL on a connection of its own (plain JDBC: the text holds dollar quoting). */
    private static void execute(String sql) throws SQLException {
        try (Connection connection = DriverManager.getConnection(
                        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
                java.sql.Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    /** The key at {@code position} in the order the build works through them (newest day first). */
    private static RollupKey keyInBuildOrder(int position) {
        return jdbc.sql("""
                        SELECT DISTINCT department_id, test_definition_id,
                               CAST(received_at AT TIME ZONE 'America/Guyana' AS date) AS day
                          FROM result
                         ORDER BY day DESC, department_id, test_definition_id
                         OFFSET :position LIMIT 1
                        """)
                .param("position", position)
                .query((rs, number) -> new RollupKey(
                        rs.getObject("department_id", UUID.class),
                        rs.getObject("test_definition_id", UUID.class),
                        rs.getObject("day", LocalDate.class)))
                .single();
    }

    private static long rawKeyCount() {
        return jdbc.sql("""
                        SELECT count(*) FROM (
                            SELECT DISTINCT department_id, test_definition_id,
                                   CAST(received_at AT TIME ZONE 'America/Guyana' AS date) FROM result) keys
                        """).query(Long.class).single();
    }

    private static long markerCount() {
        return jdbc.sql("SELECT count(*) FROM rollup_build_progress")
                .query(Long.class)
                .single();
    }

    /** Every marker with its completion time, so a rebuilt key shows up as a changed entry. */
    private static List<String> markers() {
        return jdbc.sql("""
                        SELECT concat_ws('|', department_id, test_definition_id, day, completed_at) AS marker
                          FROM rollup_build_progress ORDER BY marker
                        """).query(String.class).list();
    }

    private static long count(Map<String, Object> row, String column) {
        return ((Number) row.get(column)).longValue();
    }
}
