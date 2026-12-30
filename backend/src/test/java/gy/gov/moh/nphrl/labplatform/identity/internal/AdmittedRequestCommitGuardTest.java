package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentCatalog;
import gy.gov.moh.nphrl.labplatform.identity.SessionMethod;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.AdmittedSession;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionService.Validity;
import gy.gov.moh.nphrl.labplatform.shared.RequestTooSlowException;
import gy.gov.moh.nphrl.labplatform.shared.SessionEndedAtCommitException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The commit guard's decision for one covered transaction (main-application plan M3.11a, section 5a (c); unit M3-U4's
 * privacy review, the duties "any failure refuses the write", "map the answers as planned", "build the request budget",
 * "ids and times come from the server only" and "make refused checks visible"), without a Spring context: every
 * answer of {@code stillValid}, a failure of the check itself, and the budget measured from the admission time. The
 * real transactions are {@code CommitGuardIT}'s. Synthetic ids and test-only values only.
 */
@ExtendWith(OutputCaptureExtension.class)
class AdmittedRequestCommitGuardTest {

    private static final Instant ADMITTED = Instant.parse("2026-12-25T12:00:00Z");
    private static final Duration BUDGET = Duration.ofSeconds(60);
    private static final String BINDING = "binding-test-only-0000000000000000000000000";

    private final SessionService sessions = mock(SessionService.class);
    private final AdmittedSession admitted = new AdmittedSession(
            UUID.randomUUID(), UUID.randomUUID(), SessionMethod.LOCAL, BINDING, ADMITTED, ADMITTED, ADMITTED);

    @Test
    void aLiveSessionWithinTheBudgetPassesAndIsAskedWithTheServersValuesAtTheCheck() {
        Instant now = ADMITTED.plusSeconds(10);
        when(sessions.stillValid(any(), any(), any())).thenReturn(Validity.VALID);

        assertThatCode(() -> guardAt(now, provider(sessions)).check(admitted)).doesNotThrowAnyException();
        verify(sessions).stillValid(eq(admitted.sessionId()), eq(BINDING), eq(ADMITTED));
    }

    @Test
    void theBudgetIsMeasuredFromTheAdmissionTime() {
        when(sessions.stillValid(any(), any(), any())).thenReturn(Validity.VALID);

        assertThatCode(() -> guardAt(ADMITTED.plus(BUDGET), provider(sessions)).check(admitted))
                .as("exactly the budget")
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> guardAt(ADMITTED.plus(BUDGET).plusNanos(1000), provider(sessions))
                        .check(admitted))
                .as("a microsecond past it")
                .isInstanceOf(RequestTooSlowException.class);
    }

    /**
     * The guard's own time is read after the check too (found beside {@code stillValid}'s fault, 28 Dec 2026): a check
     * that begins within the budget and waits past it refuses the write as too slow, though the session is still valid.
     */
    @Test
    void theWaitForTheCheckCountsOnTheBudget() {
        AtomicReference<Instant> now = new AtomicReference<>(ADMITTED.plus(BUDGET));
        SessionClock moving = new SessionClock(Clock.systemUTC()) {
            @Override
            public Instant now() {
                return now.get();
            }
        };
        when(sessions.stillValid(any(), any(), any())).thenAnswer(call -> {
            now.set(ADMITTED.plus(BUDGET).plusSeconds(1));
            return Validity.VALID;
        });
        AdmittedRequestCommitGuard guard = new AdmittedRequestCommitGuard(
                provider(sessions), moving, new SessionHooks(), new RequestBudgetProperties(BUDGET));

        assertThatThrownBy(() -> guard.check(admitted)).isInstanceOf(RequestTooSlowException.class);
    }

    @Test
    void anEndedOrChangedSessionAnswersSessionEnded() {
        for (Validity validity : new Validity[] {Validity.ENDED, Validity.CHANGED}) {
            when(sessions.stillValid(any(), any(), any())).thenReturn(validity);

            assertThatThrownBy(() ->
                            guardAt(ADMITTED.plusSeconds(1), provider(sessions)).check(admitted))
                    .as(validity.name())
                    .isInstanceOf(SessionEndedAtCommitException.class);
        }
    }

    @Test
    void anUnavailableCheckAnswersRequestTooSlow() {
        when(sessions.stillValid(any(), any(), any())).thenReturn(Validity.UNAVAILABLE);

        assertThatThrownBy(() ->
                        guardAt(ADMITTED.plusSeconds(1), provider(sessions)).check(admitted))
                .isInstanceOf(RequestTooSlowException.class);
    }

    @Test
    void anyRuntimeFailureOfTheCheckRefusesTheWriteWithAFixedAnswerAndOneLineNamingItsClassOnly(CapturedOutput output) {
        when(sessions.stillValid(any(), any(), any()))
                .thenThrow(new IllegalStateException("SENTINEL-message-test-only"));

        assertThatThrownBy(() ->
                        guardAt(ADMITTED.plusSeconds(1), provider(sessions)).check(admitted))
                .isInstanceOf(RequestTooSlowException.class)
                .hasNoCause();
        assertThat(output.getAll()).doesNotContain("SENTINEL");
        assertThat(output.getAll().contains(admitted.sessionId().toString()))
                .as("the session id is in the log")
                .isFalse();
    }

    @Test
    void aSessionServiceThatCannotBeResolvedRefusesTheWrite() {
        @SuppressWarnings("unchecked")
        ObjectProvider<SessionService> unresolvable = mock(ObjectProvider.class);
        when(unresolvable.getObject()).thenThrow(new IllegalStateException("test only"));

        assertThatThrownBy(() -> guardAt(ADMITTED.plusSeconds(1), unresolvable).check(admitted))
                .isInstanceOf(RequestTooSlowException.class);
    }

    @Test
    void anErrorIsNotCaught() {
        when(sessions.stillValid(any(), any(), any())).thenThrow(new AssertionError("test only"));

        assertThatThrownBy(() ->
                        guardAt(ADMITTED.plusSeconds(1), provider(sessions)).check(admitted))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void theRefusalLineIsWrittenAtMostOnceAMinuteWithTheCountOfTheOthers() {
        long[] now = {0};
        SessionCheckRefusals.Limiter limiter = new SessionCheckRefusals.Limiter(() -> now[0]);

        assertThat(limiter.admit()).as("the first is written").isZero();
        now[0] += 1_000_000_000L;
        assertThat(limiter.admit()).as("one second later: counted").isEqualTo(-1);
        assertThat(limiter.admit()).isEqualTo(-1);
        now[0] = SessionCheckRefusals.INTERVAL_NANOS;
        assertThat(limiter.admit())
                .as("a minute after the first: written, with the two not written")
                .isEqualTo(2);
    }

    // ---- step M3.11c (Errata E4, X73): afterBegin never throws; the refusal moves to the commit ----

    /**
     * The natural failure (E4's unit case): the guard built normally, an admitted session and a user scope on the
     * thread, and synchronisation NOT active, so {@code registerSynchronization} really throws. Nothing leaves
     * {@code afterBegin}; one fixed WARN line is written, with no exception class or message; the listener's own
     * {@code beforeCommit}, called once synchronisation is initialised, refuses the transaction.
     */
    @Test
    void aRegistrationThatFailsLeavesAfterBeginWithOneFixedLineAndTheCommitIsRefused() {
        AdmittedRequestCommitGuard guard = guardAt(ADMITTED.plusSeconds(1), provider(sessions));
        assertThat(TransactionSynchronizationManager.isSynchronizationActive()).isFalse();

        try (GuardLog log = GuardLog.attach();
                AdmittedRequests.Open request = AdmittedRequests.open(admitted);
                AccessContextHolder.OpenScope scope = userScope()) {
            assertThatCode(() -> guard.afterBegin(covered(), null)).doesNotThrowAnyException();

            assertThat(log.lines()).containsExactly(AdmittedRequestCommitGuard.REGISTRATION_FAILED);
            assertThat(log.events().getFirst().getThrowableProxy()).isNull();
            assertThat(String.join("\n", log.lines()))
                    .doesNotContain("IllegalStateException")
                    .doesNotContain("synchronization");
            assertThat(String.join("\n", log.lines())
                            .contains(admitted.sessionId().toString()))
                    .as("the session id is in the log")
                    .isFalse();

            TransactionSynchronizationManager.initSynchronization();
            try {
                assertThatThrownBy(() -> guard.beforeCommit(covered()))
                        .isInstanceOf(RequestTooSlowException.class)
                        .hasNoCause();
            } finally {
                TransactionSynchronizationManager.clearSynchronization();
            }
        }
    }

    /**
     * The other side: with synchronisation active, {@code afterBegin} registers exactly one check, writes nothing, and
     * the listener's own {@code beforeCommit} lets the transaction through, the check being the synchronisation's.
     * Through that registered synchronisation a check that throws refuses the commit (X73: nothing catches the check's
     * failure there and lets the commit go on).
     */
    @Test
    void aRegisteredCheckPassesTheListenersCommitCheckAndAThrowingCheckThroughItRefusesTheCommit() {
        when(sessions.stillValid(any(), any(), any()))
                .thenThrow(new IllegalStateException("SENTINEL-message-test-only"));
        AdmittedRequestCommitGuard guard = guardAt(ADMITTED.plusSeconds(1), provider(sessions));

        TransactionSynchronizationManager.initSynchronization();
        try (GuardLog log = GuardLog.attach();
                AdmittedRequests.Open request = AdmittedRequests.open(admitted);
                AccessContextHolder.OpenScope scope = userScope()) {
            guard.afterBegin(covered(), null);

            List<TransactionSynchronization> registered = TransactionSynchronizationManager.getSynchronizations();
            assertThat(registered).hasSize(1);
            assertThat(log.lines()).isEmpty();
            assertThatCode(() -> guard.beforeCommit(covered())).doesNotThrowAnyException();
            assertThatThrownBy(() -> registered.getFirst().beforeCommit(false))
                    .isInstanceOf(RequestTooSlowException.class)
                    .hasNoCause();
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    /**
     * What is not covered needs no registration at its commit: a read-only or a participating transaction, a thread
     * with no admitted session, a system scope inside an admitted request, and the session service's own transaction.
     */
    @Test
    void anUncoveredTransactionIsNeitherRegisteredNorRefusedAtItsCommit() {
        AdmittedRequestCommitGuard guard = guardAt(ADMITTED.plusSeconds(1), provider(sessions));

        TransactionSynchronizationManager.initSynchronization();
        try (GuardLog log = GuardLog.attach()) {
            try (AdmittedRequests.Open request = AdmittedRequests.open(admitted);
                    AccessContextHolder.OpenScope scope = userScope()) {
                for (TransactionExecution uncovered : List.of(execution(true, true), execution(false, false))) {
                    guard.afterBegin(uncovered, null);
                    assertThatCode(() -> guard.beforeCommit(uncovered)).doesNotThrowAnyException();
                }
                SessionTransactionMarker.exempt(() -> {
                    guard.afterBegin(covered(), null);
                    assertThatCode(() -> guard.beforeCommit(covered())).doesNotThrowAnyException();
                    return null;
                });
            }
            try (AccessContextHolder.OpenScope scope = userScope()) {
                guard.afterBegin(covered(), null);
                assertThatCode(() -> guard.beforeCommit(covered()))
                        .as("no admitted session")
                        .doesNotThrowAnyException();
            }
            try (AdmittedRequests.Open request = AdmittedRequests.open(admitted);
                    AccessContextHolder.OpenScope scope = AccessContextHolder.openSystemScope("commit-guard-test")) {
                guard.afterBegin(covered(), null);
                assertThatCode(() -> guard.beforeCommit(covered()))
                        .as("a system scope")
                        .doesNotThrowAnyException();
            }
            assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
            assertThat(log.lines()).isEmpty();
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private static TransactionExecution covered() {
        return execution(true, false);
    }

    private static TransactionExecution execution(boolean newTransaction, boolean readOnly) {
        TransactionExecution execution = mock(TransactionExecution.class);
        when(execution.isNewTransaction()).thenReturn(newTransaction);
        when(execution.isReadOnly()).thenReturn(readOnly);
        return execution;
    }

    private static AccessContextHolder.OpenScope userScope() {
        return AccessContextHolder.openUserScope(
                AccessContext.forUser(UUID.randomUUID(), List.of(), DepartmentCatalog.EMPTY));
    }

    /** The guard's own logger, captured (INFO and above) for one test. */
    static final class GuardLog implements AutoCloseable {

        private final Logger logger = (Logger) LoggerFactory.getLogger(AdmittedRequestCommitGuard.class);
        private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
        private final Level previous = logger.getLevel();

        static GuardLog attach() {
            GuardLog log = new GuardLog();
            log.logger.setLevel(Level.INFO);
            log.appender.start();
            log.logger.addAppender(log.appender);
            return log;
        }

        List<ILoggingEvent> events() {
            return appender.list;
        }

        List<String> lines() {
            return appender.list.stream()
                    .map(ILoggingEvent::getFormattedMessage)
                    .toList();
        }

        @Override
        public void close() {
            logger.detachAppender(appender);
            logger.setLevel(previous);
        }
    }

    private AdmittedRequestCommitGuard guardAt(Instant now, ObjectProvider<SessionService> provider) {
        return new AdmittedRequestCommitGuard(
                provider,
                new SessionClock(Clock.fixed(now, ZoneOffset.UTC)),
                new SessionHooks(),
                new RequestBudgetProperties(BUDGET));
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<SessionService> provider(SessionService sessions) {
        ObjectProvider<SessionService> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(sessions);
        return provider;
    }
}
