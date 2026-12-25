package gy.gov.moh.nphrl.labplatform.jobs.internal;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Whether this start may switch the daily purge of finished jobs off (main-application plan, Amendment 18, D214).
 *
 * <p><b>The rule.</b> The purge is switched off when the bound {@code labplatform.jobs.purge-cron} is {@code -}, or
 * when the environment resolves the schedule's own placeholder ({@link JobMaintenance#PURGE_SCHEDULE}) to {@code -}.
 * Then the start is refused unless the set of active profiles ({@link Environment#getActiveProfiles()}, compared as a set) is
 * exactly {@code {test}} or exactly {@code {ci}}: no profile (a deployment), {@code dev}, {@code demo}, any mixed set
 * such as {@code ci,test}, and any other name are refused. A profile that is only a default is not active and does not
 * count. Switched off, done and given-up jobs, with the texts they carry, are kept until someone removes them.
 *
 * <p><b>How.</b> The check runs in the constructor, as {@code QcBackfill}'s switch does: the context creates this bean
 * with the other singletons, so a refused start stops before the application is ready, before the web server listens
 * and before any schedule runs. The refusal is a {@link PurgeSwitchRefusedException}, which
 * {@link PurgeSwitchRefusedFailureAnalyzer} turns into Spring Boot's "APPLICATION FAILED TO START" report with
 * {@link #SWITCH_REFUSED} and {@link #SWITCH_REFUSED_ACTION}. When the switch is allowed, this class alone logs
 * {@link #PURGE_SWITCHED_OFF_WARNING} once at WARN, after the check, so a refused start never prints it. Nothing from
 * the environment is printed: the only value refused is {@code -}, which the texts name as the setting's form.
 *
 * <p><b>Never skipped.</b> Two things make sure the check runs in every start (review of M2-U3, round 1): the bean is
 * {@code @Lazy(false)}, so {@code spring.main.lazy-initialization=true} does not make it lazy (Spring Boot's
 * {@code LazyInitializationBeanFactoryPostProcessor} leaves a bean definition alone whose laziness is set), and
 * {@link JobMaintenance}, which Spring Boot keeps eager under lazy initialisation because it has a {@code @Scheduled}
 * method, takes it in its constructor. The bean has no condition and its package is the application's own.
 *
 * <p>The record ({@link JobsProperties}) still accepts {@code -} in any environment: its rule is about the form of the
 * value. This class holds the environment rule.
 */
@Component
@Lazy(false)
class PurgeSwitchGuard {

    private static final Logger log = LoggerFactory.getLogger(PurgeSwitchGuard.class);

    /** The only sets of active profiles in which the purge may be switched off: exactly test, or exactly ci. */
    static final Set<Set<String>> SWITCH_PROFILES = Set.of(Set.of("test"), Set.of("ci"));

    static final String SWITCH_REFUSED = "labplatform.jobs.purge-cron=- is allowed only in the test profile or the ci"
            + " profile, each alone: done and given-up background jobs would be kept without limit.";

    static final String SWITCH_REFUSED_ACTION = "Remove labplatform.jobs.purge-cron (LABPLATFORM_JOBS_PURGECRON) so"
            + " that the purge runs daily at 03:30 Guyana time, or set it to another cron expression.";

    /** Logged once at WARN when a start in {@code {test}} or {@code {ci}} switches the purge off. */
    static final String PURGE_SWITCHED_OFF_WARNING =
            "The daily purge of finished background jobs is switched off (labplatform.jobs.purge-cron=-)";

    /**
     * @throws PurgeSwitchRefusedException if the purge is switched off and the active profiles are not exactly
     *     {@code test} or exactly {@code ci}
     */
    PurgeSwitchGuard(JobsProperties properties, Environment environment) {
        if (!switchedOff(properties, environment)) {
            return;
        }
        Set<String> active = new HashSet<>(Arrays.asList(environment.getActiveProfiles()));
        if (!SWITCH_PROFILES.contains(active)) {
            throw new PurgeSwitchRefusedException();
        }
        // Only after the check: a refused start never prints this line.
        log.warn(PURGE_SWITCHED_OFF_WARNING);
    }

    /** The bound setting, or the schedule's own placeholder as the environment resolves it, is {@code -}. */
    private static boolean switchedOff(JobsProperties properties, Environment environment) {
        return JobsProperties.CRON_DISABLED.equals(properties.purgeCron())
                || JobsProperties.CRON_DISABLED.equals(environment.resolvePlaceholders(JobMaintenance.PURGE_SCHEDULE));
    }
}
