package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.SamplesAndResultsApiSupport;
import gy.gov.moh.nphrl.labplatform.analytics.RollupReadiness;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards;
import gy.gov.moh.nphrl.labplatform.config.Facilities;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcEvaluationService;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcEvaluationService.NewReading;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcEvaluationService.NewRun;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcReadinessSwitch;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcRunChange;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcWriteResult;
import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.TestInfo;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Shared fixture for the metric and dashboard tests of step S2.5: the whole application (the {@code DepartmentIsolationIT}
 * set-up, with its own database because this class adds beans), with
 *
 * <ul>
 *   <li>readiness switches: the shared context's {@link QcReadinessSwitch} (S2.6a) for {@code QcReadiness}, and
 *       {@link ControllableRollupReadiness} for {@code RollupReadiness}; both report the real state unless a test
 *       forces another (always reset after each test);
 *   <li>a spy on {@link QcMetricsJdbc}, so a test can hold a QC read at a known point (latches) without any test hook in
 *       production code; it calls the real methods unless a test says otherwise (reset after each test);
 *   <li>fixtures written with plain SQL in Guyana-day windows of their own ({@link #nextWindow()}), far from any other
 *       data, followed by the real rollup recompute of each key, so every expected value is hand-computable.
 * </ul>
 */
@Import(MetricsApiSupport.ReadinessOverrides.class)
abstract class MetricsApiSupport extends SamplesAndResultsApiSupport {

    static final ZoneId GUYANA = ZoneId.of("America/Guyana");

    static final String METRICS = "/api/v1/metrics/";

    /** Weeks handed out so far by {@link #nextWindow(int)}, from {@link #FIRST_WINDOW_WEEK}. */
    private static final java.util.concurrent.atomic.AtomicLong NEXT_WINDOW_WEEK =
            new java.util.concurrent.atomic.AtomicLong();

    private static final AtomicInteger NEXT_ACCESSION = new AtomicInteger();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String PATIENT_CODE_ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";
    private static final String ACCESSION_DAY = "%06d".formatted(RANDOM.nextInt(1_000_000));

    /**
     * Replaces the rollup readiness with a switchable one that delegates to the real one. The QC readiness switch is the
     * shared context's {@link QcReadinessSwitch}.
     */
    @TestConfiguration(proxyBeanMethods = false)
    static class ReadinessOverrides {

        @Bean
        @Primary
        ControllableRollupReadiness controllableRollupReadiness(@Qualifier("rollupBuilds") RollupReadiness real) {
            return new ControllableRollupReadiness(real);
        }
    }

    /** {@code RollupReadiness} that reports "not ready" while forced, the real state otherwise. */
    static final class ControllableRollupReadiness implements RollupReadiness {

        private final RollupReadiness real;
        private volatile boolean building;

        ControllableRollupReadiness(RollupReadiness real) {
            this.real = real;
        }

        @Override
        public boolean isReady() {
            return !building && real.isReady();
        }

        void forceBuilding(boolean building) {
            this.building = building;
        }
    }

    @MockitoSpyBean
    protected QcMetricsJdbc qcMetricsJdbc;

    /** Spy on the AMR metric SQL (S3b.7), to prove a refused caller reaches no AMR query (reset after each test). */
    @MockitoSpyBean
    protected AmrMetricsJdbc amrMetricsJdbc;

    /**
     * Spy on the facility list (S3b.9a review), to prove a refused caller reaches no facility lookup, so facility codes
     * cannot be probed (reset after each test).
     */
    @MockitoSpyBean
    protected Facilities facilities;

    /** Spy on the department list (S2.10a review): the real one unless a test says otherwise (reset after each test). */
    @MockitoSpyBean
    protected DepartmentDirectory departmentDirectory;

    /** Spy on the dashboard configuration (S2.10a review): the real one unless a test says otherwise. */
    @MockitoSpyBean
    protected DepartmentDashboards departmentDashboards;

    @Autowired
    protected QcReadinessSwitch.Switch qcReadiness;

    @Autowired
    protected ControllableRollupReadiness rollupReadiness;

    @Autowired
    protected RollupService rollups;

    @Autowired
    protected QcEvaluationService qcService;

    @Autowired
    protected MetricCache cache;

    @Autowired
    private PlatformTransactionManager cleanUpTransactions;

    /** The shared reference rows as the running class found them ({@link #recordSharedReferenceRows}). */
    private static SharedReferenceRows.Snapshot referenceRowsBefore;

    /**
     * Records the reference rows every class sharing this database must leave as it found them (S3.6 polish; review of
     * the S3.7 early case, finding 2): see {@link SharedReferenceRows}.
     */
    @BeforeAll
    static void recordSharedReferenceRows(@Autowired JdbcClient jdbc) {
        referenceRowsBefore = SharedReferenceRows.take(jdbc);
    }

    /** Fails the class, naming it and the table, if it changed a reference row that existed before it. */
    @AfterAll
    static void sharedReferenceRowsAreUnchanged(@Autowired JdbcClient jdbc, TestInfo testInfo) {
        SharedReferenceRows.Snapshot before = referenceRowsBefore;
        referenceRowsBefore = null;
        if (before == null) {
            return; // the class failed before it started (its own failure is reported)
        }
        String testClass = testInfo.getTestClass().map(Class::getSimpleName).orElse("A test class");
        SharedReferenceRows.assertUnchanged(testClass, before, SharedReferenceRows.fingerprints(jdbc, before));
    }

    @AfterEach
    void resetReadiness() {
        qcReadiness.release();
        rollupReadiness.forceBuilding(false);
    }

    /** A test body that may throw anything a test method may. */
    @FunctionalInterface
    protected interface TestBody {
        void run() throws Exception;
    }

    /**
     * Runs {@code body}, then {@code cleanUp} whatever the outcome, in one transaction of its own: the clean-up
     * removes all of its rows or, if any statement fails, none of them (S3.6, review of the S3.7 early case, finding
     * 1). The first failure is the one reported: when the body fails, a clean-up failure is attached to it as
     * suppressed, so it never masks the test's own failure; when only the clean-up fails, that failure is reported.
     */
    protected void runThenCleanUp(TestBody body, Runnable cleanUp) throws Exception {
        Throwable first = null;
        try {
            body.run();
        } catch (Throwable failure) {
            first = failure;
            throw failure;
        } finally {
            try {
                new TransactionTemplate(cleanUpTransactions).executeWithoutResult(status -> cleanUp.run());
            } catch (RuntimeException | Error cleanUpFailure) {
                if (first == null) {
                    throw cleanUpFailure;
                }
                first.addSuppressed(cleanUpFailure);
            }
        }
    }

    /** First Monday of the window range: each window reserves its weeks and the same number of weeks before it. */
    static final LocalDate FIRST_WINDOW_WEEK = LocalDate.of(2001, 1, 1);

    /** Weeks of a default window (and of its free previous period): every caller's days fit in it. */
    static final int DEFAULT_WINDOW_WEEKS = 5;

    /** A window (with its previous period) must end at least this long before today, far from today-relative data. */
    static final int DAYS_CLEAR_OF_TODAY = 366;

    /**
     * The first day (a Monday) of a window of {@value #DEFAULT_WINDOW_WEEKS} weeks that no other test uses; the
     * {@value #DEFAULT_WINDOW_WEEKS} weeks before it are free too (previous periods, lots in use from 30 days before).
     *
     * @throws IllegalStateException if the windows would come within {@value #DAYS_CLEAR_OF_TODAY} days of today
     */
    static LocalDate nextWindow() {
        return nextWindow(DEFAULT_WINDOW_WEEKS);
    }

    /**
     * As {@link #nextWindow()}, for a caller that needs a longer window: {@code weeks} weeks from the returned Monday,
     * and the {@code weeks} weeks before it, are used by no other test. Windows are handed out in order from
     * {@link #FIRST_WINDOW_WEEK}, so the dates are the same in every run with the same test order, and every window
     * stays at least {@value #DAYS_CLEAR_OF_TODAY} days before today (else the call fails with a clear message instead
     * of a window that today-relative fixtures could reach).
     */
    static LocalDate nextWindow(int weeks) {
        if (weeks < 1) {
            throw new IllegalArgumentException("weeks must be at least 1");
        }
        LocalDate limit = LocalDate.now(GUYANA).minusDays(DAYS_CLEAR_OF_TODAY);
        while (true) {
            long reserved = NEXT_WINDOW_WEEK.get();
            LocalDate first = FIRST_WINDOW_WEEK.plusWeeks(reserved + weeks);
            LocalDate end = first.plusWeeks(weeks);
            if (end.isAfter(limit)) {
                // Nothing is reserved, so the windows handed out to other tests stay as they are.
                throw new IllegalStateException("The metric test windows ran out: a window ending on " + end
                        + " would come within " + DAYS_CLEAR_OF_TODAY + " days of today, where today-relative"
                        + " fixtures live. Use shorter windows (nextWindow()) where a test needs only a few days.");
            }
            if (NEXT_WINDOW_WEEK.compareAndSet(reserved, reserved + 2L * weeks)) {
                return first;
            }
        }
    }

    /** {@code hour}:00 on {@code day} in Guyana. */
    static Instant at(LocalDate day, int hour) {
        return day.atTime(hour, 0).atZone(GUYANA).toInstant();
    }

    // ---- results ----

    /** What a fixture result was stored with, including its identifiers (to prove they never leave the API). */
    record StoredResult(UUID resultId, UUID sampleId, String patientCode, String accessionNo) {}

    /** A result to store. */
    record NewResult(
            UUID department,
            String test,
            Instant receivedAt,
            Instant releasedAt,
            String interpretation,
            BigDecimal value,
            List<String> flags,
            int region) {

        static NewResult qualitative(
                UUID department, String test, Instant receivedAt, String interpretation, int region) {
            return new NewResult(
                    department,
                    test,
                    receivedAt,
                    receivedAt.plusSeconds(3600),
                    interpretation,
                    null,
                    List.of(),
                    region);
        }

        static NewResult numeric(
                UUID department, String test, Instant receivedAt, Instant releasedAt, String value, String... flags) {
            return new NewResult(
                    department, test, receivedAt, releasedAt, null, new BigDecimal(value), List.of(flags), 4);
        }
    }

    /** Stores the results (sample, coded patient, result) with plain SQL and recomputes every rollup key touched. */
    protected List<StoredResult> store(NewResult... results) {
        return store(true, results);
    }

    /**
     * Stores the results with plain SQL; recomputes the rollup keys only if {@code recompute} (without it, the raw rows
     * change while the rollups and their versions do not, as between a save and its listener).
     */
    protected List<StoredResult> store(boolean recompute, NewResult... results) {
        List<StoredResult> stored = new ArrayList<>();
        Map<String, Runnable> keys = new LinkedHashMap<>();
        UUID enteredBy = userId(ADMIN);
        for (NewResult result : results) {
            UUID test = testId(result.department(), result.test());
            UUID schema = jdbc.sql("SELECT current_form_schema_id FROM test_definition WHERE id = :id")
                    .param("id", test)
                    .query(UUID.class)
                    .single();
            String patientCode = patientCode();
            String accession = accessionNo();
            UUID patient = UUID.randomUUID();
            jdbc.sql("""
                            INSERT INTO patient (id, patient_code, sex, age_band, region, created_at)
                            VALUES (:id, :code, 'F', '25-34', :region, now())
                            """)
                    .param("id", patient)
                    .param("code", patientCode)
                    .param("region", result.region())
                    .update();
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
                    .param("releasedAt", result.releasedAt() == null ? null : utc(result.releasedAt()))
                    .update();
            stored.add(new StoredResult(id, sample, patientCode, accession));
            LocalDate day = LocalDate.ofInstant(result.receivedAt(), GUYANA);
            keys.put(
                    result.department() + "/" + test + "/" + day,
                    () -> rollups.recompute(result.department(), test, day));
        }
        if (recompute) {
            AccessContextHolder.runInSystemScope(
                    "metrics-test", () -> keys.values().forEach(Runnable::run));
        }
        return stored;
    }

    protected UUID testId(UUID department, String code) {
        return jdbc.sql("SELECT id FROM test_definition WHERE department_id = :department AND code = :code")
                .param("department", department)
                .param("code", code)
                .query(UUID.class)
                .single();
    }

    // ---- QC ----

    /** A fresh numeric test of the department, with a code no other test uses; returns its code. */
    protected String newNumericTest(UUID department) {
        String code = "qcm" + Long.toString(System.nanoTime(), 36);
        new gy.gov.moh.nphrl.labplatform.SqlFixtures(jdbc).numericTest(department, code, "mmol/L");
        return code;
    }

    /**
     * A fresh numeric test of the department with a current form version, so results can be stored for it; returns
     * its code. Metrics of this test see only the rows a test stores for it, whatever the period.
     */
    protected String newResultTest(UUID department) {
        String code = "mtr" + Long.toString(System.nanoTime(), 36);
        gy.gov.moh.nphrl.labplatform.SqlFixtures fixtures = new gy.gov.moh.nphrl.labplatform.SqlFixtures(jdbc);
        UUID test = fixtures.numericTest(department, code, "mmol/L");
        UUID form = fixtures.formSchema(department, test, 1);
        jdbc.sql("UPDATE test_definition SET current_form_schema_id = :form WHERE id = :test")
                .param("form", form)
                .param("test", test)
                .update();
        return code;
    }

    /** A numeric control lot of the test at {@code level} with the given targets, valid from {@code validFrom}. */
    protected UUID numericLot(
            UUID department, String test, int level, String lotNo, String mean, String sd, Instant validFrom) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, level, lot_no,
                                            target_mean, target_sd, valid_from)
                        VALUES (:id, :department, :test, 'NUMERIC', :level, :lotNo, :mean, :sd, :validFrom)
                        """)
                .param("id", id)
                .param("department", department)
                .param("test", testId(department, test))
                .param("level", level)
                .param("lotNo", lotNo)
                .param("mean", new BigDecimal(mean))
                .param("sd", new BigDecimal(sd))
                .param("validFrom", utc(validFrom))
                .update();
        return id;
    }

    /** Creates and evaluates a run through the QC service as {@code username}. */
    protected QcWriteResult run(String username, UUID department, String test, Instant runAt, NewReading... readings) {
        return as(
                username,
                () -> qcService.createRun(new NewRun(department, testId(department, test), runAt, List.of(readings))));
    }

    /**
     * Closes a run's open review through the QC service as {@code username} (the corrective-action path; since S2.6b
     * it records a corrective action, which closes the review).
     */
    protected QcRunChange closeReview(String username, UUID run) {
        return as(
                username,
                () -> qcService
                        .recordCorrectiveAction(run, "Recalibrated and re-ran the controls (test only).")
                        .change());
    }

    /** Re-evaluates a test's complete QC history through the QC service as {@code username}. */
    protected void reevaluate(String username, UUID department, String test) {
        as(username, () -> qcService.reevaluate(department, testId(department, test)));
    }

    /**
     * A per-department test role {@code code} holding exactly {@code permissions} (created once per database; the code
     * must be new or already hold the same permissions), for grant combinations no seeded role has.
     */
    protected String testRole(String code, String... permissions) {
        jdbc.sql("""
                        INSERT INTO role (id, code, name, all_departments)
                        VALUES (:id, :code, 'Test role (test only)', false)
                        ON CONFLICT (code) DO NOTHING
                        """).param("id", UUID.randomUUID()).param("code", code).update();
        for (String permission : permissions) {
            jdbc.sql("""
                            INSERT INTO role_permission (role_id, permission_id)
                            SELECT r.id, p.id FROM role r, permission p WHERE r.code = :role AND p.code = :permission
                            ON CONFLICT DO NOTHING
                            """).param("role", code).param("permission", permission).update();
        }
        return code;
    }

    protected <T> T as(String username, Supplier<T> work) {
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(accessContextOf(username))) {
            return work.get();
        }
    }

    static NewReading reading(UUID lot, String value, Instant measuredAt) {
        return NewReading.numeric(lot, new BigDecimal(value), measuredAt);
    }

    // ---- requests ----

    /** {@code GET /api/v1/metrics/<metric>?<query>} as {@code username}. */
    protected MvcResult metric(String username, String metric, String query) throws Exception {
        return getAs(username, METRICS + metric + "?" + query);
    }

    /** A metric that must answer 200; its body. */
    protected JsonNode metricOk(String username, String metric, String query) throws Exception {
        MvcResult result = metric(username, metric, query);
        assertThat(result.getResponse().getStatus())
                .as("%s %s: %s", metric, query, result.getResponse().getContentAsString())
                .isEqualTo(200);
        return json(result);
    }

    /** {@code GET /api/v1/departments/<code>/dashboard?<query>} as {@code username}. */
    protected MvcResult dashboard(String username, String department, String query) throws Exception {
        return getAs(username, "/api/v1/departments/" + department + "/dashboard?" + query);
    }

    protected JsonNode dashboardOk(String username, String department, String query) throws Exception {
        MvcResult result = dashboard(username, department, query);
        assertThat(result.getResponse().getStatus())
                .as(
                        "dashboard %s %s: %s",
                        department, query, result.getResponse().getContentAsString())
                .isEqualTo(200);
        return json(result);
    }

    /** {@code from=<first>&to=<last>} for the custom period of {@code days} days from {@code first}. */
    static String period(LocalDate first, int days) {
        return "from=" + first + "&to=" + first.plusDays(days - 1L);
    }

    /** The dashboard entry (KPI or chart) for {@code metric} (and test), in the order given. */
    static JsonNode entry(JsonNode entries, String metric, String test) {
        for (JsonNode entry : entries) {
            boolean testMatches = test == null
                    ? entry.get("test").isNull()
                    : test.equals(entry.get("test").asString());
            if (entry.get("metric").asString().equals(metric) && testMatches) {
                return entry;
            }
        }
        throw new AssertionError("no dashboard entry " + metric + " " + test);
    }

    /** A new accession number in the {@code NPHRL-YYMMDD-NNNN} format, unique within the test run. */
    static String accessionNo() {
        return "NPHRL-%s-%04d".formatted(ACCESSION_DAY, NEXT_ACCESSION.incrementAndGet());
    }

    /** A random coded patient ({@code P-} and six characters of the synthetic alphabet). */
    static String patientCode() {
        StringBuilder code = new StringBuilder("P-");
        for (int i = 0; i < 6; i++) {
            code.append(PATIENT_CODE_ALPHABET.charAt(RANDOM.nextInt(PATIENT_CODE_ALPHABET.length())));
        }
        return code.toString();
    }

    private static java.time.OffsetDateTime utc(Instant instant) {
        return gy.gov.moh.nphrl.labplatform.SqlFixtures.utc(instant);
    }
}
