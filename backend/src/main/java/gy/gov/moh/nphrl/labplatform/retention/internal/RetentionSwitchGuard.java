package gy.gov.moh.nphrl.labplatform.retention.internal;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Whether this start may switch the daily retention job off (main-application plan, section 5d, part (g); step M4.16a;
 * the {@code PurgeSwitchGuard} pattern of Amendment 18, D214).
 *
 * <p><b>The rule.</b> The job is switched off when the bound {@code labplatform.retention.cron} is {@code -}, or when the
 * environment resolves the schedule's own placeholder ({@link RetentionJob#SCHEDULE}) to {@code -}. Then the start is
 * refused unless the set of active profiles is exactly {@code {test}} or exactly {@code {ci}}: no profile (a
 * deployment), {@code dev}, {@code demo}, any mixed set and any other name are refused. Switched off, the rows of every
 * target, and the texts some of them hold, are kept without limit.
 *
 * <p><b>How.</b> The check runs in the constructor, so a refused start stops before the application is ready. The
 * refusal is a {@link RetentionStartRefusedException} with {@link #SWITCH_REFUSED} and {@link #SWITCH_REFUSED_ACTION}.
 * When the switch is allowed, this class alone logs {@link #SWITCHED_OFF_WARNING} once at WARN, after the check.
 * Nothing from the environment is printed.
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

    /** Logged once at WARN when a start in {@code {test}} or {@code {ci}} switches the job off. */
    static final String SWITCHED_OFF_WARNING = "The daily retention job is switched off (labplatform.retention.cron=-)";

    /**
     * @throws RetentionStartRefusedException if the job is switched off and the active profiles are not exactly
     *     {@code test} or exactly {@code ci}
     */
    RetentionSwitchGuard(RetentionProperties properties, Environment environment) {
        if (!switchedOff(properties, environment)) {
            return;
        }
        Set<String> active = new HashSet<>(Arrays.asList(environment.getActiveProfiles()));
        if (!SWITCH_PROFILES.contains(active)) {
            throw new RetentionStartRefusedException(SWITCH_REFUSED, SWITCH_REFUSED_ACTION);
        }
        // Only after the check: a refused start never prints this line.
        log.warn(SWITCHED_OFF_WARNING);
    }

    private static boolean switchedOff(RetentionProperties properties, Environment environment) {
        return properties.switchedOff()
                || RetentionProperties.CRON_DISABLED.equals(environment.resolvePlaceholders(RetentionJob.SCHEDULE));
    }
}
