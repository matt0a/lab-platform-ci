package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.alerts.internal.AlertEmailProbe;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.internal.AccessContextBuilder;
import gy.gov.moh.nphrl.labplatform.identity.internal.IdentityLookup;
import gy.gov.moh.nphrl.labplatform.identity.internal.NoServletSessionExtension;
import gy.gov.moh.nphrl.labplatform.identity.internal.NoServletSessionMockMvc;
import gy.gov.moh.nphrl.labplatform.jobs.internal.JobsTestClock;
import gy.gov.moh.nphrl.labplatform.qc.QcRunRejectRulesAdded;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcBackfillHookProbe;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcReadinessSwitch;
import gy.gov.moh.nphrl.labplatform.results.ResistancePhenotypesRecorded;
import gy.gov.moh.nphrl.labplatform.shared.KeysetCursor;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Shared fixture for department isolation tests (plan §2.6 item 6), extended by {@code AccessScopingIT} and
 * {@code AccessContextFilterIT} (S1.6) and by the endpoint isolation tests of S1.7/S1.8.
 *
 * <ul>
 *   <li>The whole application in the {@code ci} profile on PostgreSQL 17: the two seeded departments (Haem/Chem,
 *       Serology) and the six role logins created by the dev user seeder ({@link #ADMIN} ... {@link
 *       #SEROLOGY_ENTRY}), with fake test-only secrets. All subclasses share one Spring context and database.
 *   <li>{@link #tokenFor(String)}: a real access token from {@code POST /api/v1/auth/login} (cached per user; tokens
 *       live 8 h).
 *   <li>{@link #departmentRows(UUID)}: one complete, freshly inserted set of department-owned rows (test, form
 *       schema, patient, sample, result, result component, result isolate, QC lot, run and reading) with unique synthetic codes,
 *       written by plain SQL so it bypasses every scope. Rows accumulate across tests: assert on the ids of the
 *       rows a test created, never on totals.
 *   <li>{@link #accessContextOf(String)}: the {@code AccessContext} a seeded user gets from the database grants,
 *       for service-level tests.
 *   <li>Test-only beans from {@link ScopingTestConfiguration} (a scoped service and a scoped endpoint), the
 *       create hook of {@link CreateHooks} (S1.8b failure injection and concurrency) and the QC readiness switch of
 *       {@link QcReadinessSwitch} (S2.6a; the real backfill state unless a test forces another) and the backfill hook
 *       of {@link QcBackfillHookProbe} (S2.6b review; does nothing unless armed), and the alert email recorder of
 *       {@link AlertEmailProbe} (S3.3; passes every email to the real logging sender unless a failure is armed), and
 *       the fixed queue clock of {@link JobsTestClock} (M2.8; {@link #jobsClock}).
 * </ul>
 *
 * <p><b>Before each test</b> (main-application plan M2.8), in this order:
 *
 * <ol>
 *   <li><b>Producer quiescence.</b> A wait of at most {@link #QUIESCENCE_BOUND} until no event publication of the two
 *       alert listeners ({@link #QC_ALERT_LISTENER_ID}, {@link #CRE_ALERT_LISTENER_ID}) is {@code PUBLISHED},
 *       {@code PROCESSING} or {@code RESUBMITTED} (V1's in-flight statuses; {@code COMPLETED} and {@code FAILED} are
 *       settled). On time-out the test fails, naming the listener and the status only. So no delivery of an earlier
 *       test is still running, and none can add a job after the reset below. Every publication found in flight is
 *       recorded in a report file in both modes; with the system property
 *       {@value #QUIESCENCE_MODE_PROPERTY}{@code =report} the wait never fails (see {@link #QUIESCENCE_REPORT_ONLY}).
 *   <li><b>Queue reset.</b> Every row of {@code job} is deleted by plain SQL, as {@link #departmentRows} writes its
 *       fixtures: queued, running, failed and done rows, and every pending retry. No alert test deletes a job row
 *       itself, so completed rows stay through a test's baselines and replays. The queue's own tests
 *       ({@code JdbcJobQueueIT}, {@code JobLeaseIT}) still remove their own kind's rows after each test and in one
 *       {@code finally}; this reset makes that redundant, and the plan leaves those tests unchanged in M2.8. This
 *       context switches the purge off ({@code labplatform.jobs.purge-cron=-}, allowed in exactly {@code ci}), and so
 *       does every context of the {@code test} profile, through {@code application-test.yaml}. The other {@code ci}
 *       contexts ({@code ForbiddenProblemDetailsIT}, {@code SeededUsersIntegrationTest}'s, the seed tests) and the real
 *       starts of other test classes keep the default schedule, 03:30 Guyana time. That is harmless: the only
 *       producers are the alert handlers (from M2.10), seeded data raises no alert (S3b.8, checked by
 *       {@code AlertEmailEnqueueIT}), and those contexts and starts run with the worker off, so their queues hold
 *       only the rows a test plants and removes itself ({@code ActuatorHealthSignedInIT}'s failed job, one hour old)
 *       and the queued jobs of an alert a test raises there, and the purge deletes only {@code DONE} rows older than 7
 *       days and {@code FAILED} rows older than 30. The reset comes after the wait,
 *       never before it: a delivery still running at the start could otherwise add a job after the reset
 *       ({@code QueueIsolationIT}, methods 3 and 4, prove the order).
 *   <li><b>Queue clock reset</b> to {@link JobsTestClock#FIXED}.
 *   <li>The authorisation caches (grants and the department catalog) are cleared, so grants and departments are always
 *       read from the database.
 * </ol>
 *
 * <p>Every test therefore starts with no alert delivery in flight, an empty queue and the queue clock at its fixed
 * instant. This holds also for a subclass whose context adds its own beans and so gets its own context and database
 * (for example {@code PdfSummaryIT}): the rules belong to this base class, not to the shared context.
 */
@SpringBootTest(
        properties = {
            "labplatform.security.jwt-secret=" + DepartmentIsolationIT.JWT_SECRET,
            "labplatform.seed.user-password=" + DepartmentIsolationIT.SEED_PASSWORD,
            // Tests run the registry recovery themselves (RollupRecoveryIT).
            "labplatform.events.recovery-cron=-",
            // No background worker: tests drain the queue themselves (plan M2.7, Amendment 9).
            "labplatform.jobs.worker.enabled=false",
            // No daily purge in the middle of a test (a run may cross 03:30 Guyana time).
            "labplatform.jobs.purge-cron=-",
            // No daily retention run in the middle of a test either (plan M4.16a; 03:45 Guyana time).
            "labplatform.retention.cron=-"
        })
@ActiveProfiles("ci")
// Unit M3-U5c (register item 189 (x)): a failing case prints no request, whose headers would show the session cookie
// and
// the CSRF token.
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import({
    NoServletSessionMockMvc.class,
    TestcontainersConfiguration.class,
    ScopingTestConfiguration.class,
    CreateHooks.class,
    QcReadinessSwitch.class,
    QcBackfillHookProbe.class,
    AlertEmailProbe.class,
    JobsTestClock.class
})
// Main-application plan M3.11: no servlet session in any run of this class.
@ExtendWith(NoServletSessionExtension.class)
public abstract class DepartmentIsolationIT {

    /** Fake, test-only signing key (not a placeholder, long enough for HS256). */
    static final String JWT_SECRET = "fake-test-only-isolation-jwt-secret-0000000000000000";

    /** Fake, test-only seed password. */
    protected static final String SEED_PASSWORD = "fake-test-only-isolation-seed-password";

    public static final UUID HAEM_CHEM = SeededDepartments.HAEM_CHEM_ID;
    public static final UUID SEROLOGY = SeededDepartments.SEROLOGY_ID;

    public static final String ADMIN = "admin";
    public static final String DIRECTOR = "director";
    public static final String HAEM_CHEM_HEAD = "haemchem.head";
    public static final String HAEM_CHEM_ENTRY = "haemchem.entry";
    public static final String SEROLOGY_HEAD = "serology.head";
    public static final String SEROLOGY_ENTRY = "serology.entry";

    public static final List<String> SEEDED_USERS =
            List.of(ADMIN, DIRECTOR, HAEM_CHEM_HEAD, HAEM_CHEM_ENTRY, SEROLOGY_HEAD, SEROLOGY_ENTRY);

    private static final Map<String, String> TOKENS = new ConcurrentHashMap<>();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String PATIENT_CODE_ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected JsonMapper jsonMapper;

    @Autowired
    protected JdbcClient jdbc;

    @Autowired
    protected IdentityLookup identityLookup;

    @Autowired
    protected AccessContextBuilder accessContexts;

    /** The queue's clock in this context ({@link JobsTestClock}): at {@link JobsTestClock#FIXED} when a test starts. */
    @Autowired
    protected JobsTestClock.FixedJobsClock jobsClock;

    // ---- producer quiescence (plan M2.8) ----

    private static final String ALERTS_INTERNAL = "gy.gov.moh.nphrl.labplatform.alerts.internal.";

    /**
     * {@code event_publication.listener_id} of {@code alerts.internal.QcAlertListener} (Spring's default listener id:
     * class, method and parameter type). The listener class is package-private, so its name is written out here;
     * {@code QueueIsolationIT} checks it against the class and against a real publication.
     */
    public static final String QC_ALERT_LISTENER_ID =
            ALERTS_INTERNAL + "QcAlertListener.on(" + QcRunRejectRulesAdded.class.getName() + ")";

    /** {@code event_publication.listener_id} of {@code alerts.internal.CreAlertListener}, written out as the QC one. */
    public static final String CRE_ALERT_LISTENER_ID =
            ALERTS_INTERNAL + "CreAlertListener.on(" + ResistancePhenotypesRecorded.class.getName() + ")";

    /** The longest the wait before each test lasts. */
    protected static final Duration QUIESCENCE_BOUND = Duration.ofSeconds(10);

    /** The system property that selects the wait's mode: {@code strict} (the default) or {@code report}. */
    public static final String QUIESCENCE_MODE_PROPERTY = "quiescence.mode";

    /** The report's file, relative to the test JVM's working directory ({@code backend/}); emptied once per JVM. */
    static final String QUIESCENCE_REPORT_FILE_PROPERTY = "quiescence.report-file";

    static final String QUIESCENCE_REPORT_FILE_DEFAULT = "target/quiescence-report.txt";

    /**
     * The quiescence report and the report-only mode (plan M2.8, "First task in the step"). In both modes the wait
     * records, in {@value #QUIESCENCE_REPORT_FILE_DEFAULT} (or the file named by {@value #QUIESCENCE_REPORT_FILE_PROPERTY})
     * and on standard output with the prefix {@code [quiescence-report]}: a first line with the mode (written by the
     * first test of the JVM, which empties the file), and every alert-listener publication already in flight when a test
     * starts (with the test and the test before it). So one green strict run both lists what tests leave in flight and
     * passes the gate. The strict mode (the default) then fails a test on the time-out, recorded too; with
     * {@code -Dquiescence.mode=report} the wait never fails and records the time-outs instead (for a later diagnosis).
     * Lines name tests, listeners and statuses only. Any other value than {@code strict} or {@code report} stops the
     * run, so a mistyped switch never passes for the strict mode.
     */
    protected static final boolean QUIESCENCE_REPORT_ONLY = quiescenceReportOnly();

    private static final String IN_FLIGHT_STATUSES = "'PUBLISHED', 'PROCESSING', 'RESUBMITTED'";

    /** The test that ran before the current one in this JVM (for the report only). */
    private static volatile String previousTest = "(none: the first test of this JVM)";

    /** Whether the report has been emptied and given its first line in this JVM. */
    private static volatile boolean reportStarted;

    /** Whether an alert delivery was in flight when this test's wait started (read by {@code QueueIsolationIT}). */
    private boolean alertDeliveryInFlightAtStart;

    @BeforeEach
    void startEachTestClean(TestInfo test) {
        // 1. No alert delivery of an earlier test is still running (it could enqueue a job after the reset).
        awaitAlertDeliveriesBeforeTheTest(nameOf(test));
        // 2. An empty queue, by plain SQL (bypassing every scope, as the fixtures are written).
        jdbc.sql("DELETE FROM job").update();
        // 3. The queue clock at its fixed instant.
        jobsClock.reset();
        // 4. Grants and departments read from the database.
        identityLookup.evictAll();
        accessContexts.evictDepartments();
    }

    /**
     * The wait, in both modes recorded in the report: the report is started (truncated, with a first line naming the
     * mode) by the first test of the JVM, and every alert publication found in flight at a test's start is written to it
     * with the test's name and the test before it. In strict mode the wait then fails on its time-out (also recorded);
     * in report-only mode the time-out is recorded and the test goes on.
     */
    private void awaitAlertDeliveriesBeforeTheTest(String testName) {
        startReportOnce(testName);
        List<String> atStart = alertDeliveriesInFlight();
        alertDeliveryInFlightAtStart = !atStart.isEmpty();
        String before = previousTest;
        previousTest = testName;
        if (!atStart.isEmpty()) {
            reportQuiescence(
                    "in flight at the start of " + testName + ", left by " + before + " or earlier: " + atStart);
        }
        try {
            awaitAlertDeliveriesSettled(QUIESCENCE_BOUND);
        } catch (AssertionError timedOut) {
            if (!QUIESCENCE_REPORT_ONLY) {
                reportQuiescence("time-out, the test fails: " + testName + ": " + timedOut.getMessage());
                throw timedOut;
            }
            reportQuiescence("strict mode would fail " + testName + ": " + timedOut.getMessage());
        }
    }

    /**
     * Once per JVM, at the first test that extends this class: empties the report file and writes its first line (the
     * mode, when the run started, the JVM's process id and the first test), so no line of an earlier run can be read as
     * this run's. Failsafe runs every {@code *IT} in one forked JVM here (no {@code forkCount} is set in
     * {@code pom.xml}: one fork, reused), and every subclass of this class is an {@code *IT}, so this happens once per
     * run. With several forks each would empty the file; the process id on the first line shows whose lines it holds.
     */
    private static synchronized void startReportOnce(String firstTest) {
        if (reportStarted) {
            return;
        }
        reportStarted = true;
        writeReport(
                "mode " + (QUIESCENCE_REPORT_ONLY ? "report" : "strict") + "; run started " + Instant.now() + "; JVM "
                        + ProcessHandle.current().pid() + "; first test: " + firstTest,
                StandardOpenOption.TRUNCATE_EXISTING);
    }

    /**
     * Waits at most {@code bound} until no publication of the two alert listeners is {@code PUBLISHED},
     * {@code PROCESSING} or {@code RESUBMITTED}.
     *
     * @throws AssertionError on time-out, naming each listener (by its simple class name) and status still in flight;
     *     never an event, a run, a result or a department
     */
    protected void awaitAlertDeliveriesSettled(Duration bound) {
        long deadline = System.nanoTime() + bound.toNanos();
        List<String> inFlight = alertDeliveriesInFlight();
        while (!inFlight.isEmpty()) {
            if (System.nanoTime() - deadline >= 0) {
                throw new AssertionError("Alert deliveries still in flight after " + bound.toSeconds()
                        + " s before the test: " + String.join(", ", inFlight));
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting for alert deliveries to settle");
            }
            inFlight = alertDeliveriesInFlight();
        }
    }

    /** Whether an alert delivery of an earlier test was still in flight when this test's wait began. */
    protected boolean alertDeliveryWasInFlightAtStart() {
        return alertDeliveryInFlightAtStart;
    }

    /** {@code "<listener simple name> <status>"} for each alert listener and in-flight status present, sorted. */
    private List<String> alertDeliveriesInFlight() {
        return jdbc.sql("SELECT DISTINCT listener_id, status FROM event_publication"
                        + " WHERE listener_id IN (:qc, :cre) AND status IN (" + IN_FLIGHT_STATUSES + ")"
                        + " ORDER BY listener_id, status")
                .param("qc", QC_ALERT_LISTENER_ID)
                .param("cre", CRE_ALERT_LISTENER_ID)
                .query((rows, n) -> listenerName(rows.getString("listener_id")) + " " + rows.getString("status"))
                .list();
    }

    private static String listenerName(String listenerId) {
        return listenerId.equals(QC_ALERT_LISTENER_ID) ? "QcAlertListener" : "CreAlertListener";
    }

    private static String nameOf(TestInfo test) {
        String type = test.getTestClass().map(Class::getName).orElse("?");
        String method = test.getTestMethod().map(Method::getName).orElse(test.getDisplayName());
        return type + "#" + method;
    }

    private static boolean quiescenceReportOnly() {
        String mode = System.getProperty(QUIESCENCE_MODE_PROPERTY, "strict");
        return switch (mode) {
            case "strict" -> false;
            case "report" -> true;
            default ->
                throw new IllegalStateException(QUIESCENCE_MODE_PROPERTY + " must be strict or report, not " + mode);
        };
    }

    /** Appends one line to the report (and to standard output); lines hold test, listener and status names only. */
    private static void reportQuiescence(String line) {
        writeReport(line, StandardOpenOption.APPEND);
    }

    private static synchronized void writeReport(String line, StandardOpenOption mode) {
        System.out.println("[quiescence-report] " + line);
        Path file = Path.of(System.getProperty(QUIESCENCE_REPORT_FILE_PROPERTY, QUIESCENCE_REPORT_FILE_DEFAULT));
        try {
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(
                    file,
                    line + System.lineSeparator(),
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                    mode);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /**
     * A real access token of {@code username}: logs in with the seed password once per user and database (the
     * cache key includes the user id, so a subclass with its own context and database gets its own tokens).
     */
    protected String tokenFor(String username) throws Exception {
        String key = username + "/" + userId(username);
        String cached = TOKENS.get(key);
        if (cached != null) {
            return cached;
        }
        String token = login(username, SEED_PASSWORD);
        TOKENS.put(key, token);
        return token;
    }

    /** Logs in and returns the access token (fails the test if the login is refused). */
    protected String login(String username, String password) throws Exception {
        String body = jsonMapper.writeValueAsString(Map.of("username", username, "password", password));
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn();
        if (result.getResponse().getStatus() != 200) {
            throw new IllegalStateException(
                    "login failed with " + result.getResponse().getStatus());
        }
        return json(result).get("accessToken").asString();
    }

    /** {@code GET path} with the user's bearer token. */
    protected MvcResult getAs(String username, String path) throws Exception {
        return getWithToken(tokenFor(username), path);
    }

    protected MvcResult getWithToken(String token, String path) throws Exception {
        return mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andReturn();
    }

    protected JsonNode json(MvcResult result) throws Exception {
        return jsonMapper.readTree(result.getResponse().getContentAsString());
    }

    /**
     * The refusal of the removed page-number parameter (main-application plan M1.19), the same contract on all four
     * keyset lists: {@code GET path} as {@code username} is answered 400 with Problem Details
     * ({@code application/problem+json}, the title and detail of {@link Problems#invalid}) holding exactly one field
     * error, on {@link OffsetPagingRejection#PARAMETER}, with {@link KeysetCursor#OFFSET_PAGE_REFUSED}; the answer never
     * repeats the identifier-shaped value {@link OffsetPagingRejection#IDENTIFIER_VALUE}. The path is never printed
     * (it may carry that value).
     *
     * @param path a list request whose only invalid parameter is the obsolete one
     */
    protected void assertOffsetPageRefused(String username, String path) throws Exception {
        MvcResult result = getAs(username, path);
        String body = result.getResponse().getContentAsString();
        assertThat(result.getResponse().getStatus()).as("the refusal's status").isEqualTo(400);
        assertThat(result.getResponse().getContentType())
                .as("the refusal's content type")
                .startsWith("application/problem+json");
        JsonNode problem = json(result);
        assertThat(problem.get("title").asString()).isEqualTo(Problems.INVALID_TITLE);
        assertThat(problem.get("detail").asString()).isEqualTo(Problems.INVALID_DETAIL);
        assertThat(problem.get("errors")).as("one field error").hasSize(1);
        assertThat(problem.at("/errors/0/field").asString()).isEqualTo(OffsetPagingRejection.PARAMETER);
        assertThat(problem.at("/errors/0/message").asString()).isEqualTo(KeysetCursor.OFFSET_PAGE_REFUSED);
        assertThat(body).as("the value sent is not repeated").doesNotContain(OffsetPagingRejection.IDENTIFIER_VALUE);
    }

    /** A list answer without the removed offset fields (M1.19): no page number, no number of pages. */
    protected static void assertNoOffsetFields(JsonNode page) {
        assertThat(page.has(OffsetPagingRejection.PAGE_FIELD))
                .as("no page number")
                .isFalse();
        assertThat(page.has(OffsetPagingRejection.TOTAL_PAGES_FIELD))
                .as("no number of pages")
                .isFalse();
    }

    /** The id of a user by login name. */
    protected UUID userId(String username) {
        return jdbc.sql("SELECT id FROM app_user WHERE username = :username")
                .param("username", username)
                .query(UUID.class)
                .single();
    }

    /**
     * The access context a user gets from the grants and departments in the database, built exactly as the HTTP
     * filter builds it ({@link AccessContextBuilder}).
     */
    protected AccessContext accessContextOf(String username) {
        return accessContexts.forUser(userId(username)).orElseThrow().access();
    }

    /** One complete set of department-owned rows, inserted with plain SQL (bypassing every scope). */
    protected DepartmentRows departmentRows(UUID departmentId) {
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        UUID enteredBy = userId(ADMIN);
        String suffix = Long.toHexString(RANDOM.nextLong() & Long.MAX_VALUE);
        Instant receivedAt = Instant.parse("2026-11-16T13:30:00Z").plusSeconds(RANDOM.nextInt(86_400));

        UUID test = fixtures.numericTest(departmentId, "iso" + suffix, "mmol/L");
        UUID formSchema = fixtures.formSchema(departmentId, test, 1);
        UUID patient = fixtures.patient(patientCode());
        UUID sample = fixtures.sample(departmentId, patient, accessionNo(), receivedAt);
        UUID result = fixtures.qualitativeResult(departmentId, sample, test, formSchema, receivedAt, enteredBy);
        UUID component = fixtures.resultComponent(departmentId, result, "part");
        UUID isolate = fixtures.resultIsolate(departmentId, result, 1);
        UUID lot = fixtures.numericQcLot(departmentId, test, "LOT-" + suffix, receivedAt.minusSeconds(86_400));
        UUID run = fixtures.qcRun(departmentId, test, receivedAt);
        UUID measurement = fixtures.numericQcMeasurement(departmentId, test, run, lot, 5.1, receivedAt, enteredBy);
        return new DepartmentRows(
                departmentId, test, formSchema, patient, sample, result, component, isolate, lot, run, measurement);
    }

    private static String patientCode() {
        StringBuilder code = new StringBuilder("P-");
        for (int i = 0; i < 6; i++) {
            code.append(PATIENT_CODE_ALPHABET.charAt(RANDOM.nextInt(PATIENT_CODE_ALPHABET.length())));
        }
        return code.toString();
    }

    private static String accessionNo() {
        return "NPHRL-%06d-%04d".formatted(RANDOM.nextInt(1_000_000), RANDOM.nextInt(10_000));
    }

    /**
     * Ids of one department's freshly inserted rows. The patient is not department-owned (shared by design).
     */
    public record DepartmentRows(
            UUID departmentId,
            UUID testDefinitionId,
            UUID formSchemaId,
            UUID patientId,
            UUID sampleId,
            UUID resultId,
            UUID resultComponentId,
            UUID resultIsolateId,
            UUID qcLotId,
            UUID qcRunId,
            UUID qcMeasurementId) {

        /** Entity name to the id of this set's row, for every department-owned entity. */
        public Map<String, UUID> departmentOwnedIds() {
            return Map.of(
                    "TestDefinition", testDefinitionId,
                    "FormSchema", formSchemaId,
                    "Sample", sampleId,
                    "Result", resultId,
                    "ResultComponent", resultComponentId,
                    "ResultIsolate", resultIsolateId,
                    "QcLot", qcLotId,
                    "QcRun", qcRunId,
                    "QcMeasurement", qcMeasurementId);
        }
    }
}
