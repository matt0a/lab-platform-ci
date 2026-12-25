package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The session lifetimes (main-application plan M3.10, section 5a (c), "Time-outs"): an idle limit of 15 minutes by
 * default, configurable from 5 to 60 minutes; an absolute lifetime of 8 hours (the decision row that replaces D13 for
 * the main application), at least the idle limit and at most 12 hours; ended rows kept 7 days by default (retention
 * proper is stage 4's). Out of range stops the start with a fixed text naming the setting.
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
    static final Duration MAX_ABSOLUTE = Duration.ofHours(12);
    static final Duration MIN_RETENTION = Duration.ofHours(1);

    // Constants, so that RefusedSettingFailureAnalyzer (Amendment 26) recognises each as this record's own text.
    static final String IDLE_REFUSED = "labplatform.session.idle-timeout must be from 5 to 60 minutes.";

    static final String ABSOLUTE_REFUSED = "labplatform.session.absolute-lifetime must be at least"
            + " labplatform.session.idle-timeout and at most 12 hours.";

    static final String RETENTION_REFUSED = "labplatform.session.ended-retention must be at least one hour.";

    public SessionProperties {
        Objects.requireNonNull(idleTimeout, "idleTimeout");
        Objects.requireNonNull(absoluteLifetime, "absoluteLifetime");
        Objects.requireNonNull(endedRetention, "endedRetention");
        if (idleTimeout.compareTo(MIN_IDLE) < 0 || idleTimeout.compareTo(MAX_IDLE) > 0) {
            throw new IllegalStateException(IDLE_REFUSED);
        }
        if (absoluteLifetime.compareTo(idleTimeout) < 0 || absoluteLifetime.compareTo(MAX_ABSOLUTE) > 0) {
            throw new IllegalStateException(ABSOLUTE_REFUSED);
        }
        if (endedRetention.compareTo(MIN_RETENTION) < 0) {
            throw new IllegalStateException(RETENTION_REFUSED);
        }
    }
}
