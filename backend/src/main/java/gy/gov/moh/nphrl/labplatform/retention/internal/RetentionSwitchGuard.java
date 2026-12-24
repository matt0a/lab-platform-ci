package gy.gov.moh.nphrl.labplatform.retention.internal;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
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
 * is not {@code -} is also refused when it never fires, or when its next two run times after {@link #CADENCE_FROM}
 * (read in Guyana time) are more than {@link #LONGEST_GAP} apart: a yearly cron or one for 30 February would keep rows
 * as surely as {@code -}, with no refusal. Only the first gap is measured, so a schedule with uneven gaps (one that
 * skips the end of each month) is not recognised; {@code ENVIRONMENT.md} says so.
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

    /** The instant from which the next two run times are measured (a fixed one, so every start measures alike). */
    static final Instant CADENCE_FROM = Instant.parse("2026-01-01T04:00:00Z");

    /** The longest gap allowed between the next two run times: the health contributor's window. */
    static final Duration LONGEST_GAP = RetentionJob.HEALTH_WINDOW;

    static final String CADENCE_REFUSED = "labplatform.retention.cron never fires, or its next two run times are more"
            + " than 48 hours apart: old rows of every retention target would be kept far past their time.";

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
        if (!exempt && (firesTooSeldom(schedule) || firesTooSeldom(properties.cron()))) {
            throw new RetentionStartRefusedException(CADENCE_REFUSED, CADENCE_REFUSED_ACTION);
        }
    }

    /**
     * Whether {@code cron} never fires, or its next two run times after {@link #CADENCE_FROM} in Guyana time are more
     * than {@link #LONGEST_GAP} apart. A text that is not a valid expression counts as never firing (no parser message,
     * which would hold the value, is reached).
     */
    static boolean firesTooSeldom(String cron) {
        if (!CronExpression.isValidExpression(cron)) {
            return true;
        }
        CronExpression expression = CronExpression.parse(cron);
        ZonedDateTime first = expression.next(ZonedDateTime.ofInstant(CADENCE_FROM, ZoneId.of(RetentionJob.ZONE)));
        if (first == null) {
            return true;
        }
        ZonedDateTime second = expression.next(first);
        return second == null || Duration.between(first, second).compareTo(LONGEST_GAP) > 0;
    }
}
