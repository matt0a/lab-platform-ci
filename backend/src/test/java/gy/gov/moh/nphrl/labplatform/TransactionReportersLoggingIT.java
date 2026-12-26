package gy.gov.moh.nphrl.labplatform;

import static gy.gov.moh.nphrl.labplatform.TransactionSeams.COMMIT_STATE;
import static gy.gov.moh.nphrl.labplatform.TransactionSeams.ROLLBACK_STATE;
import static gy.gov.moh.nphrl.labplatform.TransactionSeams.chain;
import static gy.gov.moh.nphrl.labplatform.TransactionSeams.sqlException;
import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import com.zaxxer.hikari.HikariDataSource;
import gy.gov.moh.nphrl.labplatform.FailingDataSource.Seam;
import gy.gov.moh.nphrl.labplatform.TransactionSeams.ControlledJpa;
import gy.gov.moh.nphrl.labplatform.TransactionSeams.ProbeService;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers;
import jakarta.persistence.PersistenceException;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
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
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The reporters, one by one: transactions (main-application plan M2.6d with Amendment 13, correction 6, step M2.6d1;
 * review unit M2-U2b). Each case drives one library reporter to its line with a failure whose message holds the three
 * synthetic values ({@link SyntheticMarkers#REPORTER_VALUES}), through a seam of {@link TransactionSeams}, and reads its
 * own {@link ReporterWindow}. The control sections 1, 2, 3, 3-real and 3a of {@code UnprotectedControlIT} (same step)
 * run the same seams without the protections.
 *
 * <p><b>The context.</b> The whole application on its own PostgreSQL 17 container, with {@link FailingDataSource}
 * given to its HikariCP pool (below HikariCP and Hibernate), started with the root logger and {@code
 * org.springframework}, {@code org.hibernate}, {@code com.zaxxer.hikari}, {@code org.postgresql} and {@code org.apache}
 * at TRACE by properties at the start (Hibernate keeps {@code isTraceEnabled()} in static fields). The context is closed
 * after the class and the levels put back, so no later test class inherits them.
 *
 * <p><b>Every window</b> asserts the harness event of rule (v) (counted, then absent: {@link ReporterWindow#read}),
 * that it holds none of the three values ({@code MarkerAssertions.lacks} with {@link SyntheticMarkers#REPORTER_VALUES},
 * the constant the control's {@code holds} uses) and no line below INFO from a logger outside the application, and that
 * the application's state is right. Then, by its KIND:
 *
 * <ul>
 *   <li><b>E (emitting):</b> the seam was hit (the injection counter, or the counted call of a test-controlled object)
 *       and the reporter's own line is in the window, by its logger name and fixed text, without the values.
 *   <li><b>S (suppressed):</b> the seam was hit and the reporter's line is absent, by its fixed wording, because it is
 *       below INFO; the unprotected control of the same step shows that the same seam does write that line, with the
 *       values, when the floor and the appender are taken away.
 * </ul>
 *
 * <p><b>The rows of correction 6's classification for these cases, and where each is asserted:</b>
 *
 * <ul>
 *   <li>Case 1: {@code TransactionTemplate}'s ERROR line (spring-tx 7.0.10, lines 168 and 173): present, the
 *       application's exception attached by class, no value (the appender); its DEBUG line 163,
 *       {@value #ROLLBACK_ON_APPLICATION_EXCEPTION}: absent (the floor; the logger is also pinned at INFO in
 *       {@code logback-spring.xml}).
 *   <li>Case 2: {@code TransactionInterceptor}'s ERROR line (lines 711 and 716): present, no value (the appender); the
 *       TRACE line 701-703, which concatenates the exception after {@value #AFTER_EXCEPTION}: absent (the floor). The
 *       commit branch's {@value #COMMIT_BRANCH} (lines 727 and 732) is <b>"(ii) not on this path"</b>: the case throws
 *       an {@code IllegalStateException} and the injected rollback seam is counted once (the rollback branch ran);
 *       {@code DefaultTransactionAttribute.rollbackOn} (lines 180-182) is true for every {@code RuntimeException} and
 *       {@code Error}, so {@code completeTransactionAfterThrowing} takes the rollback branch at line 705 and never the
 *       commit branch. It would emit for an exception the transaction's rule does not roll back on (a checked
 *       exception under the default rule). Its fixed wording is asserted absent.
 *   <li>Case 3, test-controlled: {@value #COMMIT_OVERRIDDEN} (line 969): present, the commit's exception attached by
 *       class, no value (the appender); {@value #ROLLBACK_AFTER_COMMIT_EXCEPTION} (line 957, DEBUG, written only when the
 *       transaction's {@code isDebug()}, which {@code getTransaction} takes from {@code logger.isDebugEnabled()} at
 *       begin): absent (the floor).
 *   <li>Case 3, real path: line 969 present with the {@code beforeCommit} exception attached, no value; line 957
 *       absent.
 *   <li>Case 3a: Hibernate 7.4.13's {@code HHH100038} ({@code AbstractLogicalConnectionImplementor.commitConnection},
 *       line 110, DEBUG, the rollback's failure attached): absent, by its id and wording (the floor); line 957: absent
 *       (the floor; correction 6 settles from the sources that it is REACHED on this path, and control section 3a
 *       asserts it with the values). Line 969 is <b>"(ii) no emitter on this path"</b>: the commit seam and the rollback
 *       seam are each counted once and the caller receives the commit's failure with the rollback's failure attached
 *       to it as suppressed (the evidence, asserted). Source: Hibernate's {@code commitConnection} makes the rollback
 *       attempt itself (lines 99-111) and leaves the transaction {@code FAILED_COMMIT}; {@code TransactionImpl.isActive()}
 *       is false for that status; spring-orm 7.0.10's {@code JpaTransactionManager.doRollback} rolls back only an
 *       active transaction (line 578), so it throws nothing and the catch at line 968 is not reached. It would emit if
 *       a later Hibernate left the transaction active after a failed commit. Its fixed wording is asserted absent.
 * </ul>
 *
 * <p><b>Test-controlled and real paths.</b> Case 3 is tested twice: on a {@code JpaTransactionManager} over objects the
 * test controls (TEST-CONTROLLED: with Hibernate, a physical commit failure does not reach line 969, see case 3a), and
 * on the application's own transaction manager, where a synchronization's {@code beforeCommit} throws (REAL PATH).
 *
 * <p><b>Checked, no carrier (correction 6's row "1 to 6, 3a").</b> {@code JpaTransactionManager}'s DEBUG lines
 * {@code Committing JPA transaction on EntityManager [<em>]} and {@code Rolling back JPA transaction on EntityManager
 * [<em>]} (spring-orm 7.0.10, lines 547 and 573) print the session's {@code toString()}, which at TRACE lists the
 * persistence context and the action queue (Hibernate 7.4.13, {@code SessionImpl.toString}, lines 1862-1880): entity
 * keys, never a field's value. These cases hold no entity in the session; the lines are refused by the floor anyway.
 *
 * <p><b>M2.6d2: cases 4 to 6</b> (seams in {@link TransactionCompletionSeams}; control sections 4, 5, 5-real, 5e,
 * 5e-real and 6 of {@code UnprotectedControlIT}, same step; the "no carrier" paragraph above covers them too):
 *
 * <ul>
 *   <li>Case 4: {@code TransactionSynchronizationUtils}' two ERROR lines (spring-tx 7.0.10, lines 141 and 205, the
 *       synchronization's exception attached): present, no value (the appender). Checked from the sources: that class
 *       logs only these two lines, and {@code AbstractPlatformTransactionManager}'s DEBUG lines on commit (lines
 *       789-892) carry no exception.
 *   <li>Case 5, test-controlled: {@value #RELEASE_ENTITY_MANAGER} ({@code EntityManagerFactoryUtils.closeEntityManager},
 *       spring-orm 7.0.10 line 539), the close's exception attached: present, no value (the appender).
 *   <li>Case 5, real path (a failed begin): the same line 539 with Hibernate's release exception attached: present,
 *       no value (the appender). Hibernate 7.4.13's {@value #COULD_NOT_CLEAR_WARNINGS} ({@code HHH000249},
 *       {@code SqlExceptionHelper.handleAndClearWarnings}, line 321, DEBUG on {@code org.hibernate.orm.jdbc.warn}, the
 *       {@code clearWarnings()} failure attached): absent by its wording (the floor). {@code logExceptions}' WARN lines
 *       on {@code org.hibernate.orm.jdbc.error} (lines 143-144): the code line present and the message withheld (text
 *       rule (a)); its DEBUG line (lines 149-150, the preamble {@value #RELEASE_PREAMBLE} with the exception attached):
 *       absent by its wording (the floor; that logger is also pinned at INFO in {@code logback-spring.xml}).
 *   <li>Case 5, both failed-begin variants: {@value #ROLLBACK_AFTER_FAILED_BEGIN}
 *       ({@code JpaTransactionManager.closeEntityManagerAfterFailedBegin}, line 500, DEBUG) is <b>"(ii) not on this
 *       path"</b>. Evidence, asserted: the begin seam counted once (real path) or the controlled {@code begin()} counted
 *       with its failure (test-controlled), and the caller receives a {@code CannotCreateTransactionException}. Source:
 *       the line is written only if {@code em.getTransaction().isActive()} (line 495); after a failed begin, Hibernate
 *       never sets the status {@code ACTIVE} ({@code AbstractLogicalConnectionImplementor.begin}, line 72, follows the
 *       {@code setAutoCommit(false)} that failed), and the controlled transaction reports {@code isActive} false until a
 *       begin succeeds ({@code TransactionSeams.ControlledJpa}). It would emit if a failed begin left the transaction
 *       active. Its fixed wording is asserted absent.
 *   <li>Case 5 (entity handler), test-controlled: {@value #CLOSE_ENTITY_HANDLER}
 *       ({@code EntityManagerFactoryUtils.closeEntityHandler}, line 556, reached at every transaction's end through
 *       {@code EntityManagerHolder.closeAll}, lines 116-117, from {@code JpaTransactionManager.doCleanupAfterCompletion},
 *       line 641), the close's exception attached: present, no value (the appender). Another reporter method than line
 *       539, so another control section (5e).
 *   <li>Case 5 (entity handler), real path: the same line 556 with Hibernate's release exception attached: present, no
 *       value (the appender); Hibernate's lines as on case 5's real path (the code line present, the message withheld,
 *       the DEBUG wordings absent). Its control is section 5e-real for line 556; for Hibernate's lines it points to
 *       section 5-real (the same reporters and lines, the same carrier: the injected {@code clearWarnings()} failure,
 *       the same seam and message; the same route and settings).
 *   <li>Case 6 (DORMANT in production): {@value #RELEASE_JDBC_CONNECTION} ({@code JpaTransactionManager}, line 631), the
 *       dialect's exception attached: present, no value (the appender).
 * </ul>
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
@Import({TestcontainersConfiguration.class, FailingDataSource.Wiring.class, TransactionSeams.Probes.class})
@ExtendWith(OutputCaptureExtension.class)
@DirtiesContext
class TransactionReportersLoggingIT {

    static final String TRANSACTION_TEMPLATE = "org.springframework.transaction.support.TransactionTemplate";
    static final String TRANSACTION_INTERCEPTOR = "org.springframework.transaction.interceptor.TransactionInterceptor";
    static final String JPA_TRANSACTION_MANAGER = "org.springframework.orm.jpa.JpaTransactionManager";
    static final String HIBERNATE_JDBC = "org.hibernate.orm.jdbc";

    /** spring-tx 7.0.10, {@code TransactionTemplate} lines 168 and 173; {@code TransactionAspectSupport} 711 and 716. */
    static final String APPLICATION_OVERRIDDEN = "Application exception overridden by rollback exception";

    /** spring-tx 7.0.10, {@code TransactionTemplate.rollbackOnException}, line 163 (DEBUG). */
    static final String ROLLBACK_ON_APPLICATION_EXCEPTION = "Initiating transaction rollback on application exception";

    /** spring-tx 7.0.10, {@code TransactionAspectSupport.completeTransactionAfterThrowing}, lines 701-703 (TRACE). */
    static final String AFTER_EXCEPTION = "after exception: ";

    /** spring-tx 7.0.10, {@code TransactionAspectSupport}, lines 727 and 732: the commit branch. */
    static final String COMMIT_BRANCH = "Application exception overridden by commit exception";

    /** spring-tx 7.0.10, {@code AbstractPlatformTransactionManager.doRollbackOnCommitException}, line 969 (ERROR). */
    static final String COMMIT_OVERRIDDEN = "Commit exception overridden by rollback exception";

    /** spring-tx 7.0.10, {@code AbstractPlatformTransactionManager.doRollbackOnCommitException}, line 957 (DEBUG). */
    static final String ROLLBACK_AFTER_COMMIT_EXCEPTION = "Initiating transaction rollback after commit exception";

    /** Hibernate 7.4.13, {@code JdbcLogging.encounteredFailureRollingBackFailedCommit} (DEBUG). */
    static final String HHH100038 = "HHH100038";

    static final String FAILED_COMMIT_ROLLBACK = "Encountered failure rolling back failed commit";

    /** The appender's text in place of every throwable's message (M2.6a). */
    static final String WITHHELD = "[message withheld";

    // ---- M2.6d2's loggers and wordings ----

    static final String SYNCHRONIZATION_UTILS =
            "org.springframework.transaction.support.TransactionSynchronizationUtils";
    static final String ENTITY_MANAGER_FACTORY_UTILS = "org.springframework.orm.jpa.EntityManagerFactoryUtils";
    static final String HIBERNATE_JDBC_ERROR = "org.hibernate.orm.jdbc.error";
    static final String HIBERNATE_JDBC_WARN = "org.hibernate.orm.jdbc.warn";

    /** spring-tx 7.0.10, {@code TransactionSynchronizationUtils}, line 205 (ERROR). */
    static final String AFTER_COMPLETION_THREW = "TransactionSynchronization.afterCompletion threw exception";

    /** spring-tx 7.0.10, {@code TransactionSynchronizationUtils}, line 141 (ERROR). */
    static final String BEFORE_COMPLETION_THREW = "TransactionSynchronization.beforeCompletion threw exception";

    /** spring-orm 7.0.10, {@code EntityManagerFactoryUtils.closeEntityManager}, line 539 (ERROR). */
    static final String RELEASE_ENTITY_MANAGER = "Failed to release JPA EntityManager";

    /** spring-orm 7.0.10, {@code EntityManagerFactoryUtils.closeEntityHandler}, line 556 (ERROR). */
    static final String CLOSE_ENTITY_HANDLER = "Failed to close JPA EntityHandler";

    /** spring-orm 7.0.10, {@code JpaTransactionManager.doCleanupAfterCompletion}, line 631 (ERROR). */
    static final String RELEASE_JDBC_CONNECTION = "Failed to release JDBC connection after transaction";

    /** spring-orm 7.0.10, {@code JpaTransactionManager.closeEntityManagerAfterFailedBegin}, line 500 (DEBUG). */
    static final String ROLLBACK_AFTER_FAILED_BEGIN = "Could not rollback EntityManager after failed transaction begin";

    /** Hibernate 7.4.13, {@code SQLExceptionLogging.couldNotClearWarnings} ({@code HHH000249}, DEBUG). */
    static final String COULD_NOT_CLEAR_WARNINGS = "Could not clear SQL warnings";

    /** Hibernate 7.4.13, {@code LogicalConnectionManagedImpl.release}: the preamble of {@code logExceptions}' DEBUG. */
    static final String RELEASE_PREAMBLE = "Unable to release JDBC Connection";

    /** Hibernate 7.4.13, {@code SQLExceptionLogging.logErrorCodes} (WARN), for the injected state. */
    static final String CODE_LINE = "HHH000247: ErrorCode: 0, SQLState: " + ROLLBACK_STATE;

    /** Row (a) of M2.6c: the driver's message on {@code org.hibernate.orm.jdbc.error}, withheld. */
    static final String DATABASE_MESSAGE_WITHHELD = "[database message withheld]";

    @Autowired
    private FailingDataSource.Control control;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private ProbeService probeService;

    /** A probe table of this context's own database, empty; the harness bound to this thread with nothing armed. */
    @BeforeEach
    void startClean() throws SQLException {
        assertThat(dataSource.unwrap(HikariDataSource.class).getDataSource())
                .as("the pool's connections come from the failing data source")
                .isInstanceOf(FailingDataSource.class);
        TransactionSeams.createProbeTable(jdbc);
        jdbc.sql("DELETE FROM reporter_probe").update();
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

    // ---- case 1 (E) ----

    @Test
    void case1TheTransactionTemplatesReporterWhenTheRollbackFails(CapturedOutput output) {
        UUID ref = UUID.randomUUID();
        IllegalStateException applicationFailure = TransactionSeams.failure(IllegalStateException.class);
        control.fail(Seam.CONNECTION_ROLLBACK, ROLLBACK_STATE, 1);

        Throwable thrown;
        ReporterWindow.Closed closed;
        try (ReporterWindow window = ReporterWindow.open(output, "case 1")) {
            thrown = TransactionSeams.templateCallbackThrows(transactionManager, jdbc, ref, applicationFailure);
            closed = window.read();
        }

        assertThat(control.injections(Seam.CONNECTION_ROLLBACK)).as("the seam").isOne();
        assertThat(thrown)
                .as("the caller receives the rollback's failure, which overrides the application's")
                .isNotNull()
                .isNotSameAs(applicationFailure);
        assertThat((Throwable) sqlException(thrown, ROLLBACK_STATE))
                .as("the injected rollback failure")
                .isNotNull();
        // The appender's row: the ERROR line is there, the application's exception attached by its class name only.
        List<ReporterWindow.Event> lines =
                closed.hasReporterLine(TRANSACTION_TEMPLATE, Level.ERROR, APPLICATION_OVERRIDDEN);
        assertThat(lines)
                .as("the application's exception is attached, by its class name")
                .anyMatch(event -> event.throwableClassNames().contains(IllegalStateException.class.getName()));
        assertThat(lines)
                .as("the reporter's own event: every message of its exception withheld")
                .anyMatch(event -> event.throwableClassNames().contains(IllegalStateException.class.getName())
                        && event.messagesWithheld());
        closed.hasText(WITHHELD);
        // The floor's row: the DEBUG line 163 is not there, by its fixed wording.
        closed.hasNoLine(TRANSACTION_TEMPLATE, ROLLBACK_ON_APPLICATION_EXCEPTION);
        closed.holdsNoValue(SyntheticMarkers.REPORTER_VALUES).holdsNoLibraryLineBelowInfo();
        // The state: the callback's write is not committed, and nothing of the transaction is left on the thread.
        assertThat(TransactionSeams.probeExists(jdbc, ref))
                .as("the callback's write")
                .isFalse();
        assertNoTransactionLeft();
    }

    // ---- case 2 (E) ----

    @Test
    void case2TheTransactionInterceptorsReporterWhenTheRollbackFails(CapturedOutput output) {
        UUID ref = UUID.randomUUID();
        AtomicInteger calls = new AtomicInteger();
        IllegalStateException applicationFailure = TransactionSeams.failure(IllegalStateException.class);
        control.fail(Seam.CONNECTION_ROLLBACK, ROLLBACK_STATE, 1);

        Throwable thrown;
        ReporterWindow.Closed closed;
        try (ReporterWindow window = ReporterWindow.open(output, "case 2")) {
            thrown = TransactionSeams.serviceThrows(probeService, ref, applicationFailure, calls);
            closed = window.read();
        }

        assertThat(calls).as("the proxied method ran").hasValue(1);
        assertThat(control.injections(Seam.CONNECTION_ROLLBACK))
                .as("the rollback seam: the rollback branch ran")
                .isOne();
        assertThat(thrown).isNotNull().isNotSameAs(applicationFailure);
        assertThat((Throwable) sqlException(thrown, ROLLBACK_STATE))
                .as("the injected rollback failure")
                .isNotNull();
        // The appender's row.
        List<ReporterWindow.Event> lines =
                closed.hasReporterLine(TRANSACTION_INTERCEPTOR, Level.ERROR, APPLICATION_OVERRIDDEN);
        assertThat(lines)
                .anyMatch(event -> event.throwableClassNames().contains(IllegalStateException.class.getName()));
        assertThat(lines)
                .as("the reporter's own event: every message of its exception withheld")
                .anyMatch(event -> event.throwableClassNames().contains(IllegalStateException.class.getName())
                        && event.messagesWithheld());
        closed.hasText(WITHHELD);
        // The floor's row: the TRACE line that concatenates the exception is not there, by its fixed wording.
        closed.hasNoLine(TRANSACTION_INTERCEPTOR, AFTER_EXCEPTION);
        // "(ii) not on this path" (see the class comment): the commit branch's line, by its fixed wording.
        closed.hasNoText(COMMIT_BRANCH);
        closed.holdsNoValue(SyntheticMarkers.REPORTER_VALUES).holdsNoLibraryLineBelowInfo();
        assertThat(TransactionSeams.probeExists(jdbc, ref))
                .as("the method's write")
                .isFalse();
        assertNoTransactionLeft();
    }

    // ---- case 3 (E): test-controlled, and the real path ----

    /**
     * TEST-CONTROLLED PATH. A real {@code JpaTransactionManager} over an entity manager factory this test controls:
     * its transaction throws from {@code commit()}, stays active, and throws from {@code rollback()}. With Hibernate a
     * PHYSICAL commit failure does not reach this line: it leaves the transaction inactive and Spring skips the rollback
     * (case 3a). The application's own path reaches it another way: the real-path case below.
     */
    @Test
    void case3TheCommitOverriddenReporterOnATestControlledJpaTransaction(CapturedOutput output) {
        ControlledJpa jpa = new ControlledJpa();

        Throwable thrown;
        ReporterWindow.Closed closed;
        try (ReporterWindow window = ReporterWindow.open(output, "case 3")) {
            thrown = TransactionSeams.controlledCommitAndRollbackFail(jpa);
            closed = window.read();
        }

        assertThat(jpa.work).as("the transaction's work ran").hasValue(1);
        assertThat(jpa.commits).as("commit(), counted").hasValue(1);
        assertThat(jpa.rollbacks).as("rollback(), counted").hasValue(1);
        assertThat(chain(thrown))
                .as("the caller receives the rollback's failure")
                .anyMatch(each -> each == jpa.rollbackFailure);
        // The appender's row: line 969, the commit's exception attached by its class names only.
        List<ReporterWindow.Event> lines =
                closed.hasReporterLine(JPA_TRANSACTION_MANAGER, Level.ERROR, COMMIT_OVERRIDDEN);
        assertThat(lines)
                .as("the commit's failure is attached, by its class names")
                .anyMatch(event -> event.throwableClassNames().contains(PersistenceException.class.getName()));
        assertThat(lines)
                .as("the reporter's own event: every message of its exception withheld")
                .anyMatch(event -> event.throwableClassNames().contains(PersistenceException.class.getName())
                        && event.messagesWithheld());
        closed.hasText(WITHHELD);
        // The floor's row: line 957 is not there, by its fixed wording.
        closed.hasNoLine(JPA_TRANSACTION_MANAGER, ROLLBACK_AFTER_COMMIT_EXCEPTION);
        closed.holdsNoValue(SyntheticMarkers.REPORTER_VALUES).holdsNoLibraryLineBelowInfo();
        assertThat(jpa.closes)
                .as("the entity manager was closed after the transaction")
                .hasValue(1);
        assertNoTransactionLeft();
    }

    /**
     * REAL PATH, on the application's own transaction manager. A synchronization's {@code beforeCommit} throws an
     * exception with the values, and {@code Connection.rollback()} fails below the pool. spring-tx 7.0.10's
     * {@code AbstractPlatformTransactionManager.processCommit} runs {@code triggerBeforeCommit} before any commit, so
     * the Hibernate transaction is still active; the failure goes to the catch at line 824 and to
     * {@code doRollbackOnCommitException}, which writes line 957 at DEBUG and, when {@code doRollback}
     * ({@code JpaTransactionManager}: {@code tx.isActive()}, then {@code tx.rollback()}) fails, line 969, both with the
     * {@code beforeCommit} exception attached.
     */
    @Test
    void case3RealPathTheCommitOverriddenReporterWhenBeforeCommitThrowsAndTheRollbackFails(CapturedOutput output) {
        UUID ref = UUID.randomUUID();
        AtomicInteger calls = new AtomicInteger();
        IllegalStateException beforeCommitFailure = TransactionSeams.failure(IllegalStateException.class);
        control.fail(Seam.CONNECTION_ROLLBACK, ROLLBACK_STATE, 1);

        Throwable thrown;
        ReporterWindow.Closed closed;
        try (ReporterWindow window = ReporterWindow.open(output, "case 3 real path")) {
            thrown = TransactionSeams.beforeCommitThrows(transactionManager, jdbc, ref, beforeCommitFailure, calls);
            closed = window.read();
        }

        assertThat(calls).as("beforeCommit ran, counted").hasValue(1);
        assertThat(control.injections(Seam.CONNECTION_ROLLBACK))
                .as("the rollback seam")
                .isOne();
        assertThat(thrown)
                .as("the caller receives the rollback's failure")
                .isNotNull()
                .isNotSameAs(beforeCommitFailure);
        assertThat((Throwable) sqlException(thrown, ROLLBACK_STATE))
                .as("the injected rollback failure")
                .isNotNull();
        // The appender's row: line 969 with the beforeCommit exception attached by its class name only.
        List<ReporterWindow.Event> lines =
                closed.hasReporterLine(JPA_TRANSACTION_MANAGER, Level.ERROR, COMMIT_OVERRIDDEN);
        assertThat(lines)
                .as("the beforeCommit exception is attached, by its class name")
                .anyMatch(event -> event.throwableClassNames().contains(IllegalStateException.class.getName()));
        assertThat(lines)
                .as("the reporter's own event: every message of its exception withheld")
                .anyMatch(event -> event.throwableClassNames().contains(IllegalStateException.class.getName())
                        && event.messagesWithheld());
        closed.hasText(WITHHELD);
        // The floor's row: line 957 is not there, by its fixed wording.
        closed.hasNoLine(JPA_TRANSACTION_MANAGER, ROLLBACK_AFTER_COMMIT_EXCEPTION);
        closed.holdsNoValue(SyntheticMarkers.REPORTER_VALUES).holdsNoLibraryLineBelowInfo();
        assertThat(TransactionSeams.probeExists(jdbc, ref))
                .as("the write of a transaction that never committed")
                .isFalse();
        assertNoTransactionLeft();
    }

    // ---- case 3a (S, the production path of a failed commit) ----

    /**
     * THE PRODUCTION PATH of a failed commit: {@code Connection.commit()} and then {@code Connection.rollback()} fail
     * below the pool, under the application's own transaction manager. Hibernate 7.4.13 attaches the rollback's failure
     * to the commit's as suppressed and reports it only at DEBUG, as {@code HHH100038} on {@code org.hibernate.orm.jdbc}
     * ({@code AbstractLogicalConnectionImplementor.commitConnection}, line 110), which the floor refuses. Spring's line
     * 957 is reached on this path (correction 6, from the sources: Hibernate's {@code TransactionException} at line 114,
     * wrapped by {@code ExceptionConverterImpl.convertCommitException}, lines 61-77, translated by
     * {@code JpaTransactionManager.doCommit}, lines 554-561, through {@code HibernateExceptionTranslator}, lines
     * 140-147, into a {@code DataAccessException}, which {@code processCommit} catches at line 824) and refused by the
     * floor. Both are written, with the values, in control section 3a. The commit-overridden line 969 is "(ii) no
     * emitter on this path": see the class comment for its source reading.
     */
    @Test
    void case3aAFailedPhysicalCommitAndRollbackStaySilentBelowInfo(CapturedOutput output) {
        UUID ref = UUID.randomUUID();
        control.fail(Seam.CONNECTION_COMMIT, COMMIT_STATE, 1);
        control.fail(Seam.CONNECTION_ROLLBACK, ROLLBACK_STATE, 1);

        Throwable thrown;
        ReporterWindow.Closed closed;
        try (ReporterWindow window = ReporterWindow.open(output, "case 3a")) {
            thrown = TransactionSeams.commitThenRollbackFail(transactionManager, jdbc, ref);
            closed = window.read();
        }

        // The evidence that the path ran (also the evidence of the (ii) row of line 969).
        assertThat(control.injections(Seam.CONNECTION_COMMIT))
                .as("the commit seam")
                .isOne();
        assertThat(control.injections(Seam.CONNECTION_ROLLBACK))
                .as("the rollback seam")
                .isOne();
        SQLException commitFailure = sqlException(thrown, COMMIT_STATE);
        assertThat((Throwable) commitFailure)
                .as("the caller receives the commit's failure")
                .isNotNull();
        assertThat(commitFailure.getSuppressed())
                .as("with the rollback's failure attached by Hibernate")
                .anyMatch(
                        each -> each instanceof SQLException rollback && ROLLBACK_STATE.equals(rollback.getSQLState()));
        // The floor's rows: HHH100038 and line 957, by their fixed wording.
        closed.hasNoLine(HIBERNATE_JDBC, FAILED_COMMIT_ROLLBACK)
                .hasNoText(HHH100038)
                .hasNoLine(JPA_TRANSACTION_MANAGER, ROLLBACK_AFTER_COMMIT_EXCEPTION)
                // "(ii) no emitter on this path": line 969, by its fixed wording (see the class comment).
                .hasNoLine(JPA_TRANSACTION_MANAGER, COMMIT_OVERRIDDEN)
                .holdsNoValue(SyntheticMarkers.REPORTER_VALUES)
                .holdsNoLibraryLineBelowInfo();
        assertThat(TransactionSeams.probeExists(jdbc, ref))
                .as("the failed commit's write")
                .isFalse();
        assertNoTransactionLeft();
    }

    // ==== M2.6d2: synchronizations and entity managers (cases 4, 5 in four variants, 6) ====

    // ---- case 4 (E) ----

    @Test
    void case4TheSynchronizationReporterWhenAfterCompletionThrows(CapturedOutput output) {
        UUID ref = UUID.randomUUID();
        AtomicInteger calls = new AtomicInteger();
        IllegalStateException failure = TransactionSeams.failure(IllegalStateException.class);

        Throwable thrown;
        ReporterWindow.Closed closed;
        try (ReporterWindow window = ReporterWindow.open(output, "case 4 after completion")) {
            thrown = TransactionCompletionSeams.afterCompletionThrows(transactionManager, jdbc, ref, failure, calls);
            closed = window.read();
        }

        assertThat(calls).as("afterCompletion ran, counted").hasValue(1);
        assertThat(thrown).as("the failure is only reported").isNull();
        List<ReporterWindow.Event> lines =
                closed.hasReporterLine(SYNCHRONIZATION_UTILS, Level.ERROR, AFTER_COMPLETION_THREW);
        assertThat(lines)
                .anyMatch(event -> event.throwableClassNames().contains(IllegalStateException.class.getName()));
        assertThat(lines)
                .as("the reporter's own event: every message of its exception withheld")
                .anyMatch(event -> event.throwableClassNames().contains(IllegalStateException.class.getName())
                        && event.messagesWithheld());
        closed.hasText(WITHHELD);
        closed.holdsNoValue(SyntheticMarkers.REPORTER_VALUES).holdsNoLibraryLineBelowInfo();
        assertThat(TransactionSeams.probeExists(jdbc, ref))
                .as("the transaction committed; the failure was only reported")
                .isTrue();
        assertNoTransactionLeft();
    }

    @Test
    void case4TheSynchronizationReporterWhenBeforeCompletionThrows(CapturedOutput output) {
        UUID ref = UUID.randomUUID();
        AtomicInteger calls = new AtomicInteger();
        IllegalStateException failure = TransactionSeams.failure(IllegalStateException.class);

        Throwable thrown;
        ReporterWindow.Closed closed;
        try (ReporterWindow window = ReporterWindow.open(output, "case 4 before completion")) {
            thrown = TransactionCompletionSeams.beforeCompletionThrows(transactionManager, jdbc, ref, failure, calls);
            closed = window.read();
        }

        assertThat(calls).as("beforeCompletion ran, counted").hasValue(1);
        assertThat(thrown).as("the failure is only reported").isNull();
        List<ReporterWindow.Event> lines =
                closed.hasReporterLine(SYNCHRONIZATION_UTILS, Level.ERROR, BEFORE_COMPLETION_THREW);
        assertThat(lines)
                .anyMatch(event -> event.throwableClassNames().contains(IllegalStateException.class.getName()));
        assertThat(lines)
                .as("the reporter's own event: every message of its exception withheld")
                .anyMatch(event -> event.throwableClassNames().contains(IllegalStateException.class.getName())
                        && event.messagesWithheld());
        closed.hasText(WITHHELD);
        closed.holdsNoValue(SyntheticMarkers.REPORTER_VALUES).holdsNoLibraryLineBelowInfo();
        assertThat(TransactionSeams.probeExists(jdbc, ref))
                .as("the transaction committed; the failure was only reported")
                .isTrue();
        assertNoTransactionLeft();
    }

    // ---- case 5 (E): closeEntityManager, test-controlled and real path ----

    /**
     * TEST-CONTROLLED PATH. {@code EntityManagerFactoryUtils.closeEntityManager}, reached as Spring 7.0.10 reaches it:
     * {@code JpaTransactionManager.closeEntityManagerAfterFailedBegin}, after the controlled transaction's
     * {@code begin()} failed, with an entity manager whose {@code close()} throws. A failing PHYSICAL
     * {@code Connection.close()} below the pool does not reach this line (closing a borrowed connection returns it to the
     * pool); the application's own path reaches it through Hibernate's release: the real-path case below.
     */
    @Test
    void case5TheEntityManagerReleaseReporterWhenCloseThrows(CapturedOutput output) {
        ControlledJpa jpa = new ControlledJpa();

        Throwable thrown;
        ReporterWindow.Closed closed;
        try (ReporterWindow window = ReporterWindow.open(output, "case 5")) {
            thrown = TransactionCompletionSeams.controlledBeginAndCloseFail(jpa);
            closed = window.read();
        }

        // The evidence of the (ii) row of line 500: the controlled begin() counted with its failure, and the caller's
        // CannotCreateTransactionException.
        assertThat(jpa.begins).as("begin(), counted").hasValue(1);
        assertThat(jpa.closes).as("close(), counted").hasValue(1);
        assertThat(jpa.work).as("no work without a transaction").hasValue(0);
        assertThat(thrown).isInstanceOf(CannotCreateTransactionException.class);
        assertThat(chain(thrown)).anyMatch(each -> each == jpa.beginFailure);
        // The appender's row: line 539, the close's exception attached by its class name only.
        List<ReporterWindow.Event> lines =
                closed.hasReporterLine(ENTITY_MANAGER_FACTORY_UTILS, Level.ERROR, RELEASE_ENTITY_MANAGER);
        assertThat(lines)
                .anyMatch(event -> event.throwableClassNames().contains(IllegalStateException.class.getName()));
        assertThat(lines)
                .as("the reporter's own event: every message of its exception withheld")
                .anyMatch(event -> event.throwableClassNames().contains(IllegalStateException.class.getName())
                        && event.messagesWithheld());
        closed.hasText(WITHHELD);
        // "(ii) not on this path": line 500, by its fixed wording.
        closed.hasNoText(ROLLBACK_AFTER_FAILED_BEGIN);
        closed.holdsNoValue(SyntheticMarkers.REPORTER_VALUES).holdsNoLibraryLineBelowInfo();
        assertNoTransactionLeft();
    }

    /**
     * REAL PATH of case 5, on the application's own transaction manager. Hibernate's begin fails
     * ({@code setAutoCommit(false)} below the pool, in {@code AbstractLogicalConnectionImplementor.begin}), so Spring
     * calls {@code closeEntityManagerAfterFailedBegin}, then {@code closeEntityManager}, then {@code em.close()}. The
     * session's close releases the connection with both {@code clearWarnings()} calls failing (see
     * {@link TransactionCompletionSeams#CLEAR_WARNINGS_FAILURES_ON_RELEASE}), so {@code em.close()} throws Hibernate's
     * release failure and Spring writes line 539.
     */
    @Test
    void case5RealPathTheEntityManagerReleaseReporterAfterAFailedBegin(CapturedOutput output) {
        AtomicInteger work = new AtomicInteger();
        control.fail(Seam.CONNECTION_SET_AUTO_COMMIT_FALSE, ROLLBACK_STATE, 1);
        control.fail(
                Seam.CONNECTION_CLEAR_WARNINGS,
                ROLLBACK_STATE,
                TransactionCompletionSeams.CLEAR_WARNINGS_FAILURES_ON_RELEASE);

        Throwable thrown;
        ReporterWindow.Closed closed;
        try (ReporterWindow window = ReporterWindow.open(output, "case 5 real path")) {
            thrown = TransactionCompletionSeams.beginFailsThenReleaseFails(transactionManager, work);
            closed = window.read();
        }

        // The seams, and the evidence of the (ii) row of line 500.
        assertThat(control.injections(Seam.CONNECTION_SET_AUTO_COMMIT_FALSE))
                .as("the begin's seam")
                .isOne();
        assertThat(control.injections(Seam.CONNECTION_CLEAR_WARNINGS))
                .as("Hibernate's clearWarnings() and HikariCP's")
                .isEqualTo(2);
        assertThat(work).as("no work without a transaction").hasValue(0);
        assertThat(thrown).isInstanceOf(CannotCreateTransactionException.class);
        assertThat((Throwable) sqlException(thrown, ROLLBACK_STATE))
                .as("the begin's failure, by its SQLSTATE")
                .isNotNull();
        // The appender's row: line 539 with Hibernate's release exception attached.
        assertThat(closed.hasReporterLine(ENTITY_MANAGER_FACTORY_UTILS, Level.ERROR, RELEASE_ENTITY_MANAGER))
                .as("the reporter's own event: an exception attached, every message of it withheld")
                .anyMatch(ReporterWindow.Event::messagesWithheld);
        closed.hasText(WITHHELD);
        assertHibernatesReleaseLines(closed);
        // "(ii) not on this path": line 500, by its fixed wording.
        closed.hasNoText(ROLLBACK_AFTER_FAILED_BEGIN);
        closed.holdsNoValue(SyntheticMarkers.REPORTER_VALUES).holdsNoLibraryLineBelowInfo();
        assertNoTransactionLeft();
        assertThat(jdbc.sql("SELECT 1").query(Integer.class).single())
                .as("the pool still works")
                .isOne();
    }

    // ---- case 5 (E): closeEntityHandler, test-controlled and real path ----

    /**
     * TEST-CONTROLLED PATH of the entity-handler reporter: in Spring 7.0.10 the entity manager of an ending transaction
     * is closed through {@code EntityManagerFactoryUtils.closeEntityHandler} ({@code EntityManagerHolder.closeAll}), not
     * through {@code closeEntityManager}; a committed transaction whose entity manager's {@code close()} throws.
     */
    @Test
    void case5TheEntityHandlerCloseReporterAtTheEndOfATransaction(CapturedOutput output) {
        ControlledJpa jpa = new ControlledJpa();

        Throwable thrown;
        ReporterWindow.Closed closed;
        try (ReporterWindow window = ReporterWindow.open(output, "case 5 entity handler")) {
            thrown = TransactionCompletionSeams.controlledCloseFailsAtTheEnd(jpa);
            closed = window.read();
        }

        assertThat(thrown).as("the close failure is only reported").isNull();
        assertThat(jpa.commits).as("commit(), counted").hasValue(1);
        assertThat(jpa.closes).as("close(), counted").hasValue(1);
        List<ReporterWindow.Event> lines =
                closed.hasReporterLine(ENTITY_MANAGER_FACTORY_UTILS, Level.ERROR, CLOSE_ENTITY_HANDLER);
        assertThat(lines)
                .anyMatch(event -> event.throwableClassNames().contains(IllegalStateException.class.getName()));
        assertThat(lines)
                .as("the reporter's own event: every message of its exception withheld")
                .anyMatch(event -> event.throwableClassNames().contains(IllegalStateException.class.getName())
                        && event.messagesWithheld());
        closed.hasText(WITHHELD);
        closed.hasNoText(RELEASE_ENTITY_MANAGER);
        closed.holdsNoValue(SyntheticMarkers.REPORTER_VALUES).holdsNoLibraryLineBelowInfo();
        assertNoTransactionLeft();
    }

    /**
     * REAL PATH of the entity-handler reporter, on the application's own transaction manager: a transaction that
     * commits; at its end {@code closeEntityHandler} closes the session, whose release of the connection fails as on case
     * 5's real path, so {@code em.close()} throws and Spring writes line 556. The write stays committed.
     */
    @Test
    void case5RealPathTheEntityHandlerCloseReporterAtTheEndOfATransaction(CapturedOutput output) {
        UUID ref = UUID.randomUUID();
        control.fail(
                Seam.CONNECTION_CLEAR_WARNINGS,
                ROLLBACK_STATE,
                TransactionCompletionSeams.CLEAR_WARNINGS_FAILURES_ON_RELEASE);

        Throwable thrown;
        ReporterWindow.Closed closed;
        try (ReporterWindow window = ReporterWindow.open(output, "case 5 entity handler real path")) {
            thrown = TransactionCompletionSeams.committingTransaction(transactionManager, jdbc, ref);
            closed = window.read();
        }

        assertThat(thrown).as("the close failure is only reported").isNull();
        assertThat(control.injections(Seam.CONNECTION_CLEAR_WARNINGS))
                .as("Hibernate's clearWarnings() and HikariCP's")
                .isEqualTo(2);
        assertThat(closed.hasReporterLine(ENTITY_MANAGER_FACTORY_UTILS, Level.ERROR, CLOSE_ENTITY_HANDLER))
                .as("the reporter's own event: an exception attached, every message of it withheld")
                .anyMatch(ReporterWindow.Event::messagesWithheld);
        closed.hasText(WITHHELD);
        assertHibernatesReleaseLines(closed);
        closed.holdsNoValue(SyntheticMarkers.REPORTER_VALUES).holdsNoLibraryLineBelowInfo();
        assertThat(TransactionSeams.probeExists(jdbc, ref))
                .as("the transaction committed")
                .isTrue();
        assertNoTransactionLeft();
    }

    // ---- case 6 (E, test-controlled, DORMANT in production) ----

    /**
     * TEST-CONTROLLED PATH, DORMANT IN PRODUCTION. The swallowed release failure: a {@code JpaTransactionManager} built
     * by the test with a data source and a dialect whose {@code releaseJdbcConnection} throws. The application's
     * {@code HibernateJpaDialect} inherits {@code DefaultJpaDialect}'s empty {@code releaseJdbcConnection}, so this line
     * cannot be reached by the application today; the case shows what it would write if a dialect ever did.
     */
    @Test
    void case6TheSwallowedReleaseFailureReporter(CapturedOutput output) {
        ControlledJpa jpa = new ControlledJpa();
        AtomicInteger releases = new AtomicInteger();
        IllegalStateException failure = TransactionSeams.failure(IllegalStateException.class);

        Throwable thrown;
        ReporterWindow.Closed closed;
        try (ReporterWindow window = ReporterWindow.open(output, "case 6")) {
            thrown = TransactionCompletionSeams.swallowedReleaseFailure(jpa, failure, releases);
            closed = window.read();
        }

        assertThat(thrown).as("the release failure is swallowed").isNull();
        assertThat(jpa.commits).as("the transaction committed").hasValue(1);
        assertThat(releases).as("releaseJdbcConnection, counted").hasValue(1);
        List<ReporterWindow.Event> lines =
                closed.hasReporterLine(JPA_TRANSACTION_MANAGER, Level.ERROR, RELEASE_JDBC_CONNECTION);
        assertThat(lines)
                .anyMatch(event -> event.throwableClassNames().contains(IllegalStateException.class.getName()));
        assertThat(lines)
                .as("the reporter's own event: every message of its exception withheld")
                .anyMatch(event -> event.throwableClassNames().contains(IllegalStateException.class.getName())
                        && event.messagesWithheld());
        closed.hasText(WITHHELD);
        closed.holdsNoValue(SyntheticMarkers.REPORTER_VALUES).holdsNoLibraryLineBelowInfo();
        assertNoTransactionLeft();
    }

    /**
     * Hibernate's lines on a real path's failed release: the code line present and the driver's message withheld on
     * {@code org.hibernate.orm.jdbc.error} (text rule (a)); {@code HHH000249} and {@code logExceptions}' DEBUG preamble
     * absent by their wording (the floor).
     */
    private static void assertHibernatesReleaseLines(ReporterWindow.Closed closed) {
        closed.hasReporterLine(HIBERNATE_JDBC_ERROR, Level.WARN, CODE_LINE);
        closed.hasReporterLine(HIBERNATE_JDBC_ERROR, Level.WARN, DATABASE_MESSAGE_WITHHELD);
        closed.hasNoLine(HIBERNATE_JDBC_WARN, COULD_NOT_CLEAR_WARNINGS)
                .hasNoText("HHH000249")
                .hasNoLine(HIBERNATE_JDBC_ERROR, RELEASE_PREAMBLE)
                .hasNoText(RELEASE_PREAMBLE);
    }

    // ---- helpers ----

    private static void assertNoTransactionLeft() {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive())
                .isFalse();
        assertThat(TransactionSynchronizationManager.isSynchronizationActive()).isFalse();
        assertThat(TransactionSynchronizationManager.getResourceMap())
                .as("resources bound to the thread")
                .isEmpty();
    }
}
