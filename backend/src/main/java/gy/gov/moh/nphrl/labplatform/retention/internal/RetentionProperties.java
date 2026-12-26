package gy.gov.moh.nphrl.labplatform.retention.internal;

import gy.gov.moh.nphrl.labplatform.retention.RetentionPeriods;
import gy.gov.moh.nphrl.labplatform.shared.RetentionPeriod;
import java.time.Period;
import java.util.Optional;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.scheduling.support.CronExpression;

/**
 * The retention settings (main-application plan, section 5d, part (g); step M4.16a): the one validated record that
 * binds every {@code labplatform.retention.*} setting, and the job's one source of keeping times in main code
 * ({@link RetentionPeriods}, by the target's name).
 *
 * <p><b>The periods are not decided.</b> The Director decides how long each kind of row is kept (plan S4-Q1, design open
 * decision 31). Each default below is the plan's stated assumption to confirm, not a decision; changing one is a
 * setting, not a code change.
 *
 * <p><b>Shape</b> (plan round 5, suggestion 8). Every component is a plain {@code String}: {@code keep} or an ISO-8601
 * period, and the cron. The compact constructor checks each with {@link RetentionPeriod#parse} and its limits, and
 * {@link #periodFor} converts when read. No Spring Boot conversion runs on a value, so nothing but this record's own
 * texts can report one, and every refusal is one of the {@code static final} texts below, which name the setting and
 * its limits and never the value (the way {@code JobsProperties} refuses, D214; {@code RefusedSettingFailureAnalyzer}
 * leaves such a refusal to Spring Boot's report, which prints the text and no value).
 *
 * <p><b>Adding a target's setting.</b> A step that adds a target adds its component here, with its default and limits,
 * its name constant and its line in {@link #periodFor}, in the same step (M4.16, M4.16b and M4.17 do). Stage 5's
 * setting, {@code import-staging}, is bound here from M4.16a, so stage 5 adds only its target.
 *
 * <p>Public only so that a test configuration in another package can delegate to it from its own
 * {@code @Primary} {@link RetentionPeriods} (stage 5's tests); no main class outside this package names it (the
 * module's internals are closed to other modules).
 *
 * @param cron when the job runs, in Guyana time ({@code labplatform.retention.cron}, default
 *     {@value #DEFAULT_CRON}, once a day); {@code -} switches it off, which {@link RetentionSwitchGuard} allows only
 *     in the {@code test} or the {@code ci} profile, each alone. Must be {@code -} or a valid six-field cron.
 * @param projectionAcks how long a projection acknowledgement ({@code projection_ack}, "is my save in the figures yet")
 *     is kept after it completed ({@code labplatform.retention.projection-acks}, default
 *     {@value #DEFAULT_PROJECTION_ACKS}, an assumption to confirm); from {@code P1D} to {@code P90D}.
 * @param importStaging how long stage 5's staged import content is kept after its load reached a final state
 *     ({@code labplatform.retention.import-staging}, default {@value #DEFAULT_IMPORT_STAGING}, an assumption to
 *     confirm); from {@code P1D} to {@code P90D}. Bound from M4.16a; its target is stage 5's.
 */
@ConfigurationProperties("labplatform.retention")
public record RetentionProperties(
        @DefaultValue(RetentionProperties.DEFAULT_CRON) String cron,

        @DefaultValue(RetentionProperties.DEFAULT_PROJECTION_ACKS)
        String projectionAcks,

        @DefaultValue(RetentionProperties.DEFAULT_IMPORT_STAGING)
        String importStaging)
        implements RetentionPeriods {

    /** 03:45 every day, after the purge of finished jobs (03:30); read in {@link RetentionJob#ZONE}. */
    static final String DEFAULT_CRON = "0 45 3 * * *";

    /** The value of {@code labplatform.retention.cron} that switches the job off (Spring's disabled trigger). */
    static final String CRON_DISABLED = "-";

    /**
     * The plan's default, an assumption to confirm (S4-Q1), not a decided period: seven days, as the code keeps
     * completed event publications today.
     */
    static final String DEFAULT_PROJECTION_ACKS = "P7D";

    /** The plan's default, an assumption to confirm (S4-Q1), not a decided period: thirty days after the final state. */
    static final String DEFAULT_IMPORT_STAGING = "P30D";

    /** The target name, and setting, of projection acknowledgements. */
    public static final String PROJECTION_ACKS = "projection-acks";

    /** The target name, and setting, of stage 5's staged import content. */
    public static final String IMPORT_STAGING = "import-staging";

    /** The shortest keeping time of a day-limited setting. */
    static final Period SHORTEST = Period.ofDays(1);

    /** The longest keeping time of a day-limited setting. */
    static final Period LONGEST = Period.ofDays(90);

    static final String INVALID_CRON = "labplatform.retention.cron must be \"-\" or a valid six-field cron expression.";

    static final String INVALID_PROJECTION_ACKS = "labplatform.retention.projection-acks must be an ISO-8601 period"
            + " from P1D to P90D (for example P7D); \"keep\" is not allowed.";

    static final String INVALID_IMPORT_STAGING = "labplatform.retention.import-staging must be an ISO-8601 period"
            + " from P1D to P90D (for example P30D); \"keep\" is not allowed.";

    @ConstructorBinding
    public RetentionProperties {
        if (cron == null) {
            cron = DEFAULT_CRON;
        }
        if (projectionAcks == null) {
            projectionAcks = DEFAULT_PROJECTION_ACKS;
        }
        if (importStaging == null) {
            importStaging = DEFAULT_IMPORT_STAGING;
        }
        // The values themselves are never repeated.
        if (!cron.equals(CRON_DISABLED) && !CronExpression.isValidExpression(cron)) {
            throw new IllegalArgumentException(INVALID_CRON);
        }
        requireDays(projectionAcks, INVALID_PROJECTION_ACKS);
        requireDays(importStaging, INVALID_IMPORT_STAGING);
    }

    /**
     * The keeping time of a bound target name: {@value #PROJECTION_ACKS} and {@value #IMPORT_STAGING}; empty for any
     * other name.
     */
    @Override
    public Optional<RetentionPeriod> periodFor(String name) {
        if (name == null) {
            return Optional.empty();
        }
        return switch (name) {
            case PROJECTION_ACKS -> Optional.of(RetentionPeriod.parse(projectionAcks));
            case IMPORT_STAGING -> Optional.of(RetentionPeriod.parse(importStaging));
            default -> Optional.empty();
        };
    }

    /** Whether the job is switched off ({@code -}). */
    boolean switchedOff() {
        return CRON_DISABLED.equals(cron);
    }

    /** A period from {@link #SHORTEST} to {@link #LONGEST}, not {@code keep}; else {@code refusal}. */
    private static void requireDays(String value, String refusal) {
        RetentionPeriod period;
        try {
            period = RetentionPeriod.parse(value);
        } catch (IllegalArgumentException malformed) {
            throw new IllegalArgumentException(refusal);
        }
        if (period.keeps() || !period.atLeast(SHORTEST) || !period.atMost(LONGEST)) {
            throw new IllegalArgumentException(refusal);
        }
    }
}
