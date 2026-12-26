package gy.gov.moh.nphrl.labplatform.analytics.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of the daily rollups (plan S2.4a).
 *
 * @param rebuild {@code full} to delete every progress marker at startup and rebuild every key from the raw results
 *     (on demand: {@code --labplatform.rollups.rebuild=full}); unset or blank for the normal resumable initial build.
 *     Any other value fails startup with a fixed message.
 * @param lockTimeout the longest a single wait for a rollup lock may take ({@code labplatform.rollups.lock-timeout},
 *     default {@value #DEFAULT_LOCK_TIMEOUT}). A recompute holds its locks for milliseconds, so 30 seconds is only
 *     reached when something is stuck, and it matches the build's retry interval. Must be between 1 millisecond and
 *     24 hours: a wait is always bounded.
 */
@ConfigurationProperties("labplatform.rollups")
record RollupProperties(
        String rebuild,
        @DefaultValue(RollupProperties.DEFAULT_LOCK_TIMEOUT) Duration lockTimeout) {

    static final String FULL = "full";

    static final String DEFAULT_LOCK_TIMEOUT = "PT30S";

    static final String INVALID_REBUILD = "labplatform.rollups.rebuild accepts only the value full.";

    static final String INVALID_LOCK_TIMEOUT =
            "labplatform.rollups.lock-timeout must be between 1 millisecond and 24 hours.";

    private static final Duration LONGEST_LOCK_TIMEOUT = Duration.ofHours(24);

    RollupProperties {
        if (rebuild != null && !rebuild.isBlank() && !FULL.equals(rebuild.strip())) {
            // The value itself is not repeated.
            throw new IllegalArgumentException(INVALID_REBUILD);
        }
        if (lockTimeout == null) {
            lockTimeout = Duration.parse(DEFAULT_LOCK_TIMEOUT);
        }
        if (lockTimeout.toMillis() < 1 || lockTimeout.compareTo(LONGEST_LOCK_TIMEOUT) > 0) {
            throw new IllegalArgumentException(INVALID_LOCK_TIMEOUT);
        }
    }

    /** True when a full rebuild was requested for this start. */
    boolean fullRebuild() {
        return rebuild != null && FULL.equals(rebuild.strip());
    }
}
