package gy.gov.moh.nphrl.labplatform.retention.internal;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;

/**
 * Whether this start may switch the daily retention job off, or give it a schedule that fires too seldom
 * (main-application plan, section 5d, part (g); step M4.16a; the {@code PurgeSwitchGuard} pattern of Amendment 18,
 * D214; the rare schedule from the privacy review of unit M4-C1c, note 5).
 *
 * <p><b>The rule.</b> The job is switched off when the bound {@code labplatform.retention.cron} is {@code -}, or when the
 * environment resolves the schedule's own placeholder ({@link RetentionJob#SCHEDULE}) to {@code -}. Then the start is
 * refused unless the set of active profiles is exactly {@code {test}} or exactly {@code {ci}}: no profile (a
 * deployment), {@code dev}, {@code demo}, any mixed set and any other name are refused. Switched off, the rows of every
 * target, and the texts some of them hold, are kept without limit.
 *
 * <p><b>A schedule that fires too seldom.</b> Outside exactly {@code {test}} and exactly {@code {ci}}, a schedule that
 * is not {@code -} is also refused when it never fires, or when any two of its consecutive run times are more than
 * {@link #LONGEST_GAP} apart: a yearly cron, one for 30 February, or one that runs daily in January only would keep rows
 * as surely as {@code -}, with no refusal. Every other day at a fixed time is exactly 48 hours and is allowed.
 *
 * <p><b>The walk</b> ({@link #measure}; code review round 2 of unit M4-C1c, finding 4). It walks the run times from
 * {@link #CADENCE_FROM} (00:00 on 1 January 2026, Guyana time) to the first run at or after the end of
 * {@link #CYCLE_YEARS} years. A cron expression names seconds, minutes, hours, days of the month, months and weekdays,
 * never a year, and from 1901 to 2099 the calendar, weekdays and leap days included, repeats every 28 years; Guyana has
 * no daylight saving. So every gap the schedule ever leaves before 2100 has a copy inside the walk, and the walk sees
 * every gap inside it; the start of the walk counts as a run, and the gap from it to the first real run is never longer
 * than the real gap around it. The answer is therefore exact, not a sample. It skips ahead without missing a gap: from
 * a run {@code r} it asks for the first run after {@code r + 24h}; when that run is no later than {@code r + 48h}, no two
 * consecutive runs between them can be more than 48 hours apart, so it moves there (more than 24 hours on, one call).
 * Otherwise no run falls in {@code (r + 24h, r + 48h]}, and the gap that decides ends at that run: it starts at the last
 * run up to {@code r + 24h}, found by a binary search over whole seconds (cron run times fall on whole seconds).
 *
 * <p><b>Its bound.</b> Each step moves more than 24 hours, so there are at most {@link #DAYS_IN_CYCLE} (10,227) steps,
 * each of at most two calls and {@link #SEARCH_CALLS} (17) for the search: at most {@link #CALL_LIMIT} calls to
 * {@link CronExpression#next}. A schedule that runs at least every 24 hours (daily, hourly, every minute, every second)
 * never searches and needs at most one call per day of the walk. A walk that reached the limit would count as a
 * schedule that never fires again and be refused (fail closed); by the count above it cannot.
 *
 * <p><b>How.</b> The checks run in the constructor, so a refused start stops before the application is ready. Each
 * refusal is a {@link RetentionStartRefusedException} with fixed texts ({@link #SWITCH_REFUSED},
 * {@link #CADENCE_REFUSED} and their actions) naming the setting, never its value. When the switch is allowed, this
 * class alone logs {@link #SWITCHED_OFF_WARNING} once at WARN, after the check. Nothing from the environment is
 * printed.
 *
 * <p><b>Never skipped.</b> The bean is {@code @Lazy(false)}, and {@link RetentionJob} (eager itself, with a
 * {@code @Scheduled} method) takes it in its constructor, so lazy initialisation cannot postpone the check.
 */
@Component
@Lazy(false)
class RetentionSwitchGuard {

    private static final Logger log = LoggerFactory.getLogger(RetentionSwitchGuard.class);

    /** The only sets of active profiles in which the job may be switched off: exactly test, or exactly ci. */
    static final Set<Set<String>> SWITCH_PROFILES = Set.of(Set.of("test"), Set.of("ci"));

    static final String SWITCH_REFUSED = "labplatform.retention.cron=- is allowed only in the test profile or the ci"
            + " profile, each alone: old rows of every retention target would be kept without limit.";

    static final String SWITCH_REFUSED_ACTION = "Remove labplatform.retention.cron (LABPLATFORM_RETENTION_CRON) so that"
            + " the retention job runs daily at 03:45 Guyana time, or set it to another cron expression.";

    /** Where the walk starts: 00:00 on 1 January 2026 in Guyana time (a fixed instant, so every start checks alike). */
    static final Instant CADENCE_FROM = Instant.parse("2026-01-01T04:00:00Z");

    /** How long the walk is: the calendar's cycle of weekdays and leap days from 1901 to 2099. */
    static final int CYCLE_YEARS = 28;

    /** The longest gap allowed between two consecutive run times: the health contributor's window. */
    static final Duration LONGEST_GAP = RetentionJob.HEALTH_WINDOW;

    /** Half of {@link #LONGEST_GAP}: how far ahead each step of the walk asks. */
    private static final Duration HALF_GAP = LONGEST_GAP.dividedBy(2);

    /** The days the walk covers (10,227: 28 years with seven leap days). */
    static final long DAYS_IN_CYCLE = ChronoUnit.DAYS.between(start(), start().plusYears(CYCLE_YEARS));

    /** The most calls one binary search over {@link #HALF_GAP}'s whole seconds needs (17 for 86,400). */
    static final int SEARCH_CALLS = Long.SIZE - Long.numberOfLeadingZeros(HALF_GAP.toSeconds());

    /** The most calls to {@link CronExpression#next} one walk can make (see the class note). */
    static final long CALL_LIMIT = (2L + SEARCH_CALLS) * DAYS_IN_CYCLE;

    static final String CADENCE_REFUSED = "labplatform.retention.cron never fires, or leaves more than 48 hours between"
            + " two of its run times: old rows of every retention target would be kept far past their time.";

    static final String CADENCE_REFUSED_ACTION = "Set labplatform.retention.cron (LABPLATFORM_RETENTION_CRON) to a cron"
            + " expression that runs at least once every 48 hours, or remove it so that the job runs daily at 03:45"
            + " Guyana time.";

    /** Logged once at WARN when a start in {@code {test}} or {@code {ci}} switches the job off. */
    static final String SWITCHED_OFF_WARNING = "The daily retention job is switched off (labplatform.retention.cron=-)";

    /**
     * @throws RetentionStartRefusedException if the job is switched off, or its schedule fires too seldom, and the
     *     active profiles are not exactly {@code test} or exactly {@code ci}
     */
    RetentionSwitchGuard(RetentionProperties properties, Environment environment) {
        Set<String> active = new HashSet<>(Arrays.asList(environment.getActiveProfiles()));
        boolean exempt = SWITCH_PROFILES.contains(active);
        String schedule = environment.resolvePlaceholders(RetentionJob.SCHEDULE);
        if (properties.switchedOff() || RetentionProperties.CRON_DISABLED.equals(schedule)) {
            if (!exempt) {
                throw new RetentionStartRefusedException(SWITCH_REFUSED, SWITCH_REFUSED_ACTION);
            }
            // Only after the check: a refused start never prints this line.
            log.warn(SWITCHED_OFF_WARNING);
            return;
        }
        // The bound record is walked only when it differs from the resolved schedule (same text, same answer).
        if (!exempt
                && (firesTooSeldom(schedule)
                        || (!schedule.equals(properties.cron()) && firesTooSeldom(properties.cron())))) {
            throw new RetentionStartRefusedException(CADENCE_REFUSED, CADENCE_REFUSED_ACTION);
        }
    }

    /**
     * Whether {@code cron} never fires, or leaves more than {@link #LONGEST_GAP} between two consecutive run times (in
     * Guyana time; the walk of the class note). A text that is not a valid expression counts as never firing (no parser
     * message, which would hold the value, is reached).
     */
    static boolean firesTooSeldom(String cron) {
        return measure(cron).tooSeldom();
    }

    /** The answer of one walk, and how many calls to {@link CronExpression#next} it made. */
    record Cadence(boolean tooSeldom, long calls) {}

    /** The walk of the class note over {@code cron}. */
    static Cadence measure(String cron) {
        if (!CronExpression.isValidExpression(cron)) {
            return new Cadence(true, 0);
        }
        Walk walk = new Walk(CronExpression.parse(cron));
        boolean tooSeldom = walk.findsAGapOverTheLongest();
        return new Cadence(tooSeldom, walk.calls);
    }

    private static ZonedDateTime start() {
        return ZonedDateTime.ofInstant(CADENCE_FROM, ZoneId.of(RetentionJob.ZONE));
    }

    /** One walk over one expression, counting its calls. */
    private static final class Walk {

        private final CronExpression expression;

        private long calls;

        Walk(CronExpression expression) {
            this.expression = expression;
        }

        boolean findsAGapOverTheLongest() {
            ZonedDateTime end = start().plusYears(CYCLE_YEARS);
            // The start counts as a run: the gap from it to the first run is never longer than the real gap around it.
            ZonedDateTime run = start();
            while (run.isBefore(end)) {
                ZonedDateTime far = next(run.plus(HALF_GAP));
                if (far == null) {
                    return true;
                }
                if (!far.isAfter(run.plus(LONGEST_GAP))) {
                    // Every two consecutive runs in [run, far] are at most far - run <= 48 hours apart.
                    run = far;
                    continue;
                }
                // No run in (run + 24h, run + 48h]: the gap that decides ends at far.
                ZonedDateTime near = next(run);
                if (near == null || near.isAfter(run.plus(HALF_GAP))) {
                    return true;
                }
                ZonedDateTime last = lastRunUpTo(near, run.plus(HALF_GAP));
                if (last == null || Duration.between(last, far).compareTo(LONGEST_GAP) > 0) {
                    return true;
                }
                run = far;
            }
            return false;
        }

        /**
         * The last run in {@code [first, until]}, where {@code first} is a run and both are whole seconds; null when the
         * walk reached its limit.
         */
        private ZonedDateTime lastRunUpTo(ZonedDateTime first, ZonedDateTime until) {
            // Invariant: first + low is a run; no run falls in (first + high, until].
            long low = 0;
            long high = Duration.between(first, until).toSeconds();
            while (low < high) {
                long middle = low + (high - low + 1) / 2;
                ZonedDateTime atOrAfter = next(first.plusSeconds(middle - 1));
                if (atOrAfter == null) {
                    return null;
                }
                if (atOrAfter.isAfter(until)) {
                    high = middle - 1;
                } else {
                    low = Duration.between(first, atOrAfter).toSeconds();
                }
            }
            return first.plusSeconds(low);
        }

        /** The first run strictly after {@code after}; null when there is none, or when the walk reached its limit. */
        private ZonedDateTime next(ZonedDateTime after) {
            if (calls >= CALL_LIMIT) {
                return null;
            }
            calls++;
            return expression.next(after);
        }
    }
}
