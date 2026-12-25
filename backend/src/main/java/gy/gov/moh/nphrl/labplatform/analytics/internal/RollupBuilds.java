package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.analytics.RollupReadiness;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The rollup builds (plan S2.4a) and the {@link RollupReadiness} they drive. A named infrastructure entry point that
 * opens system scopes (allow-listed in {@code DataAccessArchitectureTest}):
 *
 * <ul>
 *   <li><b>Initial build</b> ({@code SystemScope("rollups-init")}), when the application is ready: recomputes every
 *       key that has raw results (or rollup rows) but no progress marker, key by key, each in its own transaction
 *       under the key's lock. Markers make it resumable: a build stopped by a shutdown continues with the remaining
 *       keys at the next start, and a database seeded before rollups existed is covered without reseeding. When no
 *       key is pending at startup, the rollups are ready at once.
 *   <li><b>Full rebuild</b> ({@code SystemScope("rollups-rebuild")}): deletes every marker, then runs the same build.
 *       Requested after the synthetic seed wrote data ({@link RollupBulkLoadListener}) and on demand with
 *       {@code --labplatform.rollups.rebuild=full}. A request while a build runs restarts it.
 *   <li><b>Nightly rebuild</b> ({@code SystemScope("rollups-nightly")}): at 02:00 America/Guyana, recomputes every
 *       key of the last {@value #NIGHTLY_DAYS} Guyana days (today included), marked or not. It repairs drift and does
 *       not affect readiness.
 * </ul>
 *
 * <p>Readiness: not ready from startup until the initial build is complete, and from a full-rebuild request until
 * that build is complete. A key that fails is logged (exception type only) and retried after
 * {@link #RETRY_DELAY}; readiness stays down until every key has been built.
 *
 * <p>All builds run one at a time on a single background thread ({@code rollup-build}), so a nightly rebuild never
 * overlaps a full one; recomputes from other threads (the listener of step S2.4b) are serialised per key by the
 * advisory lock. On shutdown the current key finishes and the build stops; the markers record what was done.
 */
@Component
class RollupBuilds implements RollupReadiness, DisposableBean {

    // Scope reasons are logged ("System scope opened: …"). "rollups-", not "rollup-": "p-" and six letters is the
    // patient-code shape, which the log's identifier scrubber replaces (plan D204; ScopeReasonsTest).
    static final String INIT_REASON = "rollups-init";
    static final String REBUILD_REASON = "rollups-rebuild";
    static final String NIGHTLY_REASON = "rollups-nightly";

    /** Days covered by the nightly rebuild, ending today (Guyana). */
    static final int NIGHTLY_DAYS = 90;

    /** Cron of the nightly rebuild (02:00), in {@link #NIGHTLY_ZONE}. */
    static final String NIGHTLY_CRON = "0 0 2 * * *";

    static final String NIGHTLY_ZONE = "America/Guyana";

    /** Wait before a build with failed keys is retried. */
    static final Duration RETRY_DELAY = Duration.ofSeconds(30);

    private static final Logger log = LoggerFactory.getLogger(RollupBuilds.class);

    private final RollupService service;
    private final RollupProperties properties;
    private final Clock clock;
    private final ScheduledExecutorService executor;

    // Guarded by this.
    private boolean ready;
    private boolean jobActive;
    private boolean fullRequested;
    private boolean retryFull;

    private volatile boolean restartRequested;
    private volatile boolean stopping;

    RollupBuilds(RollupService service, RollupProperties properties, ObjectProvider<Clock> clock) {
        this.service = service;
        this.properties = properties;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
        ScheduledThreadPoolExecutor buildThread = new ScheduledThreadPoolExecutor(1, work -> {
            // A platform thread on purpose: interrupting a virtual thread would close its database socket.
            Thread thread = new Thread(work, "rollup-build");
            thread.setDaemon(true);
            return thread;
        });
        // On shutdown, queued work (a waiting retry or nightly rebuild) is dropped; the running key finishes.
        buildThread.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        this.executor = buildThread;
    }

    @Override
    public synchronized boolean isReady() {
        return ready;
    }

    /** Starts the initial build, or a full rebuild with {@code --labplatform.rollups.rebuild=full}. */
    @EventListener(ApplicationReadyEvent.class)
    void onApplicationReady() {
        if (properties.fullRebuild()) {
            log.info("Full rollup rebuild requested at startup");
            requestFullRebuild();
        } else {
            startInitialBuild();
        }
    }

    /**
     * Checks for unbuilt keys now: none means ready at once; otherwise the initial build runs in the background.
     * Does nothing while a build is already active.
     */
    void startInitialBuild() {
        int pending = AccessContextHolder.callInSystemScope(
                INIT_REASON, () -> service.pendingKeys().size());
        synchronized (this) {
            if (jobActive) {
                return;
            }
            if (pending == 0) {
                ready = true;
                log.info("Daily rollups ready: no keys to build");
                return;
            }
            jobActive = true;
            log.info("Daily rollups: initial build of {} keys started", pending);
            schedule(Duration.ZERO);
        }
    }

    /**
     * Deletes every progress marker and rebuilds every key in the background; readiness is down until it completes.
     * A request while a build runs makes that build start over.
     */
    void requestFullRebuild() {
        synchronized (this) {
            ready = false;
            fullRequested = true;
            if (jobActive) {
                restartRequested = true;
                return;
            }
            jobActive = true;
            schedule(Duration.ZERO);
        }
    }

    /** The nightly rebuild of the last {@value #NIGHTLY_DAYS} days, on the build thread. */
    @Scheduled(cron = "${labplatform.rollups.nightly-cron:" + NIGHTLY_CRON + "}", zone = NIGHTLY_ZONE)
    void nightly() {
        try {
            submitNightlyRebuild();
        } catch (RejectedExecutionException shuttingDown) {
            log.debug("Nightly rollup rebuild skipped: the application is stopping");
        }
    }

    /**
     * Queues the nightly rebuild on the build thread (after any running build).
     *
     * @return the number of keys recomputed, when done
     */
    Future<Integer> submitNightlyRebuild() {
        return executor.submit(this::rebuildRecent);
    }

    @Override
    public void destroy() throws InterruptedException {
        stopping = true;
        executor.shutdown();
        if (!executor.awaitTermination(60, TimeUnit.SECONDS)) {
            log.warn("Daily rollup build did not stop within 60 s");
            executor.shutdownNow();
        }
    }

    /** True once shutdown has begun: no further key is started. */
    boolean isStopping() {
        return stopping;
    }

    private void schedule(Duration delay) {
        try {
            executor.schedule(this::runBuild, delay.toMillis(), TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException shuttingDown) {
            jobActive = false;
        }
    }

    /** The build job: repeats while restarts are requested, then sets readiness or schedules a retry. */
    private void runBuild() {
        while (true) {
            boolean full;
            synchronized (this) {
                full = fullRequested || retryFull;
                fullRequested = false;
                retryFull = false;
                restartRequested = false;
            }
            long started = System.nanoTime();
            Outcome outcome;
            try {
                outcome = AccessContextHolder.callInSystemScope(full ? REBUILD_REASON : INIT_REASON, () -> build(full));
            } catch (RuntimeException failure) {
                log.warn("Daily rollup build failed ({})", failure.getClass().getSimpleName());
                outcome = new Outcome(0, 1, false);
                if (full) {
                    // The markers may not have been cleared: the retry must still be a full rebuild.
                    synchronized (this) {
                        retryFull = true;
                    }
                }
            }
            synchronized (this) {
                if (stopping) {
                    jobActive = false;
                    log.info(
                            "Daily rollup build stopped by shutdown after {} keys; it resumes at the next start",
                            outcome.built());
                    return;
                }
                if (fullRequested || restartRequested) {
                    continue;
                }
                if (outcome.finished() && outcome.failed() == 0) {
                    ready = true;
                    jobActive = false;
                    log.info(
                            "Daily rollups ready: {} keys built in {} ms",
                            outcome.built(),
                            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
                    return;
                }
                log.warn(
                        "Daily rollup build incomplete ({} keys failed); retrying in {} s",
                        outcome.failed(),
                        RETRY_DELAY.toSeconds());
                schedule(RETRY_DELAY);
                return;
            }
        }
    }

    private Outcome build(boolean full) {
        if (full) {
            service.clearMarkers();
        }
        List<RollupKey> keys = service.pendingKeys();
        int built = 0;
        int failed = 0;
        for (RollupKey key : keys) {
            if (stopping || restartRequested) {
                return new Outcome(built, failed, false);
            }
            try {
                service.recompute(key);
                built++;
            } catch (RuntimeException failure) {
                failed++;
                log.warn("Daily rollup key failed ({})", failure.getClass().getSimpleName());
            }
        }
        return new Outcome(built, failed, true);
    }

    private int rebuildRecent() {
        LocalDate today = LocalDate.now(clock.withZone(RollupKey.ZONE));
        LocalDate from = today.minusDays(NIGHTLY_DAYS - 1L);
        return AccessContextHolder.callInSystemScope(NIGHTLY_REASON, () -> {
            int built = 0;
            int failed = 0;
            for (RollupKey key : service.keysFrom(from)) {
                if (stopping) {
                    break;
                }
                try {
                    service.recompute(key);
                    built++;
                } catch (RuntimeException failure) {
                    failed++;
                    log.warn("Daily rollup key failed ({})", failure.getClass().getSimpleName());
                }
            }
            log.info("Nightly rollup rebuild: {} keys recomputed, {} failed", built, failed);
            return built;
        });
    }

    /**
     * @param finished true if every key was attempted (not stopped or restarted)
     */
    private record Outcome(int built, int failed, boolean finished) {}
}
