package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The session lifetimes (main-application plan M3.10, section 5a (c), "Time-outs"): an idle limit of 15 minutes by
 * default, configurable from 5 to 60 minutes in whole seconds (so the start's deadline and the renewal's, which adds
 * whole seconds in SQL, always agree); an absolute lifetime of 8 hours (the decision row that replaces D13 for the main
 * application), which may be set shorter, never below the idle limit, but never longer, also in whole seconds (unit
 * M3-U4, final code review, suggestion 1: the session service takes every time at the database's microsecond, so a
 * deadline it computes and returns is exactly the one stored only if the lifetimes it adds have no fraction of a
 * microsecond; whole seconds, as for the idle limit); ended rows kept 7 days by default, from one hour to 90 days (the
 * upper bound of the later {@code labplatform.retention.ended-sessions}, stage 4). The three ranges beyond the plan's
 * words were decided by the main session in unit M3-U4's review round 1 (code finding 6, privacy finding 3), for the
 * next erratum to section 5a. Out of range stops the start with a fixed text naming the setting, never the value.
 *
 * @param idleTimeout how long a session lives without use
 * @param absoluteLifetime how long a session lives at most, whatever the use
 * @param endedRetention how long an ended row is kept before the reaper deletes it
 */
@ConfigurationProperties("labplatform.session")
public record SessionProperties(
        @DefaultValue("PT15M") Duration idleTimeout,
        @DefaultValue("PT8H") Duration absoluteLifetime,
        @DefaultValue("P7D") Duration endedRetention) {

    static final Duration MIN_IDLE = Duration.ofMinutes(5);
    static final Duration MAX_IDLE = Duration.ofMinutes(60);
    static final Duration MAX_ABSOLUTE = Duration.ofHours(8);
    static final Duration MIN_RETENTION = Duration.ofHours(1);
    static final Duration MAX_RETENTION = Duration.ofDays(90);

    // Constants, so that RefusedSettingFailureAnalyzer (Amendment 26) recognises each as this record's own text.
    static final String IDLE_REFUSED = "labplatform.session.idle-timeout must be whole seconds, from 5 to 60 minutes.";

    static final String ABSOLUTE_REFUSED = "labplatform.session.absolute-lifetime must be whole seconds, at least"
            + " labplatform.session.idle-timeout and at most 8 hours.";

    static final String RETENTION_REFUSED = "labplatform.session.ended-retention must be from one hour to 90 days.";

    public SessionProperties {
        Objects.requireNonNull(idleTimeout, "idleTimeout");
        Objects.requireNonNull(absoluteLifetime, "absoluteLifetime");
        Objects.requireNonNull(endedRetention, "endedRetention");
        if (idleTimeout.compareTo(MIN_IDLE) < 0
                || idleTimeout.compareTo(MAX_IDLE) > 0
                || idleTimeout.toNanosPart() != 0) {
            throw new IllegalStateException(IDLE_REFUSED);
        }
        if (absoluteLifetime.compareTo(idleTimeout) < 0
                || absoluteLifetime.compareTo(MAX_ABSOLUTE) > 0
                || absoluteLifetime.toNanosPart() != 0) {
            throw new IllegalStateException(ABSOLUTE_REFUSED);
        }
        if (endedRetention.compareTo(MIN_RETENTION) < 0 || endedRetention.compareTo(MAX_RETENTION) > 0) {
            throw new IllegalStateException(RETENTION_REFUSED);
        }
    }
}
