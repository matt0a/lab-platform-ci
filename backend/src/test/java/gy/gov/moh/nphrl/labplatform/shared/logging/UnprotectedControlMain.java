package gy.gov.moh.nphrl.labplatform.shared.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import gy.gov.moh.nphrl.labplatform.DataPathSeams;
import gy.gov.moh.nphrl.labplatform.FailingDataSource;
import gy.gov.moh.nphrl.labplatform.FailingDataSource.Seam;
import gy.gov.moh.nphrl.labplatform.LabPlatformApplication;
import gy.gov.moh.nphrl.labplatform.ServletReporterSeams;
import gy.gov.moh.nphrl.labplatform.TransactionCompletionSeams;
import gy.gov.moh.nphrl.labplatform.TransactionSeams;
import gy.gov.moh.nphrl.labplatform.TransactionSeams.ControlledJpa;
import gy.gov.moh.nphrl.labplatform.TransactionSeams.ProbeService;
import gy.gov.moh.nphrl.labplatform.jobs.internal.ControlJobs;
import jakarta.persistence.EntityManagerFactory;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * The child JVM of {@link UnprotectedControlIT} (plan M2.6d1, the unprotected control; Amendment 13, correction 6).
 * Started with the test class path, {@code -Dlogging.config=classpath:logback-unprotected-control.xml} (no redacting
 * appender, no scrubbing encoder, no floor, no pins; the named loggers and the root at TRACE from the first line) and
 * the parent's throwaway database. It starts the application through its {@code main} with {@link FailingDataSource}
 * below the pool, the case-2 service of {@link TransactionSeams}, the endpoints of {@link ServletReporterSeams} (M2.6e2)
 * and the job handler of {@link ControlJobs} (M2.6e3), runs each control section in turn between printed
 * markers, prints the harness's counts for each, and exits. Every value is made up; the parent asserts each section
 * separately and never attaches this output whole to a report.
 *
 * <p>Each section opens with the harness event of rule (v), {@link FloorProbe#emit} with
 * {@link SyntheticMarkers#FLOOR_PROBE}, and then runs THE SAME SEAM as the protected case of the same name
 * ({@link TransactionSeams}), arming its own injection.
 *
 * <p>Arguments: everything goes to Spring Boot (the parent passes the profile, the database, a random port).
 */
public final class UnprotectedControlMain {

    static final String BEGIN = "UNPROTECTED-CONTROL-BEGIN ";
    static final String END = "UNPROTECTED-CONTROL-END ";
    static final String COUNT = "UNPROTECTED-CONTROL-COUNT ";
    static final String DONE = "UNPROTECTED-CONTROL-DONE";

    /**
     * Section 0 (Amendment 22, unit M2-U2c): written before the application starts ({@link UnprotectedFirstLine}); not
     * one of {@link #SECTIONS}, and without the harness event: before the start, logback's default configuration
     * decides its DEBUG and FINE events, not the control's configuration.
     */
    static final String SECTION_0 = "section 0";

    static final String SECTION_1 = "section 1";
    static final String SECTION_2 = "section 2";
    static final String SECTION_3 = "section 3";
    static final String SECTION_3_REAL = "section 3-real";
    static final String SECTION_3A = "section 3a";

    // ---- M2.6d2's sections ----

    static final String SECTION_4 = "section 4";
    static final String SECTION_5 = "section 5";
    static final String SECTION_5_REAL = "section 5-real";
    static final String SECTION_5E = "section 5e";
    static final String SECTION_5E_REAL = "section 5e-real";
    static final String SECTION_6 = "section 6";

    /** M2.6d1's sections, in order: 1, 2, 3, 3-real, 3a. */
    static final List<String> SECTIONS_M26D1 = List.of(SECTION_1, SECTION_2, SECTION_3, SECTION_3_REAL, SECTION_3A);

    /** M2.6d2's sections, in order: 4, 5, 5-real, 5e, 5e-real, 6. */
    static final List<String> SECTIONS_M26D2 =
            List.of(SECTION_4, SECTION_5, SECTION_5_REAL, SECTION_5E, SECTION_5E_REAL, SECTION_6);

    // ---- M2.6e1's sections ----

    static final String SECTION_7 = "section 7";
    static final String SECTION_8 = "section 8";
    static final String SECTION_9_HIBERNATE = "section 9-Hibernate";
    static final String SECTION_9 = "section 9";
    static final String SECTION_10A = "section 10a";
    static final String SECTION_10B = "section 10b";
    static final String SECTION_10C = "section 10c";
    static final String SECTION_10D = "section 10d";
    static final String SECTION_11 = "section 11";

    /** M2.6e1's sections, in order: 7, 8, 9-Hibernate, 9, 10a to 10d, 11. */
    static final List<String> SECTIONS_M26E1 = List.of(
            SECTION_7,
            SECTION_8,
            SECTION_9_HIBERNATE,
            SECTION_9,
            SECTION_10A,
            SECTION_10B,
            SECTION_10C,
            SECTION_10D,
            SECTION_11);

    // ---- M2.6e2's sections ----

    /** Section 12, run A: {@code DispatcherServlet}'s logger at DEBUG, TRACE off: {@code logResult}'s DEBUG route. */
    static final String SECTION_12_A = "section 12 run A";
    /** Section 12, run B: {@code DispatcherServlet}'s logger at TRACE: {@code logResult}'s TRACE route. */
    static final String SECTION_12_B = "section 12 run B";
    /** Section 12, run C: the error body, with {@code spring.web.error.include-message=always} (the child's start). */
    static final String SECTION_12_C = "section 12 run C";

    static final String SECTION_14 = "section 14";

    /** M2.6e2's sections, in order: 12 (runs A, B, C), 14. */
    static final List<String> SECTIONS_M26E2 = List.of(SECTION_12_A, SECTION_12_B, SECTION_12_C, SECTION_14);

    // ---- M2.6e3's section ----

    /** Section 13a: case 13a's seam, the job runner's handler transaction whose commit fails ({@link ControlJobs}). */
    static final String SECTION_13A = "section 13a";

    /** M2.6e3's sections: 13a. */
    static final List<String> SECTIONS_M26E3 = List.of(SECTION_13A);

    /** Section 12's response body, printed whole on a line of its own (made-up values only). */
    static final String BODY = "UNPROTECTED-CONTROL-BODY ";

    /** The child's token secret: a fixed fake of this test (M2.6e2: the sign-in of section 12). */
    static final String JWT_SECRET = "fake-test-only-unprotected-control-jwt-secret-00000000000000";

    /** The seeded role logins' password in the child: a fixed fake of this test, never read from a file. */
    static final String SEED_PASSWORD = "fake-test-only-unprotected-control-seed-password";

    /** The sections the control runs, in order: each step's, in the order of the steps. */
    static final List<String> SECTIONS = Stream.of(
                    SECTIONS_M26D1, SECTIONS_M26D2, SECTIONS_M26E1, SECTIONS_M26E2, SECTIONS_M26E3)
            .flatMap(List::stream)
            .toList();

    /**
     * The child halts itself after this long: just under {@link UnprotectedControlIT#TIMEOUT_SECONDS}, so that a slow
     * run ends with the child's own exit code ({@code 4}) rather than the parent's time-out.
     */
    static final long TIME_LIMIT_SECONDS = 290;

    private static final long TIME_LIMIT_MILLIS =
            Duration.ofSeconds(TIME_LIMIT_SECONDS).toMillis();
    private static final int EXIT_OK = 0;
    private static final int EXIT_EXCEPTION = 3;
    private static final int EXIT_TIME_LIMIT = 4;

    private final FailingDataSource.Control control;
    private final PlatformTransactionManager transactionManager;
    private final JdbcClient jdbc;
    private final ProbeService probeService;
    // M2.6e1
    private final EntityManagerFactory entityManagerFactory;
    // M2.6e2
    private final JsonMapper json;
    private final URI base;
    private final HttpClient http = ServletReporterSeams.client();
    // M2.6e3
    private final ApplicationContext context;

    private UnprotectedControlMain(ConfigurableApplicationContext context) {
        this.control = context.getBean(FailingDataSource.Control.class);
        this.transactionManager = context.getBean(PlatformTransactionManager.class);
        this.jdbc = context.getBean(JdbcClient.class);
        this.probeService = context.getBean(ProbeService.class);
        // M2.6e1
        this.entityManagerFactory = context.getBean(EntityManagerFactory.class);
        // M2.6e2
        this.json = context.getBean(JsonMapper.class);
        this.base = URI.create("http://127.0.0.1:"
                + ((WebServerApplicationContext) context).getWebServer().getPort());
        // M2.6e3
        this.context = context;
    }

    public static void main(String[] args) {
        // If the parent test JVM is killed, nobody destroys this child: it halts itself.
        Thread.ofPlatform().daemon().name("unprotected-control-time-limit").start(() -> {
            try {
                Thread.sleep(TIME_LIMIT_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            System.err.println("unprotected-control: time limit reached, halting");
            System.err.flush();
            Runtime.getRuntime().halt(EXIT_TIME_LIMIT);
        });
        int code;
        try {
            code = run(args);
        } catch (Throwable e) {
            e.printStackTrace();
            code = EXIT_EXCEPTION;
        }
        System.out.flush();
        System.err.flush();
        System.exit(code);
    }

    private static int run(String[] args) throws Exception {
        // Section 0: the first line of the child, before Spring Boot applies the control's configuration.
        System.out.println(BEGIN + SECTION_0);
        System.out.flush();
        UnprotectedFirstLine.write();
        System.out.println(END + SECTION_0);
        System.out.flush();
        SpringApplication.Running running = SpringApplication.from(LabPlatformApplication::main)
                .with(
                        FailingDataSource.Wiring.class,
                        TransactionSeams.Probes.class,
                        ServletReporterSeams.Endpoints.class,
                        // M2.6e3: the job handler of section 13a
                        ControlJobs.class)
                .run(args);
        try (ConfigurableApplicationContext context = running.getApplicationContext()) {
            UnprotectedControlMain control = new UnprotectedControlMain(context);
            try {
                TransactionSeams.createProbeTable(control.jdbc);
                control.section1();
                control.section2();
                control.section3();
                control.section3Real();
                control.section3a();
                // M2.6d2
                control.section4();
                control.section5();
                control.section5Real();
                control.section5e();
                control.section5eReal();
                control.section6();
                // M2.6e1
                control.section7();
                control.section8();
                control.section9Hibernate();
                control.section9();
                control.section10a();
                control.section10b();
                control.section10c();
                control.section10d();
                control.section11();
                // M2.6e2
                String token = ServletReporterSeams.signIn(control.http, control.base, control.json, SEED_PASSWORD);
                control.section12(SECTION_12_A, Level.DEBUG, token);
                control.section12(SECTION_12_B, Level.TRACE, token);
                control.section12(SECTION_12_C, null, token);
                control.section14();
                // M2.6e3
                control.section13a();
            } finally {
                control.http.close(); // the client closed with the sections (code review of M2-U2b, second reader)
            }
        }
        System.out.println(DONE);
        return EXIT_OK;
    }

    /** Section 1: case 1's seam, the transaction template's rollback failing after the callback threw. */
    private void section1() {
        begin(SECTION_1);
        control.fail(Seam.CONNECTION_ROLLBACK, TransactionSeams.ROLLBACK_STATE, 1);
        threw(TransactionSeams.templateCallbackThrows(
                transactionManager, jdbc, UUID.randomUUID(), TransactionSeams.failure(IllegalStateException.class)));
        end(SECTION_1, Seam.CONNECTION_ROLLBACK);
    }

    /** Section 2: case 2's seam, the proxied service's rollback failing after the method threw. */
    private void section2() {
        begin(SECTION_2);
        control.fail(Seam.CONNECTION_ROLLBACK, TransactionSeams.ROLLBACK_STATE, 1);
        AtomicInteger calls = new AtomicInteger();
        threw(TransactionSeams.serviceThrows(
                probeService, UUID.randomUUID(), TransactionSeams.failure(IllegalStateException.class), calls));
        System.out.println(COUNT + SECTION_2 + " service calls=" + calls.get());
        end(SECTION_2, Seam.CONNECTION_ROLLBACK);
    }

    /** Section 3: case 3's test-controlled seam, commit and rollback of a controlled transaction failing. */
    private void section3() {
        begin(SECTION_3);
        ControlledJpa jpa = new ControlledJpa();
        threw(TransactionSeams.controlledCommitAndRollbackFail(jpa));
        System.out.println(
                COUNT + SECTION_3 + " controlled commits=" + jpa.commits.get() + " rollbacks=" + jpa.rollbacks.get());
        end(SECTION_3);
    }

    /** Section 3-real: case 3's real path, {@code beforeCommit} throwing and the rollback failing. */
    private void section3Real() {
        begin(SECTION_3_REAL);
        control.fail(Seam.CONNECTION_ROLLBACK, TransactionSeams.ROLLBACK_STATE, 1);
        AtomicInteger calls = new AtomicInteger();
        threw(TransactionSeams.beforeCommitThrows(
                transactionManager,
                jdbc,
                UUID.randomUUID(),
                TransactionSeams.failure(IllegalStateException.class),
                calls));
        System.out.println(COUNT + SECTION_3_REAL + " beforeCommit calls=" + calls.get());
        end(SECTION_3_REAL, Seam.CONNECTION_ROLLBACK);
    }

    /** Section 3a: case 3a's seam, the physical commit failing, then the rollback Hibernate tries. */
    private void section3a() {
        begin(SECTION_3A);
        control.fail(Seam.CONNECTION_COMMIT, TransactionSeams.COMMIT_STATE, 1);
        control.fail(Seam.CONNECTION_ROLLBACK, TransactionSeams.ROLLBACK_STATE, 1);
        threw(TransactionSeams.commitThenRollbackFail(transactionManager, jdbc, UUID.randomUUID()));
        end(SECTION_3A, Seam.CONNECTION_COMMIT, Seam.CONNECTION_ROLLBACK);
    }

    // ==== M2.6d2: synchronizations and entity managers ====

    /** Section 4: case 4's two seams, a synchronization's {@code afterCompletion}, then {@code beforeCompletion}. */
    private void section4() {
        begin(SECTION_4);
        AtomicInteger after = new AtomicInteger();
        AtomicInteger before = new AtomicInteger();
        threw(TransactionCompletionSeams.afterCompletionThrows(
                transactionManager,
                jdbc,
                UUID.randomUUID(),
                TransactionSeams.failure(IllegalStateException.class),
                after));
        threw(TransactionCompletionSeams.beforeCompletionThrows(
                transactionManager,
                jdbc,
                UUID.randomUUID(),
                TransactionSeams.failure(IllegalStateException.class),
                before));
        System.out.println(COUNT + SECTION_4 + " afterCompletion calls=" + after.get() + " beforeCompletion calls="
                + before.get());
        end(SECTION_4);
    }

    /** Section 5: case 5's test-controlled seam, {@code closeEntityManager} after a failed begin. */
    private void section5() {
        begin(SECTION_5);
        ControlledJpa jpa = new ControlledJpa();
        threw(TransactionCompletionSeams.controlledBeginAndCloseFail(jpa));
        System.out.println(
                COUNT + SECTION_5 + " controlled begins=" + jpa.begins.get() + " closes=" + jpa.closes.get());
        end(SECTION_5);
    }

    /** Section 5-real: case 5's real path, a failed begin and a failed release. */
    private void section5Real() {
        begin(SECTION_5_REAL);
        control.fail(Seam.CONNECTION_SET_AUTO_COMMIT_FALSE, TransactionSeams.ROLLBACK_STATE, 1);
        control.fail(
                Seam.CONNECTION_CLEAR_WARNINGS,
                TransactionSeams.ROLLBACK_STATE,
                TransactionCompletionSeams.CLEAR_WARNINGS_FAILURES_ON_RELEASE);
        threw(TransactionCompletionSeams.beginFailsThenReleaseFails(transactionManager, new AtomicInteger()));
        end(SECTION_5_REAL, Seam.CONNECTION_SET_AUTO_COMMIT_FALSE, Seam.CONNECTION_CLEAR_WARNINGS);
    }

    /**
     * Section 5e: case 5's test-controlled entity-handler seam, driven through the transaction's END (never through
     * {@code closeEntityManager}: planted fault 1 of M2.6d2 does exactly that).
     */
    private void section5e() {
        begin(SECTION_5E);
        ControlledJpa jpa = new ControlledJpa();
        threw(TransactionCompletionSeams.controlledCloseFailsAtTheEnd(jpa));
        System.out.println(
                COUNT + SECTION_5E + " controlled commits=" + jpa.commits.get() + " closes=" + jpa.closes.get());
        end(SECTION_5E);
    }

    /** Section 5e-real: the entity-handler real path, a committing transaction whose release fails at its end. */
    private void section5eReal() {
        begin(SECTION_5E_REAL);
        control.fail(
                Seam.CONNECTION_CLEAR_WARNINGS,
                TransactionSeams.ROLLBACK_STATE,
                TransactionCompletionSeams.CLEAR_WARNINGS_FAILURES_ON_RELEASE);
        threw(TransactionCompletionSeams.committingTransaction(transactionManager, jdbc, UUID.randomUUID()));
        end(SECTION_5E_REAL, Seam.CONNECTION_CLEAR_WARNINGS);
    }

    /** Section 6: case 6's seam, the dialect's swallowed release failure (dormant in production). */
    private void section6() {
        begin(SECTION_6);
        ControlledJpa jpa = new ControlledJpa();
        AtomicInteger releases = new AtomicInteger();
        threw(TransactionCompletionSeams.swallowedReleaseFailure(
                jpa, TransactionSeams.failure(IllegalStateException.class), releases));
        System.out.println(COUNT + SECTION_6 + " releases=" + releases.get());
        end(SECTION_6);
    }

    // ==== M2.6e1: the data path ====

    /** Section 7: case 7's seam, a statement failing with a connection failure under a {@code JdbcClient} query. */
    private void section7() {
        begin(SECTION_7);
        control.fail(Seam.STATEMENT_EXECUTE, DataPathSeams.CONNECTION_FAILURE, 1);
        threw(DataPathSeams.caught(() -> DataPathSeams.jdbcQuery(jdbc, DataPathSeams.CAST_TO_TEXT)));
        end(SECTION_7, Seam.STATEMENT_EXECUTE);
    }

    /** Section 8: case 8's Hibernate branch, the server refusing the bound value in two casts. */
    private void section8() {
        begin(SECTION_8);
        threw(DataPathSeams.caught(() ->
                DataPathSeams.hibernateQuery(transactionManager, entityManagerFactory, DataPathSeams.CAST_TO_UUID)));
        threw(DataPathSeams.caught(() ->
                DataPathSeams.hibernateQuery(transactionManager, entityManagerFactory, DataPathSeams.CAST_TO_INTEGER)));
        end(SECTION_8);
    }

    /** Section 9-Hibernate: case 9's Hibernate branch, a warning on the connection read at its release. */
    private void section9Hibernate() {
        begin(SECTION_9_HIBERNATE);
        control.warn(Seam.CONNECTION_GET_WARNINGS, DataPathSeams.WARNING);
        threw(DataPathSeams.caught(() ->
                DataPathSeams.hibernateQuery(transactionManager, entityManagerFactory, DataPathSeams.CAST_TO_TEXT)));
        end(SECTION_9_HIBERNATE, Seam.CONNECTION_GET_WARNINGS);
    }

    /** Section 9: case 9's {@code JdbcClient} branch; with DEBUG on, {@code JdbcTemplate} fetches the warning. */
    private void section9() {
        begin(SECTION_9);
        control.warn(Seam.STATEMENT_GET_WARNINGS, DataPathSeams.WARNING);
        threw(DataPathSeams.caught(() -> DataPathSeams.jdbcQuery(jdbc, DataPathSeams.CAST_TO_TEXT)));
        end(SECTION_9, Seam.STATEMENT_GET_WARNINGS);
    }

    /** Section 10a: failed closes after a Hibernate query that bound the values. */
    private void section10a() {
        begin(SECTION_10A);
        control.fail(Seam.RESULT_SET_CLOSE, DataPathSeams.INTERNAL_ERROR, 1);
        control.fail(Seam.STATEMENT_CLOSE, DataPathSeams.INTERNAL_ERROR, 1);
        threw(DataPathSeams.caught(() ->
                DataPathSeams.hibernateQuery(transactionManager, entityManagerFactory, DataPathSeams.CAST_TO_TEXT)));
        end(SECTION_10A, Seam.RESULT_SET_CLOSE, Seam.STATEMENT_CLOSE);
    }

    /** Section 10b: the same after a {@code JdbcClient} query. */
    private void section10b() {
        begin(SECTION_10B);
        control.fail(Seam.RESULT_SET_CLOSE, DataPathSeams.INTERNAL_ERROR, 1);
        control.fail(Seam.STATEMENT_CLOSE, DataPathSeams.INTERNAL_ERROR, 1);
        threw(DataPathSeams.caught(() -> DataPathSeams.jdbcQuery(jdbc, DataPathSeams.CAST_TO_TEXT)));
        end(SECTION_10B, Seam.RESULT_SET_CLOSE, Seam.STATEMENT_CLOSE);
    }

    /** Section 10c: the borrowed connection's return fails (HikariCP's {@code clearWarnings()}). */
    private void section10c() {
        begin(SECTION_10C);
        control.fail(Seam.CONNECTION_CLEAR_WARNINGS, DataPathSeams.INTERNAL_ERROR, 1);
        threw(DataPathSeams.caught(() -> DataPathSeams.jdbcQuery(jdbc, DataPathSeams.CAST_TO_TEXT)));
        end(SECTION_10C, Seam.CONNECTION_CLEAR_WARNINGS);
    }

    /** Section 10d: the reset after a read-only transaction fails. */
    private void section10d() {
        begin(SECTION_10D);
        control.fail(Seam.CONNECTION_SET_READ_ONLY_FALSE, DataPathSeams.INTERNAL_ERROR, 1);
        threw(DataPathSeams.caught(
                () -> DataPathSeams.readOnlyJdbcQuery(transactionManager, jdbc, DataPathSeams.CAST_TO_TEXT)));
        end(SECTION_10D, Seam.CONNECTION_SET_READ_ONLY_FALSE);
    }

    /**
     * Section 11: case 11's two successful statements, the values bound: a Hibernate query (rows B1, B2, B4 and R1) and
     * a {@code JdbcClient} query (rows B1 and B3; new in correction 6, round 3, finding 4). Prints whether each returned
     * the bound text. (Case 11's two failing statements point to section 8, by the four-part test.)
     */
    private void section11() {
        begin(SECTION_11);
        Object throughHibernate =
                DataPathSeams.hibernateQuery(transactionManager, entityManagerFactory, DataPathSeams.CAST_TO_TEXT);
        String throughJdbcClient = DataPathSeams.jdbcQuery(jdbc, DataPathSeams.CAST_TO_TEXT);
        System.out.println(COUNT + SECTION_11 + " hibernate matches="
                + SyntheticMarkers.matches(SyntheticMarkers.REPORTER_VALUES, String.valueOf(throughHibernate))
                + " jdbcClient matches="
                + SyntheticMarkers.matches(SyntheticMarkers.REPORTER_VALUES, throughJdbcClient));
        end(SECTION_11);
    }

    // ==== M2.6e2: the servlet container ====

    /** The logger of {@code FrameworkServlet.logResult} for the application's {@code DispatcherServlet}. */
    static final String DISPATCHER_SERVLET = "org.springframework.web.servlet.DispatcherServlet";

    /**
     * Section 12, one run: case 12's seam, the signed-in request whose controller throws the values, with
     * {@code DispatcherServlet}'s logger set to {@code dispatcherLevel} for this run only (null: inherited, the root's
     * TRACE). Prints the logger's state, the response's status, the controller's calls and the counting filter's counts;
     * for run C also the body, whole, on a line of its own.
     */
    private void section12(String name, Level dispatcherLevel, String token) throws Exception {
        begin(name);
        Logger dispatcher = (Logger) LoggerFactory.getLogger(DISPATCHER_SERVLET);
        dispatcher.setLevel(dispatcherLevel);
        try {
            System.out.println(COUNT + name + " dispatcher debug=" + dispatcher.isDebugEnabled() + " trace="
                    + dispatcher.isTraceEnabled());
            HttpResponse<String> response = ServletReporterSeams.failingRequest(http, base, token);
            System.out.println(COUNT + name + " status=" + response.statusCode() + " controller="
                    + ServletReporterSeams.Endpoints.CALLS.get() + " entered="
                    + ServletReporterSeams.ErrorDispatchCounter.entered() + " completed="
                    + ServletReporterSeams.ErrorDispatchCounter.completed());
            if (SECTION_12_C.equals(name)) {
                System.out.println(BODY + response.body());
            }
        } finally {
            dispatcher.setLevel(null);
        }
        end(name);
    }

    /** Section 14: case 14's seam, an uncaught exception on an executor's thread without a handler of its own. */
    private void section14() throws InterruptedException {
        begin(SECTION_14);
        ServletReporterSeams.Uncaught uncaught =
                ServletReporterSeams.uncaughtOnAnExecutorThread(TransactionSeams.failure(IllegalStateException.class));
        System.out.println(COUNT + SECTION_14 + " ran=" + uncaught.ran() + " noHandlerOfItsOwn="
                + uncaught.noHandlerOfItsOwn() + " threadEnded=" + uncaught.threadEnded());
        end(SECTION_14);
    }

    // ==== M2.6e3: the job runner ====

    /**
     * Section 13a: case 13a's seam, the real job runner. {@link ControlJobs#enqueueAndRunOne} enqueues one job of
     * {@link ControlJobs#KIND} and runs {@code runBatch(1)} on this thread; the handler writes a probe row, arms
     * {@code Connection.commit()} to fail with {@link TransactionSeams#COMMIT_STATE} and returns {@code done}, so the
     * runner's {@code REQUIRES_NEW} handler transaction fails to commit and spring-tx writes its DEBUG line 957 with the
     * translated commit failure attached.
     */
    private void section13a() {
        begin(SECTION_13A);
        ControlJobs.Run run = ControlJobs.enqueueAndRunOne(context);
        System.out.println(COUNT + SECTION_13A + " claimed=" + run.claimed() + " handled=" + run.handled() + " status="
                + run.status() + " probe=" + run.probeCommitted());
        end(SECTION_13A, Seam.CONNECTION_COMMIT);
    }

    // ---- helpers ----

    /** Opens a section: binds the harness to this thread, prints the begin marker, writes the harness event. */
    private void begin(String name) {
        control.reset();
        System.out.println(BEGIN + name);
        System.out.flush();
        FloorProbe.emit(SyntheticMarkers.FLOOR_PROBE);
    }

    private void end(String name, Seam... seams) {
        for (Seam seam : seams) {
            System.out.println(COUNT + name + " " + seam.name() + " calls=" + control.calls(seam) + " injections="
                    + control.injections(seam));
        }
        control.release();
        System.out.println(END + name);
        System.out.flush();
    }

    /** Prints only the class name of what a seam threw: the libraries' own lines are what the control shows. */
    private static void threw(Throwable thrown) {
        System.out.println(COUNT + "threw "
                + (thrown == null ? "nothing" : thrown.getClass().getName()));
    }
}
