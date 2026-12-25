package gy.gov.moh.nphrl.labplatform.retention.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.retention.RetentionClock;
import gy.gov.moh.nphrl.labplatform.retention.RetentionPeriods;
import gy.gov.moh.nphrl.labplatform.shared.RetentionPeriod;
import gy.gov.moh.nphrl.labplatform.shared.RetentionPurged;
import gy.gov.moh.nphrl.labplatform.shared.RetentionSource;
import gy.gov.moh.nphrl.labplatform.shared.RetentionTarget;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.time.Duration;
import java.time.Instant;
import java.time.Period;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The daily retention job (main-application plan, section 5d, part (g); step M4.16a): purges every registered
 * {@link RetentionTarget}'s rows older than its keeping time, and records each purge.
 *
 * <ul>
 *   <li><b>The targets.</b> Every {@link RetentionTarget} bean of the context, whichever module declares it; a target
 *       registered by another track runs from the day it merges. Its keeping time comes from {@link RetentionPeriods} by
 *       its {@link RetentionTarget#name()}: in main code the settings record {@link RetentionProperties} only.
 *   <li><b>The start check</b> ({@link #afterSingletonsInstantiated()}, which lazy initialisation cannot postpone: this
 *       bean is {@code @Lazy(false)}, and Spring Boot keeps a bean with a {@code @Scheduled} method eager anyway). The
 *       start is refused, with a fixed message naming the target's code and never a value, when a target's name has no
 *       period ({@link #NO_PERIOD}), is not a kebab-case code ({@link #NAME_NOT_A_CODE}, naming the target's class
 *       instead), or is used by two targets ({@link #NAME_TWICE}).
 *   <li><b>A run</b> ({@link #run()}; daily on {@code labplatform.retention.cron}, by default {@value
 *       RetentionProperties#DEFAULT_CRON} in Guyana time). Refused inside an access scope or a transaction: it is the
 *       scheduler's (and the tests'). In a system scope {@value #SCOPE_REASON} (on {@code SYSTEM_SCOPE_ALLOW_LIST}),
 *       for each target in a transaction of its own: a target set to {@code keep} is skipped with no row; otherwise
 *       {@code pg_try_advisory_xact_lock} on the target's lock (another instance running the same target holds it:
 *       this run skips the target and writes no row for it); the cutoff, a calendar subtraction in Guyana time
 *       ({@link #cutoff}; plan Erratum 2, E2-6); {@link RetentionTarget#purgeOlderThan}; and one
 *       {@code RetentionPurged} event, published in the same transaction, so the audit module's listener writes
 *       {@code RETENTION_PURGED} in it: the purge and its record commit together, and a run that deleted 0 rows still
 *       leaves its row.
 *   <li><b>A failing target</b> is rolled back, logged at ERROR by its code and the failure's simple class name only
 *       (never a message, cause or stack: the {@code JobMaintenance} pattern), and the other targets still run. A run in
 *       which no target failed is a successful run; the health contributor {@code retention}
 *       ({@link RetentionHealthIndicator}) is DOWN when none has succeeded for {@link #HEALTH_WINDOW}.
 * </ul>
 *
 * <p>Its only SQL is the advisory lock (allow-listed for native SQL in {@code DataAccessArchitectureTest}); it reads and
 * writes no table itself. Its log lines hold target codes and counts only.
 */
@Component
@Lazy(false)
class RetentionJob implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(RetentionJob.class);

    /** The reason of the job's system scope (a kebab-case code; {@code ScopeReasonsTest}). */
    static final String SCOPE_REASON = "retention";

    /** The cron is read, and every cutoff computed, in Guyana time. */
    static final String ZONE = "America/Guyana";

    private static final ZoneId GUYANA = ZoneId.of(ZONE);

    /**
     * The job's schedule: {@code labplatform.retention.cron}, with the record's default. {@link RetentionSwitchGuard}
     * resolves the same placeholder, so it sees what the scheduler will see.
     */
    static final String SCHEDULE = "${labplatform.retention.cron:" + RetentionProperties.DEFAULT_CRON + "}";

    /** The health contributor is DOWN when no run has succeeded for longer than this (DEFERRED 34's proposal). */
    static final Duration HEALTH_WINDOW = Duration.ofHours(48);

    /** The lock of one target: transaction-scoped, released when its transaction ends; never waits. */
    private static final String TRY_LOCK = "SELECT pg_try_advisory_xact_lock(hashtextextended(:lockName, 0))";

    /** The prefix of every target's lock name, so it cannot meet another module's advisory lock. */
    static final String LOCK_PREFIX = "retention:";

    /** A target's name: a kebab-case code of at most 64 characters (it is a setting's name and an event code). */
    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9]*(-[a-z0-9]+)*");

    private static final int MAX_NAME_LENGTH = 64;

    /** Refusal: a target whose name has no keeping time. Formatted with the target's code. */
    static final String NO_PERIOD =
            "The retention target %s has no keeping time: no labplatform.retention setting has that name.";

    static final String NO_PERIOD_ACTION =
            "Add the setting to RetentionProperties in the step that adds the target, or,"
                    + " in a test, supply its period through a test RetentionPeriods bean.";

    /** Refusal: a target whose name is not a kebab-case code. Formatted with the target's simple class name. */
    static final String NAME_NOT_A_CODE = "The retention target of class %s has a name that is not a kebab-case code.";

    /** Refusal: two targets with one name. Formatted with the target's code. */
    static final String NAME_TWICE = "Two retention targets are named %s.";

    static final String NAME_ACTION = "Give every RetentionTarget its own fixed kebab-case name.";

    /** Refusal of a run inside an access scope or a transaction: the job is the scheduler's (and the tests'). */
    static final String RUN_REFUSED = "The retention job runs without an access scope and outside any transaction.";

    private final List<RetentionTarget> targets;
    private final RetentionPeriods periods;
    private final RetentionClock clock;
    private final JdbcClient jdbc;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate ownTransaction;

    /** The start of this instance, then the time of the last run in which no target failed. */
    private volatile Instant lastSuccess;

    /**
     * @param switchGuard the guard of {@code labplatform.retention.cron=-}: a real dependency, so the check has run, and
     *     refused the start if it must, before this bean exists
     */
    RetentionJob(
            ObjectProvider<RetentionTarget> targets,
            RetentionPeriods periods,
            RetentionClock clock,
            JdbcClient jdbc,
            PlatformTransactionManager transactionManager,
            ApplicationEventPublisher events,
            RetentionSwitchGuard switchGuard) {
        Objects.requireNonNull(switchGuard, "The retention job's switch guard must exist before the job.");
        this.targets = targets.orderedStream().toList();
        this.periods = periods;
        this.clock = clock;
        this.jdbc = jdbc;
        this.events = events;
        this.ownTransaction = new TransactionTemplate(transactionManager);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.lastSuccess = clock.now();
    }

    /**
     * The start check: every target has a kebab-case name of its own and a keeping time.
     *
     * @throws RetentionStartRefusedException otherwise
     */
    @Override
    public void afterSingletonsInstantiated() {
        Set<String> seen = new HashSet<>();
        for (RetentionTarget target : targets) {
            String name = target.name();
            if (name == null
                    || name.length() > MAX_NAME_LENGTH
                    || !NAME.matcher(name).matches()) {
                throw new RetentionStartRefusedException(
                        String.format(NAME_NOT_A_CODE, target.getClass().getSimpleName()), NAME_ACTION);
            }
            if (!seen.add(name)) {
                throw new RetentionStartRefusedException(String.format(NAME_TWICE, name), NAME_ACTION);
            }
            if (periods.periodFor(name).isEmpty()) {
                throw new RetentionStartRefusedException(String.format(NO_PERIOD, name), NO_PERIOD_ACTION);
            }
        }
    }

    /** What one run did with one target. */
    enum Outcome {
        /** Purged and recorded (also with 0 rows). */
        PURGED,
        /** Set to {@code keep}: nothing done, no row. */
        KEPT,
        /** Another run held the target's lock: nothing done, no row. */
        LOCKED,
        /** Failed and rolled back: no row. */
        FAILED
    }

    /** One target's outcome in a run, with the rows deleted (0 unless {@link Outcome#PURGED}). */
    record TargetRun(String target, Outcome outcome, long rows) {}

    /**
     * The schedule. Whatever the run throws, an {@link Error} included, is caught and logged at ERROR by its class name
     * only, and the next day's run tries again.
     */
    @Scheduled(cron = SCHEDULE, zone = ZONE)
    void scheduled() {
        try {
            run();
        } catch (Throwable failure) {
            log.error("The retention job failed ({}); it runs again at its next time", simpleName(failure));
        }
    }

    /**
     * One run over every target.
     *
     * @return each target's outcome, in the targets' order
     * @throws IllegalStateException if called while an access scope or a transaction is open on this thread
     */
    List<TargetRun> run() {
        if (AccessContextHolder.current().isPresent()
                || TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(RUN_REFUSED);
        }
        return AccessContextHolder.callInSystemScope(SCOPE_REASON, () -> {
            Instant now = clock.now().truncatedTo(ChronoUnit.MICROS);
            List<TargetRun> runs = new ArrayList<>();
            boolean failed = false;
            for (RetentionTarget target : targets) {
                TargetRun result = runOne(target, now);
                runs.add(result);
                failed |= result.outcome() == Outcome.FAILED;
            }
            if (!failed) {
                lastSuccess = now;
            }
            return List.copyOf(runs);
        });
    }

    /** One target, in a transaction of its own; a failure is caught here so that the others still run. */
    private TargetRun runOne(RetentionTarget target, Instant now) {
        String name = target.name();
        try {
            Optional<RetentionPeriod> period = periods.periodFor(name);
            if (period.isEmpty()) {
                // The start check makes this impossible; counted as a failure if a period went missing since.
                throw new IllegalStateException("A retention target has no keeping time.");
            }
            if (period.get().keeps()) {
                return new TargetRun(name, Outcome.KEPT, 0);
            }
            Instant cutoff = cutoff(now, period.get().period());
            TargetRun result = ownTransaction.execute(status -> purgeOne(target, name, cutoff, now));
            if (result.outcome() == Outcome.PURGED) {
                log.info("Retention target {}: {} rows removed", name, result.rows());
            }
            return result;
        } catch (Throwable failure) {
            // At ERROR: rows stay past their time until a run succeeds. The code and the class name only.
            log.error("The retention target {} failed ({}); the other targets still run", name, simpleName(failure));
            return new TargetRun(name, Outcome.FAILED, 0);
        }
    }

    /** Inside the target's transaction: its lock, its purge, its record. */
    private TargetRun purgeOne(RetentionTarget target, String name, Instant cutoff, Instant now) {
        Boolean locked = jdbc.sql(TRY_LOCK)
                .param("lockName", LOCK_PREFIX + name)
                .query(Boolean.class)
                .single();
        if (!Boolean.TRUE.equals(locked)) {
            return new TargetRun(name, Outcome.LOCKED, 0);
        }
        long rows = target.purgeOlderThan(cutoff);
        events.publishEvent(new RetentionPurged(UuidV7.next(), now, name, cutoff, rows, RetentionSource.RETENTION));
        return new TargetRun(name, Outcome.PURGED, rows);
    }

    /**
     * The cutoff of a run at {@code now} for a keeping time of {@code period}: a calendar subtraction in Guyana time
     * (plan Erratum 2, E2-6), because {@code Instant.minus(Period)} refuses a period with years or months, and a
     * subtraction in UTC would land on another day for a period of years from 29 February. Truncated to microseconds,
     * as the database stores times.
     */
    static Instant cutoff(Instant now, Period period) {
        return ZonedDateTime.ofInstant(now, GUYANA).minus(period).toInstant().truncatedTo(ChronoUnit.MICROS);
    }

    /** When the last run in which no target failed ran; the start of this instance before any such run. */
    Instant lastSuccess() {
        return lastSuccess;
    }

    /** The simple class name; an anonymous class has none, so a fixed word stands in for it. */
    private static String simpleName(Throwable failure) {
        String name = failure.getClass().getSimpleName();
        return name.isEmpty() ? "anonymous class" : name;
    }
}
