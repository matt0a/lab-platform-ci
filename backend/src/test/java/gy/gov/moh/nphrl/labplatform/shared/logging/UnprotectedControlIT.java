package gy.gov.moh.nphrl.labplatform.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.FailingDataSource;
import gy.gov.moh.nphrl.labplatform.FailingDataSource.Seam;
import gy.gov.moh.nphrl.labplatform.ServletReporterSeams;
import gy.gov.moh.nphrl.labplatform.TransactionSeams;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers.Marker;
import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestReporter;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * The unprotected control (plan M2.6d1 with Amendment 13, correction 6: the control of each absence in the same step;
 * review unit M2-U2b). It cannot run in the test JVM: the pins and the floor are in the logging configuration, and
 * Hibernate keeps {@code isTraceEnabled()} in static fields from its first use. So a CHILD JVM
 * ({@link UnprotectedControlMain}, started through {@link ChildJvm} as the lift's tests start one: the test class path, a
 * small heap, no application variables; since Amendment 22, a copy of the main output without the first logging
 * configuration's service descriptor, {@link MainOutputCopy}) runs the application with
 * {@code logback-unprotected-control.xml} (a plain console appender and pattern encoder; no {@code REDACTING}, no turbo
 * filter, no pins; the named loggers and the root at TRACE from the first line), {@link FailingDataSource} below the pool, and this test's throwaway PostgreSQL 17 database
 * (its own container, as {@code HibernateEntityDumpIT}'s child has: a child JVM cannot take the parent's Spring test
 * context), and runs control sections 1, 2, 3, 3-real and 3a (M2.6d1), 4, 5, 5-real, 5e, 5e-real and 6 (M2.6d2), 7,
 * 8, 9-Hibernate, 9, 10a to 10d and 11 (M2.6e1), 12 (runs A, B and C) and 14 (M2.6e2), and 13a (M2.6e3) between
 * printed markers.
 *
 * <p><b>Rule (i) of correction 6.</b> Each section runs the same seam as the protected case of the same name in
 * {@code TransactionReportersLoggingIT} ({@link TransactionSeams}) and shows the line that case asserts absent, or
 * without its value, PRESENT with the values, through {@link MarkerAssertions#holds} with the same registry constant
 * ({@link SyntheticMarkers#REPORTER_VALUES}) the case's absence uses. The presence is looked for in the reporter's own
 * EVENT: the line that starts with the level, the logger and the fixed wording, and the lines of its throwable directly
 * under it, up to the next event; never anywhere in the section (an earlier line may print the same throwable:
 * spring-tx 7.0.10's {@code TransactionTemplate} logs it at DEBUG before it tries the rollback).
 *
 * <p><b>Rule (v).</b> Every section opens with the harness event ({@link FloorProbe}); each section asserts both of its
 * lines present, with the marker and the fixed wording.
 *
 * <p><b>Profile (changed in M2.6e2).</b> The child runs the {@code ci} profile, as {@code ServletContainerLoggingIT}'s
 * real application does: its seeder creates the role logins section 12 signs in with (the seed password and the token
 * secret are fixed fakes of this test, on the child's command line, never read from a file). The transaction classes run
 * {@code test}. The profile changes nothing on the paths M2.6d1's and M2.6d2's seams use: the pool and its data-source
 * properties, JPA and Hibernate settings and the transaction manager come from {@code application.yaml} and the
 * application's code in both; {@code test} adds a token secret, the event-recovery schedule switched off and the API
 * description, {@code ci} the seeded role logins. The child also starts with {@value #INCLUDE_MESSAGE_ALWAYS}: run C of
 * section 12 shows what that setting, {@code never} in {@code application.yaml}, keeps out of the response.
 *
 * <p><b>No job worker (M2.6e3).</b> Section 13a enqueues one job and runs it through the runner itself. On this branch
 * the application has no job poller; on the trial combination with unit M2-U3 ({@code wip/combine-1}) a poller runs
 * every two seconds while {@code labplatform.jobs.worker.enabled} is true, its default under {@code ci}, and could claim
 * section 13a's job between its enqueue and the section's own {@code runBatch(1)}. So the child starts with
 * {@value #WORKER_OFF}, as unit M2-U3's other starts of the application do; on this branch the key binds to nothing and
 * is ignored.
 *
 * <p><b>Size and time.</b> With the root at TRACE from the first line (the plan's terms: Hibernate caches its trace
 * flags at first use, so raising the levels only after the start would make the control weaker than the protected runs
 * it stands beside), the child's output is large. It is never held whole: standard output is read line by line and only
 * the lines between each section's markers (with their count lines) and the done line are kept; its size in bytes is
 * published as the test's one note about it. The child's output holds made-up values only and is never attached to a
 * report whole (a failure names the section and what it looked for; on a non-zero exit, only the last lines of standard
 * error that hold none of the values, and how many were left out).
 */
@Testcontainers
class UnprotectedControlIT {

    /**
     * The parent's budget for the child. A start of the whole application with every migration on a fresh database
     * takes well under a minute on this laptop; the root at TRACE writes several hundred thousand lines on the way.
     * Five minutes leaves room for a loaded machine. The child halts itself ten seconds earlier
     * ({@link UnprotectedControlMain#TIME_LIMIT_SECONDS}).
     */
    static final long TIMEOUT_SECONDS = 300;

    private static final int STDERR_TAIL = 25;

    /** What a failure may show of the child's standard error: its last lines without these markers' parts. */
    private static final List<Marker> HIDDEN = List.of(SyntheticMarkers.REPORTER_VALUES, SyntheticMarkers.FLOOR_PROBE);

    @Container
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17")).withCommand("postgres", "-c", "fsync=off");

    private static final Pattern COUNT = Pattern.compile(
            Pattern.quote(UnprotectedControlMain.COUNT) + "(.+?) (\\w+) calls=(\\d+) injections=(\\d+)");

    /** The first line of an event in the plain pattern {@code %-5level [%thread] %logger - %msg%n%ex}. */
    private static final Pattern EVENT_START = Pattern.compile("^(TRACE|DEBUG|INFO|WARN|ERROR)\\s+\\[");

    static final String TRANSACTION_TEMPLATE = "org.springframework.transaction.support.TransactionTemplate";
    static final String TRANSACTION_INTERCEPTOR = "org.springframework.transaction.interceptor.TransactionInterceptor";
    static final String JPA_TRANSACTION_MANAGER = "org.springframework.orm.jpa.JpaTransactionManager";
    static final String HIBERNATE_JDBC = "org.hibernate.orm.jdbc";

    static final String APPLICATION_OVERRIDDEN = "Application exception overridden by rollback exception";
    static final String ROLLBACK_ON_APPLICATION_EXCEPTION = "Initiating transaction rollback on application exception";
    static final String AFTER_EXCEPTION = "after exception: ";
    static final String COMMIT_OVERRIDDEN = "Commit exception overridden by rollback exception";
    static final String ROLLBACK_AFTER_COMMIT_EXCEPTION = "Initiating transaction rollback after commit exception";
    static final String HHH100038 = "HHH100038";

    // ---- M2.6d2's loggers and wordings ----

    static final String SYNCHRONIZATION_UTILS =
            "org.springframework.transaction.support.TransactionSynchronizationUtils";
    static final String ENTITY_MANAGER_FACTORY_UTILS = "org.springframework.orm.jpa.EntityManagerFactoryUtils";
    static final String HIBERNATE_JDBC_ERROR = "org.hibernate.orm.jdbc.error";
    static final String HIBERNATE_JDBC_WARN = "org.hibernate.orm.jdbc.warn";
    static final String AFTER_COMPLETION_THREW = "TransactionSynchronization.afterCompletion threw exception";
    static final String BEFORE_COMPLETION_THREW = "TransactionSynchronization.beforeCompletion threw exception";
    static final String RELEASE_ENTITY_MANAGER = "Failed to release JPA EntityManager";
    static final String CLOSE_ENTITY_HANDLER = "Failed to close JPA EntityHandler";
    static final String RELEASE_JDBC_CONNECTION = "Failed to release JDBC connection after transaction";
    static final String RELEASE_PREAMBLE = "Unable to release JDBC Connection";
    static final String HHH000249 = "HHH000249";

    // ---- M2.6e1's loggers and wordings ----

    static final String HIKARI_PROXY_CONNECTION = "com.zaxxer.hikari.pool.ProxyConnection";
    static final String QUERY_EXECUTOR = "org.postgresql.core.v3.QueryExecutorImpl";
    static final String HIBERNATE_BIND = "org.hibernate.orm.jdbc.bind";
    static final String HIBERNATE_EXTRACT = "org.hibernate.orm.jdbc.extract";
    static final String HIBERNATE_REGISTRY = "org.hibernate.orm.resource.registry";
    static final String STATEMENT_CREATOR_UTILS = "org.springframework.jdbc.core.StatementCreatorUtils";
    static final String JDBC_TEMPLATE = "org.springframework.jdbc.core.JdbcTemplate";
    static final String JDBC_UTILS = "org.springframework.jdbc.support.JdbcUtils";
    static final String DATA_SOURCE_UTILS = "org.springframework.jdbc.datasource.DataSourceUtils";
    static final String MARKED_AS_BROKEN = "marked as broken because of SQLSTATE(08006)";
    /** The start of PostgreSQL's primary message for the refused casts (the server's English messages). */
    static final String INVALID_INPUT_SYNTAX = "invalid input syntax for type";

    static final String JDBC_EXCEPTION_EXECUTING = "JDBC exception executing SQL";
    static final String BE_ERROR_MESSAGE = "<=BE ErrorMessage";
    static final String SQL_WARNING = "SQL Warning";
    static final String SQL_WARNING_IGNORED = "SQLWarning ignored";
    static final String UNABLE_RESULT_SET = "Unable to release JDBC result set";
    static final String UNABLE_STATEMENT = "Unable to release JDBC statement";
    static final String CLOSE_RESULT_SET = "Could not close JDBC ResultSet";
    static final String CLOSE_STATEMENT = "Could not close JDBC Statement";
    static final String CLOSE_CONNECTION = "Could not close JDBC Connection";
    static final String RESET_CONNECTION = "Could not reset JDBC Connection after transaction";
    static final String FE_BIND = " FE=> Bind(";
    static final String BINDING_PARAMETER = "binding parameter (";
    static final String SETTING_PARAMETER = "Setting SQL statement parameter value";
    static final String RELEASING_STATEMENT = "Releasing statement [";
    /** B4's second line (Hibernate 7.4.13, {@code ResourceRegistryLogger.closingPreparedStatement}, id 10002506, TRACE). */
    static final String CLOSING_STATEMENT = "Closing prepared statement [";

    static final String EXTRACTED_VALUE = "extracted value (";

    // ---- M2.6e2's loggers and wordings ----

    /** Run C's setting, on the child's command line ({@code never} in {@code application.yaml}). */
    static final String INCLUDE_MESSAGE_ALWAYS = "--spring.web.error.include-message=always";

    static final String CONTAINER_LOGGER_PREFIX = "org.apache.catalina.core.ContainerBase.";
    static final String SERVLET_SERVICE_DISPATCHER = "Servlet.service() for servlet [dispatcherServlet]";
    static final String FAILED_TO_COMPLETE_DEBUG = "Failed to complete request: ";
    static final String FAILED_TO_COMPLETE_TRACE = "Failed to complete request";
    static final String UNCAUGHT = "Uncaught exception in thread";

    // ---- M2.6e3 ----

    /** The job worker off in the child (see the class comment; unit M2-U3's switch, unbound on this branch). */
    static final String WORKER_OFF = "--labplatform.jobs.worker.enabled=false";

    @Test
    void everySeamWritesItsLineWithTheValuesWhenTheProtectionIsTakenAway(@TempDir Path directory, TestReporter reporter)
            throws Exception {
        // M2.6e2: the ci profile (its seeder creates the role logins section 12 signs in with), the token secret and
        // the seed password as fixed fakes of the test, and run C's setting; the test profile before M2.6e2.
        List<String> arguments = List.of(
                "--spring.profiles.active=ci",
                // Main-application plan M3.9: every start states its identity mode.
                "--labplatform.identity.mode=local",
                "--labplatform.security.jwt-secret=" + UnprotectedControlMain.JWT_SECRET,
                "--labplatform.seed.user-password=" + UnprotectedControlMain.SEED_PASSWORD,
                INCLUDE_MESSAGE_ALWAYS,
                // M2.6e3: no job worker beside section 13a (on a tree that has one).
                WORKER_OFF,
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--server.port=0",
                "--server.address=127.0.0.1");
        // Amendment 22 (unit M2-U2c): the main output WITHOUT the first configuration's service descriptor, so that the
        // child is unprotected from its first line on, as before that unit; with the descriptor, the first
        // configuration
        // would protect the interval before Spring Boot applies logback-unprotected-control.xml (no section runs
        // there).
        Path mainOutput = MainOutputCopy.withoutDescriptor(
                Files.createDirectories(directory.resolve("main-output-without-descriptor")));
        ChildJvm.Output run = ChildJvm.runToFiles(
                directory,
                ChildJvm.classPathWithMainOutput(mainOutput),
                List.of("-Dlogging.config=classpath:logback-unprotected-control.xml"),
                Map.of(),
                UnprotectedControlMain.class.getName(),
                arguments,
                TIMEOUT_SECONDS);
        long bytes = Files.size(run.stdout());
        reporter.publishEntry("unprotected control standard output, bytes", String.valueOf(bytes));
        // Failsafe's reports do not keep TestReporter entries, so the number is also printed (a number, no value).
        System.out.println("Unprotected control: the child's standard output was " + bytes + " bytes");

        assertThat(run.exitCode())
                .as("the child's exit code; %s", ChildJvm.tail(ChildJvm.read(run.stderr()), STDERR_TAIL, HIDDEN))
                .isZero();
        Kept kept = keep(run.stdout());
        assertThat(kept.done()).as("the child ran every section").isTrue();
        List<String> expectedSections = new ArrayList<>();
        expectedSections.add(UnprotectedControlMain.SECTION_0);
        expectedSections.addAll(UnprotectedControlMain.SECTIONS);
        assertThat(kept.sections().keySet()).as("the sections, in order").containsExactlyElementsOf(expectedSections);
        Map<String, List<String>> sections = kept.sections();
        for (String name : UnprotectedControlMain.SECTIONS) {
            holdsTheHarnessEvent(sections.get(name), name);
        }

        // Section 0 (Amendment 22, unit M2-U2c): the child's first line, before the application starts, holds the
        // patient code RAW: the child is unprotected from its first line on, not only once Spring Boot has applied the
        // control's configuration. With the first configuration's descriptor on its class path (fault U1) the code
        // would be replaced.
        List<String> section0 = sections.get(UnprotectedControlMain.SECTION_0);
        assertThat(section0.stream()
                        .anyMatch(line -> line.contains("Unprotected control, before the application starts")))
                .as("section 0: the line before the start")
                .isTrue();
        MarkerAssertions.holds(String.join("\n", section0), SyntheticMarkers.IdentifierShaped.PATIENT);

        // Section 1 (case 1): the ERROR line and the DEBUG line 163, each with the application's exception attached.
        List<String> section1 = sections.get(UnprotectedControlMain.SECTION_1);
        assertInjected(section1, UnprotectedControlMain.SECTION_1, Seam.CONNECTION_ROLLBACK);
        holdsInEvent(
                section1,
                UnprotectedControlMain.SECTION_1,
                "ERROR",
                TRANSACTION_TEMPLATE,
                APPLICATION_OVERRIDDEN,
                SyntheticMarkers.REPORTER_VALUES);
        holdsInEvent(
                section1,
                UnprotectedControlMain.SECTION_1,
                "DEBUG",
                TRANSACTION_TEMPLATE,
                ROLLBACK_ON_APPLICATION_EXCEPTION,
                SyntheticMarkers.REPORTER_VALUES);

        // Section 2 (case 2): the interceptor's ERROR line (attached) and its TRACE line 702 (concatenated).
        List<String> section2 = sections.get(UnprotectedControlMain.SECTION_2);
        assertInjected(section2, UnprotectedControlMain.SECTION_2, Seam.CONNECTION_ROLLBACK);
        assertCount(section2, UnprotectedControlMain.SECTION_2 + " service calls=1");
        holdsInEvent(
                section2,
                UnprotectedControlMain.SECTION_2,
                "ERROR",
                TRANSACTION_INTERCEPTOR,
                APPLICATION_OVERRIDDEN,
                SyntheticMarkers.REPORTER_VALUES);
        holdsInEvent(
                section2,
                UnprotectedControlMain.SECTION_2,
                "TRACE",
                TRANSACTION_INTERCEPTOR,
                AFTER_EXCEPTION,
                SyntheticMarkers.REPORTER_VALUES);

        // Section 3 (case 3, test-controlled): line 969 and line 957, the commit's exception attached.
        List<String> section3 = sections.get(UnprotectedControlMain.SECTION_3);
        assertCount(section3, UnprotectedControlMain.SECTION_3 + " controlled commits=1 rollbacks=1");
        holdsInEvent(
                section3,
                UnprotectedControlMain.SECTION_3,
                "ERROR",
                JPA_TRANSACTION_MANAGER,
                COMMIT_OVERRIDDEN,
                SyntheticMarkers.REPORTER_VALUES);
        holdsLine957(section3, UnprotectedControlMain.SECTION_3, SyntheticMarkers.REPORTER_VALUES);

        // Section 3-real (case 3, real path): line 969 and line 957, the beforeCommit exception attached.
        List<String> section3Real = sections.get(UnprotectedControlMain.SECTION_3_REAL);
        assertInjected(section3Real, UnprotectedControlMain.SECTION_3_REAL, Seam.CONNECTION_ROLLBACK);
        assertCount(section3Real, UnprotectedControlMain.SECTION_3_REAL + " beforeCommit calls=1");
        holdsInEvent(
                section3Real,
                UnprotectedControlMain.SECTION_3_REAL,
                "ERROR",
                JPA_TRANSACTION_MANAGER,
                COMMIT_OVERRIDDEN,
                SyntheticMarkers.REPORTER_VALUES);
        holdsLine957(section3Real, UnprotectedControlMain.SECTION_3_REAL, SyntheticMarkers.REPORTER_VALUES);

        // Section 3a (case 3a): Hibernate's HHH100038 with the rollback's failure, and line 957 (settled as reached).
        List<String> section3a = sections.get(UnprotectedControlMain.SECTION_3A);
        assertInjected(section3a, UnprotectedControlMain.SECTION_3A, Seam.CONNECTION_COMMIT);
        assertInjected(section3a, UnprotectedControlMain.SECTION_3A, Seam.CONNECTION_ROLLBACK);
        holdsInEvent(
                section3a,
                UnprotectedControlMain.SECTION_3A,
                "DEBUG",
                HIBERNATE_JDBC,
                HHH100038,
                SyntheticMarkers.REPORTER_VALUES);
        holdsLine957(section3a, UnprotectedControlMain.SECTION_3A, SyntheticMarkers.REPORTER_VALUES);

        // ==== M2.6d2: synchronizations and entity managers ====

        // Section 4 (case 4): both ERROR lines of TransactionSynchronizationUtils, the synchronization's exception
        // attached.
        List<String> section4 = sections.get(UnprotectedControlMain.SECTION_4);
        assertCount(section4, UnprotectedControlMain.SECTION_4 + " afterCompletion calls=1 beforeCompletion calls=1");
        holdsInEvent(
                section4,
                UnprotectedControlMain.SECTION_4,
                "ERROR",
                SYNCHRONIZATION_UTILS,
                AFTER_COMPLETION_THREW,
                SyntheticMarkers.REPORTER_VALUES);
        holdsInEvent(
                section4,
                UnprotectedControlMain.SECTION_4,
                "ERROR",
                SYNCHRONIZATION_UTILS,
                BEFORE_COMPLETION_THREW,
                SyntheticMarkers.REPORTER_VALUES);

        // Section 5 (case 5, test-controlled): line 539, the close's exception attached.
        List<String> section5 = sections.get(UnprotectedControlMain.SECTION_5);
        assertCount(section5, UnprotectedControlMain.SECTION_5 + " controlled begins=1 closes=1");
        holdsInEvent(
                section5,
                UnprotectedControlMain.SECTION_5,
                "ERROR",
                ENTITY_MANAGER_FACTORY_UTILS,
                RELEASE_ENTITY_MANAGER,
                SyntheticMarkers.REPORTER_VALUES);

        // Section 5-real (case 5, real path): logExceptions' WARN message line and its DEBUG line, line 539 with
        // Hibernate's release exception, and HHH000249. The logExceptions lines come first: they are what planted
        // fault 2 of M2.6d2 takes away.
        List<String> section5Real = sections.get(UnprotectedControlMain.SECTION_5_REAL);
        holdsInEvent(
                section5Real,
                UnprotectedControlMain.SECTION_5_REAL,
                "WARN",
                HIBERNATE_JDBC_ERROR,
                injectedWording(Seam.CONNECTION_CLEAR_WARNINGS),
                SyntheticMarkers.REPORTER_VALUES);
        holdsInEvent(
                section5Real,
                UnprotectedControlMain.SECTION_5_REAL,
                "DEBUG",
                HIBERNATE_JDBC_ERROR,
                RELEASE_PREAMBLE,
                SyntheticMarkers.REPORTER_VALUES);
        holdsInEvent(
                section5Real,
                UnprotectedControlMain.SECTION_5_REAL,
                "ERROR",
                ENTITY_MANAGER_FACTORY_UTILS,
                RELEASE_ENTITY_MANAGER,
                SyntheticMarkers.REPORTER_VALUES);
        holdsInEvent(
                section5Real,
                UnprotectedControlMain.SECTION_5_REAL,
                "DEBUG",
                HIBERNATE_JDBC_WARN,
                HHH000249,
                SyntheticMarkers.REPORTER_VALUES);
        assertInjected(section5Real, UnprotectedControlMain.SECTION_5_REAL, Seam.CONNECTION_SET_AUTO_COMMIT_FALSE);
        assertInjectedTimes(section5Real, UnprotectedControlMain.SECTION_5_REAL, Seam.CONNECTION_CLEAR_WARNINGS, 2);

        // Section 5e (the entity handler, test-controlled): line 556, the close's exception attached. The line comes
        // first: planted fault 1 of M2.6d2 drives the section through closeEntityManager instead.
        List<String> section5e = sections.get(UnprotectedControlMain.SECTION_5E);
        holdsInEvent(
                section5e,
                UnprotectedControlMain.SECTION_5E,
                "ERROR",
                ENTITY_MANAGER_FACTORY_UTILS,
                CLOSE_ENTITY_HANDLER,
                SyntheticMarkers.REPORTER_VALUES);
        assertCount(section5e, UnprotectedControlMain.SECTION_5E + " controlled commits=1 closes=1");

        // Section 5e-real (the entity handler, real path): line 556 with Hibernate's release exception. Hibernate's
        // lines on this path point to section 5-real (same reporters, carrier, route and settings).
        List<String> section5eReal = sections.get(UnprotectedControlMain.SECTION_5E_REAL);
        holdsInEvent(
                section5eReal,
                UnprotectedControlMain.SECTION_5E_REAL,
                "ERROR",
                ENTITY_MANAGER_FACTORY_UTILS,
                CLOSE_ENTITY_HANDLER,
                SyntheticMarkers.REPORTER_VALUES);
        assertInjectedTimes(section5eReal, UnprotectedControlMain.SECTION_5E_REAL, Seam.CONNECTION_CLEAR_WARNINGS, 2);

        // Section 6 (case 6, dormant): line 631, the dialect's exception attached.
        List<String> section6 = sections.get(UnprotectedControlMain.SECTION_6);
        assertCount(section6, UnprotectedControlMain.SECTION_6 + " releases=1");
        holdsInEvent(
                section6,
                UnprotectedControlMain.SECTION_6,
                "ERROR",
                JPA_TRANSACTION_MANAGER,
                RELEASE_JDBC_CONNECTION,
                SyntheticMarkers.REPORTER_VALUES);

        // ==== M2.6e1: the data path ====

        // Section 7 (case 7): the pool's WARN line, the SQLException attached.
        List<String> section7 = sections.get(UnprotectedControlMain.SECTION_7);
        assertInjected(section7, UnprotectedControlMain.SECTION_7, Seam.STATEMENT_EXECUTE);
        holdsInEvent(
                section7,
                UnprotectedControlMain.SECTION_7,
                "WARN",
                HIKARI_PROXY_CONNECTION,
                MARKED_AS_BROKEN,
                SyntheticMarkers.REPORTER_VALUES);

        // Section 8 (case 8, Hibernate): the driver's message as the text of Hibernate's WARN line; logExceptions'
        // DEBUG
        // line and TransactionTemplate's DEBUG line 163, each with the query's exception attached; pgjdbc's server
        // message. (Case 8's JdbcClient branch and case 11's failing query point here.)
        List<String> section8 = sections.get(UnprotectedControlMain.SECTION_8);
        holdsInEvent(
                section8,
                UnprotectedControlMain.SECTION_8,
                "WARN",
                HIBERNATE_JDBC_ERROR,
                INVALID_INPUT_SYNTAX,
                SyntheticMarkers.REPORTER_VALUES);
        holdsInEvent(
                section8,
                UnprotectedControlMain.SECTION_8,
                "DEBUG",
                HIBERNATE_JDBC_ERROR,
                JDBC_EXCEPTION_EXECUTING,
                SyntheticMarkers.REPORTER_VALUES);
        holdsInEvent(
                section8,
                UnprotectedControlMain.SECTION_8,
                "DEBUG",
                TRANSACTION_TEMPLATE,
                ROLLBACK_ON_APPLICATION_EXCEPTION,
                SyntheticMarkers.REPORTER_VALUES);
        holdsInSomeEvent(
                section8,
                UnprotectedControlMain.SECTION_8,
                "TRACE",
                QUERY_EXECUTOR,
                BE_ERROR_MESSAGE,
                SyntheticMarkers.REPORTER_VALUES);

        // Section 9-Hibernate (case 9, Hibernate): the warning's message as the text of the WARN line, and prepare's
        // DEBUG line with the SQLWarning attached.
        List<String> section9Hibernate = sections.get(UnprotectedControlMain.SECTION_9_HIBERNATE);
        assertInjected(section9Hibernate, UnprotectedControlMain.SECTION_9_HIBERNATE, Seam.CONNECTION_GET_WARNINGS);
        holdsInEvent(
                section9Hibernate,
                UnprotectedControlMain.SECTION_9_HIBERNATE,
                "WARN",
                HIBERNATE_JDBC_WARN,
                injectedWording(Seam.CONNECTION_GET_WARNINGS),
                SyntheticMarkers.REPORTER_VALUES);
        holdsInEvent(
                section9Hibernate,
                UnprotectedControlMain.SECTION_9_HIBERNATE,
                "DEBUG",
                HIBERNATE_JDBC_WARN,
                SQL_WARNING,
                SyntheticMarkers.REPORTER_VALUES);

        // Section 9 (case 9, JdbcClient): getWarnings() called (counted), the warning handed over, JdbcTemplate's line.
        List<String> section9 = sections.get(UnprotectedControlMain.SECTION_9);
        assertInjected(section9, UnprotectedControlMain.SECTION_9, Seam.STATEMENT_GET_WARNINGS);
        holdsInEvent(
                section9,
                UnprotectedControlMain.SECTION_9,
                "DEBUG",
                JDBC_TEMPLATE,
                SQL_WARNING_IGNORED,
                SyntheticMarkers.REPORTER_VALUES);

        // Sections 10a to 10d (case 10): the four swallowed failures' reporters, each with the values.
        List<String> section10a = sections.get(UnprotectedControlMain.SECTION_10A);
        assertInjected(section10a, UnprotectedControlMain.SECTION_10A, Seam.RESULT_SET_CLOSE);
        assertInjected(section10a, UnprotectedControlMain.SECTION_10A, Seam.STATEMENT_CLOSE);
        holdsInEvent(
                section10a,
                UnprotectedControlMain.SECTION_10A,
                "DEBUG",
                HIBERNATE_REGISTRY,
                UNABLE_RESULT_SET,
                SyntheticMarkers.REPORTER_VALUES);
        holdsInEvent(
                section10a,
                UnprotectedControlMain.SECTION_10A,
                "DEBUG",
                HIBERNATE_REGISTRY,
                UNABLE_STATEMENT,
                SyntheticMarkers.REPORTER_VALUES);
        List<String> section10b = sections.get(UnprotectedControlMain.SECTION_10B);
        assertInjected(section10b, UnprotectedControlMain.SECTION_10B, Seam.RESULT_SET_CLOSE);
        assertInjected(section10b, UnprotectedControlMain.SECTION_10B, Seam.STATEMENT_CLOSE);
        holdsInEvent(
                section10b,
                UnprotectedControlMain.SECTION_10B,
                "TRACE",
                JDBC_UTILS,
                CLOSE_RESULT_SET,
                SyntheticMarkers.REPORTER_VALUES);
        holdsInEvent(
                section10b,
                UnprotectedControlMain.SECTION_10B,
                "TRACE",
                JDBC_UTILS,
                CLOSE_STATEMENT,
                SyntheticMarkers.REPORTER_VALUES);
        List<String> section10c = sections.get(UnprotectedControlMain.SECTION_10C);
        assertInjected(section10c, UnprotectedControlMain.SECTION_10C, Seam.CONNECTION_CLEAR_WARNINGS);
        holdsInEvent(
                section10c,
                UnprotectedControlMain.SECTION_10C,
                "DEBUG",
                DATA_SOURCE_UTILS,
                CLOSE_CONNECTION,
                SyntheticMarkers.REPORTER_VALUES);
        List<String> section10d = sections.get(UnprotectedControlMain.SECTION_10D);
        assertInjected(section10d, UnprotectedControlMain.SECTION_10D, Seam.CONNECTION_SET_READ_ONLY_FALSE);
        holdsInEvent(
                section10d,
                UnprotectedControlMain.SECTION_10D,
                "DEBUG",
                DATA_SOURCE_UTILS,
                RESET_CONNECTION,
                SyntheticMarkers.REPORTER_VALUES);

        // Section 11 (case 11; rows B1 to B4 and R1): each line with the values, from the section's Hibernate query
        // (B1, B2, B4, R1) and its JdbcClient query (B1, B3). B3 and R1 come before the results' count line: they are
        // what the two planted faults of M2.6e1 take away.
        List<String> section11 = sections.get(UnprotectedControlMain.SECTION_11);
        holdsInSomeEvent(
                section11,
                UnprotectedControlMain.SECTION_11,
                "TRACE",
                QUERY_EXECUTOR,
                FE_BIND,
                SyntheticMarkers.REPORTER_VALUES);
        holdsInSomeEvent(
                section11,
                UnprotectedControlMain.SECTION_11,
                "TRACE",
                HIBERNATE_BIND,
                BINDING_PARAMETER,
                SyntheticMarkers.REPORTER_VALUES);
        holdsInSomeEvent(
                section11,
                UnprotectedControlMain.SECTION_11,
                "TRACE",
                STATEMENT_CREATOR_UTILS,
                SETTING_PARAMETER,
                SyntheticMarkers.REPORTER_VALUES);
        holdsInSomeEvent(
                section11,
                UnprotectedControlMain.SECTION_11,
                "TRACE",
                HIBERNATE_REGISTRY,
                RELEASING_STATEMENT,
                SyntheticMarkers.REPORTER_VALUES);
        // B4's second line, asserted absent in every data-path window (code review of M2-U2b, second reader): the
        // registry's close of the same statement, printed with its values.
        holdsInSomeEvent(
                section11,
                UnprotectedControlMain.SECTION_11,
                "TRACE",
                HIBERNATE_REGISTRY,
                CLOSING_STATEMENT,
                SyntheticMarkers.REPORTER_VALUES);
        holdsInSomeEvent(
                section11,
                UnprotectedControlMain.SECTION_11,
                "TRACE",
                HIBERNATE_EXTRACT,
                EXTRACTED_VALUE,
                SyntheticMarkers.REPORTER_VALUES);
        assertCount(section11, UnprotectedControlMain.SECTION_11 + " hibernate matches=true jdbcClient matches=true");

        // ==== M2.6e2: the servlet container ====

        // Section 12, run A: DispatcherServlet's logger at DEBUG with TRACE off, so FrameworkServlet.logResult takes
        // its DEBUG route (line 1093), the failure CONCATENATED into the line; and Tomcat's wrapper-valve line with the
        // values inside "threw exception [" (row (d)'s control).
        List<String> section12a = sections.get(UnprotectedControlMain.SECTION_12_A);
        assertCount(section12a, UnprotectedControlMain.SECTION_12_A + " dispatcher debug=true trace=false");
        holdsInEvent(
                section12a,
                UnprotectedControlMain.SECTION_12_A,
                "DEBUG",
                UnprotectedControlMain.DISPATCHER_SERVLET,
                FAILED_TO_COMPLETE_DEBUG,
                SyntheticMarkers.REPORTER_VALUES);
        holdsInEventFromLoggerStartingWith(
                section12a,
                UnprotectedControlMain.SECTION_12_A,
                "ERROR",
                CONTAINER_LOGGER_PREFIX,
                SERVLET_SERVICE_DISPATCHER,
                SyntheticMarkers.REPORTER_VALUES);
        assertRequestCounts(section12a, UnprotectedControlMain.SECTION_12_A);

        // Section 12, run B: the logger at TRACE, so logResult takes its TRACE route (lines 1089-1090), the failure
        // ATTACHED.
        List<String> section12b = sections.get(UnprotectedControlMain.SECTION_12_B);
        assertCount(section12b, UnprotectedControlMain.SECTION_12_B + " dispatcher debug=true trace=true");
        holdsInEvent(
                section12b,
                UnprotectedControlMain.SECTION_12_B,
                "TRACE",
                UnprotectedControlMain.DISPATCHER_SERVLET,
                FAILED_TO_COMPLETE_TRACE,
                SyntheticMarkers.REPORTER_VALUES);
        holdsInEventFromLoggerStartingWith(
                section12b,
                UnprotectedControlMain.SECTION_12_B,
                "ERROR",
                CONTAINER_LOGGER_PREFIX,
                SERVLET_SERVICE_DISPATCHER,
                SyntheticMarkers.REPORTER_VALUES);
        assertRequestCounts(section12b, UnprotectedControlMain.SECTION_12_B);

        // Section 12, run C (rule (vi)): with include-message=always the error body holds the values; the protected
        // case's body, with the application's never, holds none.
        List<String> section12c = sections.get(UnprotectedControlMain.SECTION_12_C);
        assertRequestCounts(section12c, UnprotectedControlMain.SECTION_12_C);
        List<String> bodies = section12c.stream()
                .filter(line -> line.startsWith(UnprotectedControlMain.BODY))
                .toList();
        assertThat(bodies).as("section 12 run C: the body line").hasSize(1);
        MarkerAssertions.holds(bodies.getFirst(), SyntheticMarkers.REPORTER_VALUES);

        // Section 14 (case 14): the uncaught-exception handler's line, the task's exception attached.
        List<String> section14 = sections.get(UnprotectedControlMain.SECTION_14);
        assertCount(section14, UnprotectedControlMain.SECTION_14 + " ran=1 noHandlerOfItsOwn=true threadEnded=true");
        holdsInEvent(
                section14,
                UnprotectedControlMain.SECTION_14,
                "ERROR",
                ServletReporterSeams.UNCAUGHT_EXCEPTIONS_LOGGER,
                UNCAUGHT,
                SyntheticMarkers.REPORTER_VALUES);

        // ==== M2.6e3: the job runner ====

        // Section 13a (case 13a): the runner's own seam. The commit seam injected once, one job claimed and handled and
        // left claimed with its write rolled back, then line 957 with the translated commit failure attached (the
        // helper of sections 3, 3-real and 3a, called again). The seam's count comes first: it is what planted fault 1
        // of M2.6e3 takes away.
        List<String> section13a = sections.get(UnprotectedControlMain.SECTION_13A);
        assertInjected(section13a, UnprotectedControlMain.SECTION_13A, Seam.CONNECTION_COMMIT);
        assertCount(section13a, UnprotectedControlMain.SECTION_13A + " claimed=1 handled=1 status=RUNNING probe=false");
        holdsLine957(section13a, UnprotectedControlMain.SECTION_13A, SyntheticMarkers.REPORTER_VALUES);
    }

    /** Section 12's count line for one run: status 500, the controller once, one ERROR dispatch that completed. */
    private static void assertRequestCounts(List<String> section, String name) {
        assertCount(section, name + " status=500 controller=1 entered={ERROR=1} completed={ERROR=1}");
    }

    /** As {@link #holdsInEvent}, for a logger whose name starts with {@code loggerPrefix} (Tomcat's container logs). */
    static void holdsInEventFromLoggerStartingWith(
            List<String> section, String name, String level, String loggerPrefix, String wording, Marker marker) {
        assertThat(section).as("%s: the section", name).isNotNull().isNotEmpty();
        List<List<String>> events = new ArrayList<>();
        for (int i = 0; i < section.size(); i++) {
            String line = section.get(i);
            Matcher start = EVENT_START.matcher(line);
            int logger = line.indexOf("] " + loggerPrefix);
            int separator = logger < 0 ? -1 : line.indexOf(" - ", logger);
            if (start.find()
                    && start.group(1).equals(level)
                    && separator > 0
                    && line.indexOf(wording, separator) > separator) {
                events.add(event(section, i));
            }
        }
        assertThat(events.isEmpty())
                .as(
                        "%s: no %s event of a logger starting with %s with \"%s\" (the child's output is not attached)",
                        name, level, loggerPrefix, wording)
                .isFalse();
        for (List<String> event : events) {
            MarkerAssertions.holds(String.join("\n", event), marker);
        }
    }

    /** The event that starts at line {@code first} of {@code section}: that line and its throwable's lines under it. */
    private static List<String> event(List<String> section, int first) {
        List<String> event = new ArrayList<>();
        event.add(section.get(first));
        for (int j = first + 1; j < section.size(); j++) {
            String next = section.get(j);
            if (EVENT_START.matcher(next).find()
                    || next.startsWith(UnprotectedControlMain.COUNT)
                    || next.startsWith(UnprotectedControlMain.BODY)) {
                break;
            }
            event.add(next);
        }
        return event;
    }

    /** The fixed start of every injected message of {@code seam} ({@code FailingDataSource.Control.message}). */
    static String injectedWording(Seam seam) {
        return "injected " + seam.name().toLowerCase(Locale.ROOT) + " failure";
    }

    // ---- the presence helpers (also for the later steps' sections) ----

    /**
     * Line 957 of spring-tx 7.0.10's {@code AbstractPlatformTransactionManager.doRollbackOnCommitException}, at DEBUG on
     * {@code JpaTransactionManager}, with {@code marker} in its event (the attached exception). Sections 3, 3-real and
     * 3a call it here; M2.6e3's section 13a calls it again (Amendment 13, correction 6, row 13a).
     */
    static void holdsLine957(List<String> section, String name, Marker marker) {
        holdsInEvent(section, name, "DEBUG", JPA_TRANSACTION_MANAGER, ROLLBACK_AFTER_COMMIT_EXCEPTION, marker);
    }

    /**
     * At least one event of {@code section} starts with {@code level}, is written by exactly {@code logger} and holds
     * {@code wording} on its first line; and EACH such event (its first line and the lines of its throwable under it,
     * up to the next event) holds {@code marker} by {@link MarkerAssertions#holds}. Fails naming the section, the
     * logger and the wording, never the output.
     */
    static void holdsInEvent(
            List<String> section, String name, String level, String logger, String wording, Marker marker) {
        assertThat(section).as("%s: the section", name).isNotNull().isNotEmpty();
        List<List<String>> events = events(section, level, logger, wording);
        assertThat(events.isEmpty())
                .as(
                        "%s: no %s event of %s with \"%s\" (the child's output is not attached)",
                        name, level, logger, wording)
                .isFalse();
        for (List<String> event : events) {
            MarkerAssertions.holds(String.join("\n", event), marker);
        }
    }

    /**
     * M2.6e1: at least one event of {@code section} starts with {@code level}, is written by exactly {@code logger} and
     * holds {@code wording} on its first line; and the events TOGETHER hold {@code marker} by
     * {@link MarkerAssertions#holds} (at least one line with the marker, and every such line passing the survival check).
     * For the driver's and Hibernate's statement-level lines (rows B1 to B4 and R1, the server's message), where a
     * section's other statements (the transaction's own, a cast that returns no value) write the same line without the
     * values.
     */
    static void holdsInSomeEvent(
            List<String> section, String name, String level, String logger, String wording, Marker marker) {
        assertThat(section).as("%s: the section", name).isNotNull().isNotEmpty();
        List<List<String>> events = events(section, level, logger, wording);
        assertThat(events.isEmpty())
                .as(
                        "%s: no %s event of %s with \"%s\" (the child's output is not attached)",
                        name, level, logger, wording)
                .isFalse();
        MarkerAssertions.holds(
                String.join("\n", events.stream().flatMap(List::stream).toList()), marker);
    }

    /** The events of {@code section} whose first line has {@code level}, {@code logger} and {@code wording}. */
    static List<List<String>> events(List<String> section, String level, String logger, String wording) {
        List<List<String>> events = new ArrayList<>();
        String loggerField = "] " + logger + " - ";
        for (int i = 0; i < section.size(); i++) {
            String line = section.get(i);
            Matcher start = EVENT_START.matcher(line);
            if (start.find()
                    && start.group(1).equals(level)
                    && line.contains(loggerField)
                    && line.indexOf(wording) > line.indexOf(loggerField)) {
                List<String> event = new ArrayList<>();
                event.add(line);
                for (int j = i + 1; j < section.size(); j++) {
                    String next = section.get(j);
                    if (EVENT_START.matcher(next).find() || next.startsWith(UnprotectedControlMain.COUNT)) {
                        break;
                    }
                    event.add(next);
                }
                events.add(event);
            }
        }
        return events;
    }

    /** Rule (v): both lines of the harness event in the section, with their fixed wording and the marker. */
    static void holdsTheHarnessEvent(List<String> section, String name) {
        assertThat(section).as("%s: the section", name).isNotNull().isNotEmpty();
        holdsInEvent(
                section,
                name,
                "DEBUG",
                FloorProbe.SLF4J_LOGGER,
                FloorProbe.SLF4J_WORDING,
                SyntheticMarkers.FLOOR_PROBE);
        // A FINE record reaches logback through the bridge as DEBUG, under the java.util.logging logger's name.
        holdsInEvent(
                section, name, "DEBUG", FloorProbe.JUL_LOGGER, FloorProbe.JUL_WORDING, SyntheticMarkers.FLOOR_PROBE);
    }

    // ---- reading the child's output ----

    /** What is kept of the child's standard output: the lines of each section, in order, and whether it finished. */
    private record Kept(Map<String, List<String>> sections, boolean done) {}

    /**
     * Reads the child's standard output line by line and keeps only the lines between each section's begin and end
     * markers (the count lines are among them) and whether the done line came; nothing else is held.
     */
    private static Kept keep(Path stdout) throws IOException {
        Map<String, List<String>> sections = new LinkedHashMap<>();
        List<String> current = null;
        boolean done = false;
        try (BufferedReader reader = Files.newBufferedReader(stdout, StandardCharsets.ISO_8859_1)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith(UnprotectedControlMain.BEGIN)) {
                    current = new ArrayList<>();
                    sections.put(line.substring(UnprotectedControlMain.BEGIN.length()), current);
                } else if (line.startsWith(UnprotectedControlMain.END)) {
                    current = null;
                } else if (line.equals(UnprotectedControlMain.DONE)) {
                    done = true;
                } else if (current != null) {
                    current.add(line);
                }
            }
        }
        return new Kept(sections, done);
    }

    /** The section holds the count line {@code COUNT + text} exactly. */
    private static void assertCount(List<String> section, String text) {
        assertThat(section).as("the section of %s", text).isNotNull();
        assertThat(section.contains(UnprotectedControlMain.COUNT + text))
                .as("the count line \"%s\"", text)
                .isTrue();
    }

    /** The child's count line for {@code seam} in {@code name}: called at least once, injected exactly once. */
    private static void assertInjected(List<String> section, String name, Seam seam) {
        assertInjectedTimes(section, name, seam, 1);
    }

    /**
     * The child's count line for {@code seam} in {@code name}: called at least once, injected exactly {@code times}
     * times (M2.6d2: the release's two {@code clearWarnings()} failures).
     */
    private static void assertInjectedTimes(List<String> section, String name, Seam seam, int times) {
        assertThat(section).as("%s: the section", name).isNotNull();
        for (String line : section) {
            Matcher matcher = COUNT.matcher(line);
            if (matcher.matches()
                    && matcher.group(1).equals(name)
                    && matcher.group(2).equals(seam.name())) {
                assertThat(Integer.parseInt(matcher.group(3)))
                        .as("%s: %s calls", name, seam)
                        .isPositive();
                assertThat(Integer.parseInt(matcher.group(4)))
                        .as("%s: %s injections", name, seam)
                        .isEqualTo(times);
                return;
            }
        }
        throw new AssertionError(name + ": no count line for " + seam);
    }
}
