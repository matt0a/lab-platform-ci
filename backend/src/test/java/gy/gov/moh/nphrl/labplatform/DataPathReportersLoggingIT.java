package gy.gov.moh.nphrl.labplatform;

import static gy.gov.moh.nphrl.labplatform.DataPathSeams.CAST_TO_INTEGER;
import static gy.gov.moh.nphrl.labplatform.DataPathSeams.CAST_TO_TEXT;
import static gy.gov.moh.nphrl.labplatform.DataPathSeams.CAST_TO_UUID;
import static gy.gov.moh.nphrl.labplatform.DataPathSeams.CONNECTION_FAILURE;
import static gy.gov.moh.nphrl.labplatform.DataPathSeams.INTERNAL_ERROR;
import static gy.gov.moh.nphrl.labplatform.DataPathSeams.INVALID_TEXT;
import static gy.gov.moh.nphrl.labplatform.DataPathSeams.WARNING;
import static gy.gov.moh.nphrl.labplatform.TransactionSeams.sqlException;
import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import com.zaxxer.hikari.HikariDataSource;
import gy.gov.moh.nphrl.labplatform.FailingDataSource.Seam;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers;
import jakarta.persistence.EntityManagerFactory;
import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The reporters, one by one: the data path (main-application plan M2.6e with Amendment 13, correction 6, step M2.6e1:
 * cases 7 to 11, rows B1 to B4 and R1; review unit M2-U2b), on M2.6d1's harness: the whole application with
 * {@link FailingDataSource} below its pool, the library loggers at TRACE from the start, one {@link ReporterWindow} per
 * case. The seams are {@link DataPathSeams}; the control sections 7, 8, 9-Hibernate, 9, 10a to 10d and 11 of
 * {@code UnprotectedControlIT} (same step) run the same seams without the protections. The values are
 * {@link SyntheticMarkers#REPORTER_VALUES}, always BOUND as a parameter, never in the SQL text.
 *
 * <p><b>Every window</b> asserts the harness event of rule (v) ({@link ReporterWindow#read}), no value
 * ({@code MarkerAssertions.lacks} with {@link SyntheticMarkers#REPORTER_VALUES}), no library line below INFO, the
 * wordings of the lines that print bound or returned values absent ({@value #FE_BIND}, {@value #BINDING_PARAMETER},
 * {@value #SETTING_PARAMETER}, {@value #RELEASING_STATEMENT}, {@value #CLOSING_STATEMENT}, {@value #EXTRACTED_VALUE};
 * rows B1 to B4 and R1, whose controls are section 11's), and the application's state.
 *
 * <p><b>The rows of correction 6's classification for these cases, and where each is asserted.</b>
 *
 * <ul>
 *   <li>Case 7: HikariCP 7.0.2's {@code ProxyConnection} WARN {@value #MARKED_AS_BROKEN} with the {@code SQLException}
 *       attached: present, no value (the appender). The bound values: B3 (Spring sets the parameter before
 *       {@code execute}, where the failure is injected); not B1 (the injected failure is thrown at {@code execute}
 *       before the call reaches the driver, so no Bind is sent). Checked from the sources: the eviction that follows
 *       writes {@code Closing connection …: (connection is broken)} at DEBUG ({@code PoolBase.quietlyCloseConnection},
 *       line 141) with no exception.
 *   <li>Case 8, Hibernate: the driver's message on {@code org.hibernate.orm.jdbc.error} (WARN, text rule (a)): the code
 *       line present, {@value #DATABASE_MESSAGE_WITHHELD} present; {@code logExceptions}' DEBUG line (Hibernate 7.4.13
 *       lines 149-150, the preamble {@value #JDBC_EXCEPTION_EXECUTING} with the {@code SQLException} attached; the
 *       floor, the pin of {@code org.hibernate.orm.jdbc.error} and the appender) absent; {@code TransactionTemplate}'s
 *       DEBUG line 163 with the query's exception attached (the floor, its pin and the appender) absent; pgjdbc's
 *       {@value #BE_ERROR_MESSAGE} (the server's message; the floor) absent. Bound values: B1, B2, B4.
 *   <li>Case 8, {@code JdbcClient}: {@value #BE_ERROR_MESSAGE} absent (pointer to section 8: the server's error for the
 *       same cast of the same value). The exception translator's path is <b>"(ii) no emitter"</b>, for that path only.
 *       Evidence, asserted: the caller's exception carries SQLSTATE {@value DataPathSeams#INVALID_TEXT}. Source
 *       (spring-jdbc 7.0.10, read for this step): {@code JdbcTemplate.execute}'s catch (lines 674-689) calls
 *       {@code handleWarnings(ps, ex)} (line 681), which fetches and logs warnings only when its DEBUG is on and none was
 *       raised here, closes, releases and throws {@code translateException} (lines 1548-1551), which does not log;
 *       {@code SQLExceptionSubclassTranslator} does not log; its fallback {@code SQLStateSQLExceptionTranslator} logs
 *       at DEBUG only the SQL state's class and value (lines 130-131), no message. It would emit if a root
 *       {@code sql-error-codes.xml}, an explicit translator or a custom mapping were configured. The branch runs
 *       outside a transaction, so no {@code TransactionTemplate} line. Bound values: B1, B3.
 *   <li>Case 9, Hibernate: the warning's message on {@code org.hibernate.orm.jdbc.warn} (WARN, text rule (b)): the code
 *       line and {@value #DATABASE_MESSAGE_WITHHELD} present; {@code StandardWarningHandler.prepare}'s DEBUG line
 *       ({@value #SQL_WARNING}, lines 244-245, the {@code SQLWarning} attached; the floor and the appender) absent.
 *       Hibernate reads a connection's warnings at release because {@code hibernate.jdbc.log.warnings} defaults to
 *       true for PostgreSQL. Bound values: B1, B2, B4; returned values: R1.
 *   <li>Case 9, {@code JdbcClient}: {@code JdbcTemplate} asks for warnings only when its DEBUG is on (lines
 *       1511-1520), which the floor refuses: {@code getWarnings()} called ZERO times, {@value #SQL_WARNING_IGNORED}
 *       absent (the floor). Bound values: B1, B3.
 *   <li>Cases 10a to 10d, the four swallowed failures (the floor; silent on purpose): (a) Hibernate's registry lines
 *       {@value #UNABLE_RESULT_SET} and {@value #UNABLE_STATEMENT} (DEBUG, the exception's message as TEXT); (b)
 *       {@code JdbcUtils}' {@value #CLOSE_RESULT_SET} and {@value #CLOSE_STATEMENT} (TRACE, attached); (c)
 *       {@code DataSourceUtils}' {@value #CLOSE_CONNECTION} (DEBUG, attached); (d) {@value #RESET_CONNECTION} (DEBUG,
 *       attached). Bound values: 10a B1, B2, B4; 10b to 10d B1, B3; returned values (10a): R1.
 *   <li>Case 11: no line from {@code org.postgresql}, {@code org.hibernate.orm.jdbc.bind},
 *       {@code org.hibernate.orm.resource.registry} or {@code org.hibernate.orm.jdbc.extract} (the floor and the pins);
 *       the wordings of B1 to B4 and R1 absent (controls: section 11, its Hibernate query and its {@code JdbcClient}
 *       query). Its failing Hibernate query: the code line and {@value #DATABASE_MESSAGE_WITHHELD} present, the DEBUG
 *       wordings and {@value #BE_ERROR_MESSAGE} absent (pointers to section 8's assertions: the same cast of the same
 *       text, so the same server error and the same converted exception).
 * </ul>
 *
 * <p><b>The read path of a successful query, checked for further carriers (correction 6).</b> Hibernate 7.4.13:
 * {@code TupleResultAssembler}'s {@code Extracted JDBC value} line is "(ii) not on this path" (only a {@code SqlTuple}
 * selection creates one; the query's result is asserted); the registry's result-set lines print the result set as class
 * and identity, its {@code Registering statement} line runs before binding, the statement logs print the SQL with
 * placeholders, and the sessions hold no entity: no carrier. spring-jdbc 7.0.10 (read for this step, before its first
 * test): {@code SingleColumnRowMapper.mapRow} (line 118) and {@code RowMapperResultSetExtractor.extractData} (line 106)
 * have no logger; {@code JdbcUtils.getResultSetValue} returns {@code rs.getString(index)} for a {@code String} (line
 * 162) without logging, and its DEBUG lines (232, 236) concern other requested types and carry no value: no carrier, no
 * row R2.
 */
@SpringBootTest(
        properties = {
            "logging.level.root=TRACE",
            "logging.level.org.springframework=TRACE",
            "logging.level.org.hibernate=TRACE",
            "logging.level.com.zaxxer.hikari=TRACE",
            "logging.level.org.postgresql=TRACE",
            "logging.level.org.apache=TRACE"
        })
@Import({TestcontainersConfiguration.class, FailingDataSource.Wiring.class})
@ExtendWith(OutputCaptureExtension.class)
@DirtiesContext
class DataPathReportersLoggingIT {

    static final String HIKARI_PROXY_CONNECTION = "com.zaxxer.hikari.pool.ProxyConnection";
    static final String HIBERNATE_JDBC_ERROR = "org.hibernate.orm.jdbc.error";
    static final String HIBERNATE_JDBC_WARN = "org.hibernate.orm.jdbc.warn";
    static final String HIBERNATE_BIND = "org.hibernate.orm.jdbc.bind";
    static final String HIBERNATE_EXTRACT = "org.hibernate.orm.jdbc.extract";
    static final String HIBERNATE_REGISTRY = "org.hibernate.orm.resource.registry";
    static final String JDBC_TEMPLATE = "org.springframework.jdbc.core.JdbcTemplate";
    static final String JDBC_UTILS = "org.springframework.jdbc.support.JdbcUtils";
    static final String DATA_SOURCE_UTILS = "org.springframework.jdbc.datasource.DataSourceUtils";
    static final String TRANSACTION_TEMPLATE = "org.springframework.transaction.support.TransactionTemplate";
    static final String POSTGRESQL = "org.postgresql";

    static final String MARKED_AS_BROKEN = "marked as broken because of SQLSTATE(" + CONNECTION_FAILURE + ")";
    static final String DATABASE_MESSAGE_WITHHELD = "[database message withheld]";
    static final String WITHHELD = "[message withheld";
    static final String JDBC_EXCEPTION_EXECUTING = "JDBC exception executing SQL";
    static final String ROLLBACK_ON_APPLICATION_EXCEPTION = "Initiating transaction rollback on application exception";
    static final String BE_ERROR_MESSAGE = "<=BE ErrorMessage";
    static final String SQL_WARNING = "SQL Warning";
    static final String SQL_WARNING_IGNORED = "SQLWarning ignored";
    static final String UNABLE_RESULT_SET = "Unable to release JDBC result set";
    static final String UNABLE_STATEMENT = "Unable to release JDBC statement";
    static final String CLOSE_RESULT_SET = "Could not close JDBC ResultSet";
    static final String CLOSE_STATEMENT = "Could not close JDBC Statement";
    static final String CLOSE_CONNECTION = "Could not close JDBC Connection";
    static final String RESET_CONNECTION = "Could not reset JDBC Connection after transaction";

    /** Row B1: pgjdbc 42.7.14, {@code QueryExecutorImpl.sendBind}, lines 1844-1852 (FINEST). */
    static final String FE_BIND = " FE=> Bind(";
    /** Row B2: Hibernate 7.4.13, {@code JdbcBindingLogging.logBinding} (TRACE). */
    static final String BINDING_PARAMETER = "binding parameter (";
    /** Row B3: spring-jdbc 7.0.10, {@code StatementCreatorUtils.setParameterValueInternal}, lines 230-234 (TRACE). */
    static final String SETTING_PARAMETER = "Setting SQL statement parameter value";
    /** Row B4: Hibernate 7.4.13, {@code ResourceRegistryLogger}, HHH10002503 (TRACE). */
    static final String RELEASING_STATEMENT = "Releasing statement [";
    /** Row B4: HHH10002506 (TRACE). */
    static final String CLOSING_STATEMENT = "Closing prepared statement [";
    /** Row R1: Hibernate 7.4.13, {@code JdbcExtractingLogging.logExtracted}, lines 22-31 (TRACE). */
    static final String EXTRACTED_VALUE = "extracted value (";

    @Autowired
    private FailingDataSource.Control control;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Autowired
    private JdbcClient jdbc;

    @BeforeEach
    void startClean() throws SQLException {
        assertThat(dataSource.unwrap(HikariDataSource.class).getDataSource())
                .as("the pool's connections come from the failing data source")
                .isInstanceOf(FailingDataSource.class);
        TransactionSeams.createProbeTable(jdbc);
        control.reset();
        assertNoTransactionLeft();
    }

    @AfterEach
    void releaseTheHarness() {
        ReporterWindow.detachAll();
        control.release();
    }

    @AfterAll
    static void putTheLevelsBack() {
        ReporterWindow.restoreLevels();
    }

    // ---- case 7 (E) ----

    @Test
    void case7ThePoolsReporterWhenAStatementFailsWithAConnectionFailure(CapturedOutput output) {
        control.fail(Seam.STATEMENT_EXECUTE, CONNECTION_FAILURE, 1);

        Throwable thrown;
        ReporterWindow.Closed closed;
        try (ReporterWindow window = ReporterWindow.open(output, "case 7")) {
            thrown = DataPathSeams.caught(() -> DataPathSeams.jdbcQuery(jdbc, CAST_TO_TEXT));
            closed = window.read();
        }

        assertThat(control.injections(Seam.STATEMENT_EXECUTE)).as("the seam").isOne();
        assertThat((Throwable) sqlException(thrown, CONNECTION_FAILURE))
                .as("the caller's failure")
                .isNotNull();
        // The appender's row: the pool's WARN line, the SQLException attached by its class name only.
        assertThat(closed.hasReporterLine(HIKARI_PROXY_CONNECTION, Level.WARN, MARKED_AS_BROKEN))
                .as("the reporter's own event: an exception attached, every message of it withheld")
                .anyMatch(ReporterWindow.Event::messagesWithheld);
        closed.hasText(WITHHELD);
        holdsNoDataPathLine(closed);
        closed.holdsNoValue(SyntheticMarkers.REPORTER_VALUES).holdsNoLibraryLineBelowInfo();
        // The state: the pool hands out a working connection again.
        assertThat(jdbc.sql("SELECT 1").query(Integer.class).single()).isOne();
    }

    // ---- case 8 (R) ----

    @Test
    void case8TheServerRefusesAValueThroughHibernate(CapturedOutput output) {
        Throwable toUuid;
        Throwable toInteger;
        ReporterWindow.Closed closed;
        try (ReporterWindow window = ReporterWindow.open(output, "case 8 Hibernate")) {
            toUuid = DataPathSeams.caught(
                    () -> DataPathSeams.hibernateQuery(transactionManager, entityManagerFactory, CAST_TO_UUID));
            toInteger = DataPathSeams.caught(
                    () -> DataPathSeams.hibernateQuery(transactionManager, entityManagerFactory, CAST_TO_INTEGER));
            closed = window.read();
        }

        assertThat((Throwable) sqlException(toUuid, INVALID_TEXT))
                .as("the uuid cast ran and failed")
                .isNotNull();
        assertThat((Throwable) sqlException(toInteger, INVALID_TEXT))
                .as("the integer cast ran and failed")
                .isNotNull();
        assertHibernatesErrorLines(closed);
        holdsNoDataPathLine(closed);
        closed.holdsNoValue(SyntheticMarkers.REPORTER_VALUES).holdsNoLibraryLineBelowInfo();
        assertNoTransactionLeft();
    }

    /** "(ii) no emitter" for the translator's path (see the class comment); the server's message absent. */
    @Test
    void case8TheServerRefusesAValueThroughJdbcClient(CapturedOutput output) {
        Throwable toUuid;
        Throwable toInteger;
        ReporterWindow.Closed closed;
        try (ReporterWindow window = ReporterWindow.open(output, "case 8 JdbcClient")) {
            toUuid = DataPathSeams.caught(() -> DataPathSeams.jdbcQuery(jdbc, CAST_TO_UUID));
            toInteger = DataPathSeams.caught(() -> DataPathSeams.jdbcQuery(jdbc, CAST_TO_INTEGER));
            closed = window.read();
        }

        assertThat((Throwable) sqlException(toUuid, INVALID_TEXT))
                .as("the uuid cast ran and failed")
                .isNotNull();
        assertThat((Throwable) sqlException(toInteger, INVALID_TEXT))
                .as("the integer cast ran and failed")
                .isNotNull();
        closed.hasNoText(BE_ERROR_MESSAGE).hasNoText(SQL_WARNING_IGNORED);
        holdsNoDataPathLine(closed);
        closed.holdsNoValue(SyntheticMarkers.REPORTER_VALUES).holdsNoLibraryLineBelowInfo();
        assertNoTransactionLeft();
    }

    // ---- case 9 ----

    /**
     * (E) Hibernate reads a CONNECTION's warnings when it releases the connection
     * ({@code LogicalConnectionManagedImpl.release}, line 203, {@code SqlExceptionHelper.logAndClearWarnings}), so the
     * warning is injected on the connection.
     */
    @Test
    void case9AWarningThroughHibernate(CapturedOutput output) {
        control.warn(Seam.CONNECTION_GET_WARNINGS, WARNING);

        Object result;
        ReporterWindow.Closed closed;
        try (ReporterWindow window = ReporterWindow.open(output, "case 9 Hibernate")) {
            result = DataPathSeams.hibernateQuery(transactionManager, entityManagerFactory, CAST_TO_TEXT);
            closed = window.read();
        }

        assertThat(SyntheticMarkers.matches(SyntheticMarkers.REPORTER_VALUES, String.valueOf(result)))
                .as("the statement ran and returned the bound text")
                .isTrue();
        assertThat(control.injections(Seam.CONNECTION_GET_WARNINGS))
                .as("the warning was handed over")
                .isOne();
        // Text rule (b): the code line and the withheld message; the floor: prepare's DEBUG line.
        closed.hasReporterLine(HIBERNATE_JDBC_WARN, Level.WARN, "HHH000247: ErrorCode: 0, SQLState: " + WARNING);
        closed.hasReporterLine(HIBERNATE_JDBC_WARN, Level.WARN, DATABASE_MESSAGE_WITHHELD);
        closed.hasNoLine(HIBERNATE_JDBC_WARN, SQL_WARNING);
        holdsNoDataPathLine(closed);
        closed.holdsNoValue(SyntheticMarkers.REPORTER_VALUES).holdsNoLibraryLineBelowInfo();
        assertNoTransactionLeft();
    }

    /**
     * (S) {@code JdbcTemplate} asks a statement for its warnings only when its DEBUG is on, which the floor refuses: the
     * statement runs and {@code getWarnings()} is called ZERO times, so no {@code SQLWarning ignored} line can exist.
     */
    @Test
    void case9AWarningThroughJdbcClientIsNeverFetched(CapturedOutput output) {
        control.warn(Seam.STATEMENT_GET_WARNINGS, WARNING);

        String result;
        ReporterWindow.Closed closed;
        try (ReporterWindow window = ReporterWindow.open(output, "case 9 JdbcClient")) {
            result = DataPathSeams.jdbcQuery(jdbc, CAST_TO_TEXT);
            closed = window.read();
        }

        assertThat(SyntheticMarkers.matches(SyntheticMarkers.REPORTER_VALUES, result))
                .as("the statement ran and returned the bound text")
                .isTrue();
        assertThat(control.calls(Seam.STATEMENT_GET_WARNINGS))
                .as("getWarnings() calls")
                .isZero();
        assertThat(control.injections(Seam.STATEMENT_GET_WARNINGS)).isZero();
        closed.hasNoLine(JDBC_TEMPLATE, SQL_WARNING_IGNORED);
        holdsNoDataPathLine(closed);
        closed.holdsNoValue(SyntheticMarkers.REPORTER_VALUES).holdsNoLibraryLineBelowInfo();
    }

    // ---- case 10 (S), each silent on purpose (Amendment 13's paragraph that amends Amendment 11, Change 7) ----

    /** (a) {@code ResultSet.close()} and {@code Statement.close()} fail after a Hibernate query that bound the values. */
    @Test
    void case10aFailedClosesAfterAHibernateQueryAreSilent(CapturedOutput output) {
        control.fail(Seam.RESULT_SET_CLOSE, INTERNAL_ERROR, 1);
        control.fail(Seam.STATEMENT_CLOSE, INTERNAL_ERROR, 1);

        Object result;
        ReporterWindow.Closed closed;
        try (ReporterWindow window = ReporterWindow.open(output, "case 10a")) {
            result = DataPathSeams.hibernateQuery(transactionManager, entityManagerFactory, CAST_TO_TEXT);
            closed = window.read();
        }

        assertThat(SyntheticMarkers.matches(SyntheticMarkers.REPORTER_VALUES, String.valueOf(result)))
                .as("the query's result")
                .isTrue();
        assertThat(control.injections(Seam.RESULT_SET_CLOSE))
                .as("ResultSet.close()")
                .isOne();
        assertThat(control.injections(Seam.STATEMENT_CLOSE))
                .as("Statement.close()")
                .isOne();
        closed.hasNoLine(HIBERNATE_REGISTRY, UNABLE_RESULT_SET)
                .hasNoLine(HIBERNATE_REGISTRY, UNABLE_STATEMENT)
                .hasNoLineFromAnyLoggerUnder(HIBERNATE_REGISTRY);
        holdsNoDataPathLine(closed);
        closed.holdsNoValue(SyntheticMarkers.REPORTER_VALUES).holdsNoLibraryLineBelowInfo();
        assertNoTransactionLeft();
    }

    /** (b) The same after a {@code JdbcClient} query. */
    @Test
    void case10bFailedClosesAfterAJdbcClientQueryAreSilent(CapturedOutput output) {
        control.fail(Seam.RESULT_SET_CLOSE, INTERNAL_ERROR, 1);
        control.fail(Seam.STATEMENT_CLOSE, INTERNAL_ERROR, 1);

        String result;
        ReporterWindow.Closed closed;
        try (ReporterWindow window = ReporterWindow.open(output, "case 10b")) {
            result = DataPathSeams.jdbcQuery(jdbc, CAST_TO_TEXT);
            closed = window.read();
        }

        assertThat(SyntheticMarkers.matches(SyntheticMarkers.REPORTER_VALUES, result))
                .as("the query's result")
                .isTrue();
        assertThat(control.injections(Seam.RESULT_SET_CLOSE))
                .as("ResultSet.close()")
                .isOne();
        assertThat(control.injections(Seam.STATEMENT_CLOSE))
                .as("Statement.close()")
                .isOne();
        closed.hasNoLine(JDBC_UTILS, CLOSE_RESULT_SET).hasNoLine(JDBC_UTILS, CLOSE_STATEMENT);
        holdsNoDataPathLine(closed);
        closed.holdsNoValue(SyntheticMarkers.REPORTER_VALUES).holdsNoLibraryLineBelowInfo();
    }

    /**
     * (c) {@code DataSourceUtils.releaseConnection} on the application's own path: a {@code JdbcClient} query outside a
     * transaction returns its borrowed connection, HikariCP 7.0.2's {@code ProxyConnection.close()} calls
     * {@code clearWarnings()} on the connection below it, which fails here, and rethrows; Spring logs
     * {@value #CLOSE_CONNECTION} at DEBUG.
     */
    @Test
    void case10cAFailedConnectionReleaseIsSilent(CapturedOutput output) {
        control.fail(Seam.CONNECTION_CLEAR_WARNINGS, INTERNAL_ERROR, 1);

        String result;
        ReporterWindow.Closed closed;
        try (ReporterWindow window = ReporterWindow.open(output, "case 10c")) {
            result = DataPathSeams.jdbcQuery(jdbc, CAST_TO_TEXT);
            closed = window.read();
        }

        assertThat(SyntheticMarkers.matches(SyntheticMarkers.REPORTER_VALUES, result))
                .as("the query's result")
                .isTrue();
        assertThat(control.injections(Seam.CONNECTION_CLEAR_WARNINGS))
                .as("the release's failure")
                .isOne();
        closed.hasNoLine(DATA_SOURCE_UTILS, CLOSE_CONNECTION);
        holdsNoDataPathLine(closed);
        closed.holdsNoValue(SyntheticMarkers.REPORTER_VALUES).holdsNoLibraryLineBelowInfo();
        assertThat(jdbc.sql("SELECT 1").query(Integer.class).single()).isOne();
    }

    /**
     * (d) {@code DataSourceUtils.resetConnectionAfterTransaction} on the application's own path: a read-only transaction
     * of the application's transaction manager, whose reset ({@code setReadOnly(false)}) fails here.
     */
    @Test
    void case10dAFailedConnectionResetIsSilent(CapturedOutput output) {
        control.fail(Seam.CONNECTION_SET_READ_ONLY_FALSE, INTERNAL_ERROR, 1);

        String result;
        ReporterWindow.Closed closed;
        try (ReporterWindow window = ReporterWindow.open(output, "case 10d")) {
            result = DataPathSeams.readOnlyJdbcQuery(transactionManager, jdbc, CAST_TO_TEXT);
            closed = window.read();
        }

        assertThat(SyntheticMarkers.matches(SyntheticMarkers.REPORTER_VALUES, result))
                .as("the query's result")
                .isTrue();
        assertThat(control.injections(Seam.CONNECTION_SET_READ_ONLY_FALSE))
                .as("the reset's failure")
                .isOne();
        closed.hasNoLine(DATA_SOURCE_UTILS, RESET_CONNECTION);
        holdsNoDataPathLine(closed);
        closed.holdsNoValue(SyntheticMarkers.REPORTER_VALUES).holdsNoLibraryLineBelowInfo();
        assertNoTransactionLeft();
        // The state: no connection was left read-only; a write in a new transaction succeeds.
        UUID ref = UUID.randomUUID();
        new TransactionTemplate(transactionManager)
                .executeWithoutResult(status -> TransactionSeams.insertProbe(jdbc, ref));
        assertThat(TransactionSeams.probeExists(jdbc, ref)).isTrue();
    }

    // ---- case 11 (S) ----

    @Test
    void case11BoundAndReturnedValuesLeaveNoDriverBindRegistryOrExtractLine(CapturedOutput output) {
        Object throughHibernate;
        Throwable failingThroughHibernate;
        String throughJdbcClient;
        Throwable failingThroughJdbcClient;
        ReporterWindow.Closed closed;
        try (ReporterWindow window = ReporterWindow.open(output, "case 11")) {
            throughHibernate = DataPathSeams.hibernateQuery(transactionManager, entityManagerFactory, CAST_TO_TEXT);
            failingThroughHibernate = DataPathSeams.caught(
                    () -> DataPathSeams.hibernateQuery(transactionManager, entityManagerFactory, CAST_TO_UUID));
            throughJdbcClient = DataPathSeams.jdbcQuery(jdbc, CAST_TO_TEXT);
            failingThroughJdbcClient = DataPathSeams.caught(() -> DataPathSeams.jdbcQuery(jdbc, CAST_TO_INTEGER));
            closed = window.read();
        }

        assertThat(SyntheticMarkers.matches(SyntheticMarkers.REPORTER_VALUES, String.valueOf(throughHibernate)))
                .as("the Hibernate statement ran and returned the bound text")
                .isTrue();
        assertThat(SyntheticMarkers.matches(SyntheticMarkers.REPORTER_VALUES, throughJdbcClient))
                .as("the JdbcClient statement ran and returned the bound text")
                .isTrue();
        assertThat((Throwable) sqlException(failingThroughHibernate, INVALID_TEXT))
                .isNotNull();
        assertThat((Throwable) sqlException(failingThroughJdbcClient, INVALID_TEXT))
                .isNotNull();
        closed.hasNoLineFromAnyLoggerUnder(POSTGRESQL)
                .hasNoLineFromAnyLoggerUnder(HIBERNATE_BIND)
                .hasNoLineFromAnyLoggerUnder(HIBERNATE_REGISTRY)
                .hasNoLineFromAnyLoggerUnder(HIBERNATE_EXTRACT);
        // The failing Hibernate query: pointers to section 8's assertions.
        assertHibernatesErrorLines(closed);
        holdsNoDataPathLine(closed);
        closed.holdsNoValue(SyntheticMarkers.REPORTER_VALUES).holdsNoLibraryLineBelowInfo();
        assertNoTransactionLeft();
    }

    // ---- helpers ----

    /**
     * Rows B1 to B4 and R1 in every data-path window: the wordings of the lines that print a bound or a returned value
     * absent (their controls are section 11's, B4's two lines included); no event of {@code org.postgresql} or of
     * R1's logger {@code org.hibernate.orm.jdbc.extract}; and pgjdbc's server-message line.
     */
    private static void holdsNoDataPathLine(ReporterWindow.Closed closed) {
        closed.hasNoText(FE_BIND)
                .hasNoText(BINDING_PARAMETER)
                .hasNoText(SETTING_PARAMETER)
                .hasNoText(RELEASING_STATEMENT)
                .hasNoText(CLOSING_STATEMENT)
                .hasNoText(EXTRACTED_VALUE)
                .hasNoText(BE_ERROR_MESSAGE)
                .hasNoLineFromAnyLoggerUnder(POSTGRESQL)
                // R1's logger as well as its wording, in every window (code review of M2-U2b, second reader: the plan
                // names it for case 11; cases 9-Hibernate and 10a run Hibernate queries that return a value too).
                .hasNoLineFromAnyLoggerUnder(HIBERNATE_EXTRACT);
    }

    /**
     * A failing Hibernate query's lines (case 8, and case 11's failing query): the code line and the withheld message
     * on {@code org.hibernate.orm.jdbc.error} (text rule (a)); {@code logExceptions}' DEBUG preamble and
     * {@code TransactionTemplate}'s DEBUG line 163 absent (the floor).
     */
    private static void assertHibernatesErrorLines(ReporterWindow.Closed closed) {
        closed.hasReporterLine(HIBERNATE_JDBC_ERROR, Level.WARN, "HHH000247: ErrorCode: 0, SQLState: " + INVALID_TEXT);
        closed.hasReporterLine(HIBERNATE_JDBC_ERROR, Level.WARN, DATABASE_MESSAGE_WITHHELD);
        closed.hasNoLine(HIBERNATE_JDBC_ERROR, JDBC_EXCEPTION_EXECUTING)
                .hasNoText(JDBC_EXCEPTION_EXECUTING)
                .hasNoLine(TRANSACTION_TEMPLATE, ROLLBACK_ON_APPLICATION_EXCEPTION);
    }

    private static void assertNoTransactionLeft() {
        assertThat(TransactionSynchronizationManager.getResourceMap()).isEmpty();
    }
}
