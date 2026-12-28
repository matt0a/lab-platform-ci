package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.qc.QcPreparationState;
import gy.gov.moh.nphrl.labplatform.qc.QcReadiness;
import java.time.Duration;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * The QC backfill (plan S2.3b) and the {@link QcReadiness} it drives: a named infrastructure entry point that opens
 * {@code SystemScope("qc-backfill")} (allow-listed in {@code DataAccessArchitectureTest}) and evaluates every test
 * that has readings but no {@code qc_backfill_progress} checkpoint.
 *
 * <p><b>Unit of work.</b> One test's complete history, all lots and levels, evaluated in memory in one transaction
 * under the per-test lock together with its checkpoint ({@link QcEvaluationService#backfill}). No evaluator state
 * crosses a unit, so a pass stopped at any point resumes at the next start with the tests still unmarked, and a
 * repeated unit changes nothing. A lock wait is bounded ({@code labplatform.qc.lock-timeout}): a test held by
 * something else fails in time, and the pass carries on with the next test.
 *
 * <p><b>When it runs.</b> When the application is ready (if no test is pending, the state is {@code READY} at once),
 * and again after bulk-written data commits or rolls back ({@link QcBackfillBulkLoadListener}). The synthetic seed
 * also starts at application-ready, in no fixed order with this class: whichever comes first, the seed's commit
 * requests a pass, so seeded readings are evaluated within the same start. A request during a pass makes it start
 * over. Passes run one at a time on one background thread, so startup never waits for them.
 *
 * <p><b>Readiness.</b> {@code PREPARING} from startup until a pass completes with no failure, and again from the
 * moment a bulk load starts writing until the pass after it completes. {@code READY} is only ever set under this
 * object's monitor, with no bulk load open and no request made since the decision's data was read; a finished bulk
 * load lowers its count and requests its pass in one step. A pass with failed tests is repeated after
 * {@code retry-delay}; after {@code max-attempts} the state is {@code FAILED}, distinct from success and still
 * unavailable, and passes continue every {@code exhausted-retry-delay} until one succeeds. An {@link Error} in the
 * worker is logged by type only and leaves the state {@code FAILED} and the worker free for the next request.
 *
 * <p><b>The switch.</b> {@code labplatform.qc.backfill.enabled=false} is allowed only when the active profiles are
 * exactly {@code ci} (tests that examine the seed's raw rows); anywhere else, including {@code ci} combined with any
 * other profile, startup fails. While it is off a warning is logged, no pass runs,
 * and the state is {@code DISABLED}, which is never ready. Checkpoint invalidation stays active.
 *
 * <p><b>Never postponed</b> (plan Amendment 21, step M2.8b). The switch is checked in the constructor. With
 * {@code spring.main.lazy-initialization=true} its {@code @EventListener} does not create it early: Spring registers a
 * listener adapter by bean name and creates the bean only when the event arrives, here {@code ApplicationReadyEvent},
 * after the web server has started. In the application the actuator's health registry also creates it at start,
 * through {@link QcBackfillHealthIndicator}; the two means keep it eager without that path: {@code @Lazy(false)}
 * (Spring Boot's lazy initialisation leaves a definition whose laziness is set alone), and
 * {@link SmartInitializingSingleton} (Spring Boot always keeps beans of that type eager; its callback checks the switch
 * again at the end of singleton pre-instantiation, before the web server starts, and logs nothing). In exactly
 * {@code ci},
 * with the switch off, the constructor logs {@link #SWITCHED_OFF_WARNING} once, after the check passes and before the
 * web server starts, and {@link #onApplicationReady()} logs it again when the application is ready, as before: an
 * allowed full start warns twice.
 */
@Component
@Lazy(false)
class QcBackfill implements QcReadiness, DisposableBean, SmartInitializingSingleton {

    static final String SCOPE_REASON = "qc-backfill";

    /** The only active profiles that may switch the backfill off: exactly ci, alone. */
    static final Set<String> SWITCH_PROFILES = Set.of("ci");

    static final String SWITCH_REFUSED =
            "labplatform.qc.backfill.enabled=false is allowed only in the ci profile: unevaluated QC runs look like passes.";

    static final String SWITCHED_OFF_WARNING =
            "QC backfill is switched off: stored QC readings are not evaluated and QC results stay unavailable";

    private static final Logger log = LoggerFactory.getLogger(QcBackfill.class);

    private final QcEvaluationService service;
    private final QcProperties.Backfill settings;
    private final Set<String> activeProfiles;
    private final ScheduledExecutorService executor;

    // Guarded by this.
    private QcPreparationState state;
    private boolean active;
    private int attempts;
    private int openBulkLoads;
    /** Counts every request for a pass and every bulk load start: a READY decision taken before it changed is stale. */
    private long requests;

    private ScheduledFuture<?> waitingRetry;

    private volatile boolean restartRequested;
    private volatile boolean stopping;

    /**
     * @throws IllegalStateException if the backfill is switched off outside the {@code ci} profile
     */
    QcBackfill(QcEvaluationService service, QcProperties properties, Environment environment) {
        this.service = service;
        this.settings = properties.backfill();
        this.activeProfiles = Set.copyOf(Arrays.asList(environment.getActiveProfiles()));
        requireSwitchAllowed();
        if (!settings.enabled()) {
            log.warn(SWITCHED_OFF_WARNING);
        }
        this.state = settings.enabled() ? QcPreparationState.PREPARING : QcPreparationState.DISABLED;
        ScheduledThreadPoolExecutor thread = new ScheduledThreadPoolExecutor(1, work -> {
            // A platform thread on purpose: interrupting a virtual thread would close its database socket.
            Thread backfill = new Thread(work, "qc-backfill");
            backfill.setDaemon(true);
            return backfill;
        });
        // On shutdown a waiting retry is dropped; the unit in progress finishes.
        thread.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        this.executor = thread;
    }

    /**
     * The same check at the end of singleton pre-instantiation, before the web server starts: what keeps this bean
     * eager by its type (see the class comment).
     */
    @Override
    public void afterSingletonsInstantiated() {
        requireSwitchAllowed();
    }

    /** The switch may be off only when the active profiles are exactly {@code ci}. */
    private void requireSwitchAllowed() {
        if (!settings.enabled() && !activeProfiles.equals(SWITCH_PROFILES)) {
            throw new IllegalStateException(SWITCH_REFUSED);
        }
    }

    @Override
    public synchronized QcPreparationState state() {
        return state;
    }

    /** Ready at once if nothing is pending; otherwise the first pass runs in the background. */
    @EventListener(ApplicationReadyEvent.class)
    void onApplicationReady() {
        if (!settings.enabled()) {
            log.warn(SWITCHED_OFF_WARNING);
            return;
        }
        long requestsBefore;
        synchronized (this) {
            requestsBefore = requests;
        }
        int pending;
        try {
            pending = AccessContextHolder.callInSystemScope(
                    SCOPE_REASON, () -> service.pendingBackfillTests().size());
        } catch (RuntimeException failure) {
            log.warn(
                    "QC backfill could not list the pending tests ({})",
                    failure.getClass().getSimpleName());
            pending = -1;
        }
        synchronized (this) {
            if (active || stopping) {
                return;
            }
            if (requests != requestsBefore) {
                // A bulk load or a request came in while the pending tests were listed: whoever made it settles the
                // state (a finished bulk load requests its own pass), so this count no longer decides anything.
                return;
            }
            if (pending == 0 && openBulkLoads == 0) {
                state = QcPreparationState.READY;
                log.info("QC backfill: no stored readings to evaluate");
                return;
            }
        }
        requestPass();
    }

    /** Starts a pass in the background; during a pass, makes it start over once its current unit is done. */
    synchronized void requestPass() {
        if (!settings.enabled() || stopping) {
            return;
        }
        requests++;
        attempts = 0;
        if (state == QcPreparationState.READY) {
            state = QcPreparationState.PREPARING;
        }
        if (active) {
            if (waitingRetry == null) {
                restartRequested = true;
                return;
            }
            boolean cancelled = waitingRetry.cancel(false);
            waitingRetry = null;
            if (!cancelled) {
                return; // the retry is starting now and will see everything committed so far
            }
        }
        active = true;
        schedule(Duration.ZERO);
    }

    /**
     * A bulk load is replacing readings in a transaction that has not ended: not ready from now on, even if a pass
     * finishes meanwhile, until {@link #bulkLoadFinished()}.
     */
    synchronized void bulkLoadStarted() {
        openBulkLoads++;
        requests++;
        if (state == QcPreparationState.READY) {
            state = QcPreparationState.PREPARING;
        }
    }

    /**
     * The bulk load's transaction ended (committed or rolled back): a pass evaluates what is there now. The count goes
     * down and the replacement pass is requested in one step under the monitor (S2.3b review, round 2), so a pass
     * finishing at that moment can never see no open bulk load and no request, and declare READY over readings the
     * load has just replaced.
     */
    synchronized void bulkLoadFinished() {
        openBulkLoads = Math.max(0, openBulkLoads - 1);
        requestPass();
    }

    /** True while no pass is running or waiting to be retried. */
    synchronized boolean isIdle() {
        return !active;
    }

    /** True once shutdown has begun: no further test is started. */
    boolean isStopping() {
        return stopping;
    }

    @Override
    public void destroy() throws InterruptedException {
        stopping = true;
        executor.shutdown();
        if (!executor.awaitTermination(60, TimeUnit.SECONDS)) {
            log.warn("QC backfill did not stop within 60 s");
            executor.shutdownNow();
        }
    }

    /** Caller holds the monitor. */
    private void schedule(Duration delay) {
        try {
            ScheduledFuture<?> next = executor.schedule(this::run, delay.toMillis(), TimeUnit.MILLISECONDS);
            waitingRetry = delay.isZero() ? null : next;
        } catch (RejectedExecutionException shuttingDown) {
            active = false;
            waitingRetry = null;
        }
    }

    /** The worker: whatever happens in it, it ends with the state settled and the worker free again. */
    private void run() {
        boolean settled = false;
        try {
            runPasses();
            settled = true;
        } catch (Throwable failure) {
            // Type only: a message could carry data.
            log.warn("QC backfill worker failed ({})", failure.getClass().getSimpleName());
        } finally {
            if (!settled) {
                synchronized (this) {
                    active = false;
                    waitingRetry = null;
                    if (state != QcPreparationState.DISABLED) {
                        state = QcPreparationState.FAILED;
                    }
                }
            }
        }
    }

    /**
     * Repeats while restarts are requested, then sets the state or schedules a retry. READY is set only here and in
     * the startup shortcut, always under the monitor, and only with no open bulk load and no request made since the
     * pass began.
     */
    private void runPasses() {
        while (true) {
            long requestsAtStart;
            synchronized (this) {
                waitingRetry = null;
                restartRequested = false;
                requestsAtStart = requests;
            }
            Outcome outcome;
            try {
                outcome = AccessContextHolder.callInSystemScope(SCOPE_REASON, this::walkPendingTests);
            } catch (RuntimeException failure) {
                log.warn("QC backfill pass failed ({})", failure.getClass().getSimpleName());
                outcome = new Outcome(0, 1);
            }
            synchronized (this) {
                if (stopping) {
                    active = false;
                    log.info(
                            "QC backfill stopped by shutdown after {} tests; it resumes at the next start",
                            outcome.done());
                    return;
                }
                if (restartRequested) {
                    continue;
                }
                if (outcome.failed() == 0) {
                    if (openBulkLoads > 0) {
                        // The load's end requests the pass that evaluates what it wrote.
                        active = false;
                        attempts = 0;
                        state = QcPreparationState.PREPARING;
                        return;
                    }
                    if (requests != requestsAtStart) {
                        // Asked for again while this pass ran: what it walked may be out of date.
                        continue;
                    }
                    active = false;
                    attempts = 0;
                    state = QcPreparationState.READY;
                    log.info("QC backfill complete: {} tests evaluated", outcome.done());
                    return;
                }
                attempts++;
                if (attempts >= settings.maxAttempts()) {
                    state = QcPreparationState.FAILED;
                    log.warn(
                            "QC backfill: {} tests still failing after {} attempts; QC results stay unavailable,"
                                    + " retrying every {} ms",
                            outcome.failed(),
                            attempts,
                            settings.exhaustedRetryDelay().toMillis());
                    schedule(settings.exhaustedRetryDelay());
                    return;
                }
                log.warn(
                        "QC backfill: {} tests failed; retrying in {} ms",
                        outcome.failed(),
                        settings.retryDelay().toMillis());
                schedule(settings.retryDelay());
                return;
            }
        }
    }

    private Outcome walkPendingTests() {
        int done = 0;
        int failed = 0;
        for (QcTestKey test : service.pendingBackfillTests()) {
            if (stopping || restartRequested) {
                break;
            }
            try {
                service.backfill(test);
                done++;
            } catch (RuntimeException failure) {
                failed++;
                log.warn(
                        "QC backfill of one test failed ({})",
                        failure.getClass().getSimpleName());
            }
        }
        return new Outcome(done, failed);
    }

    private record Outcome(int done, int failed) {}
}
