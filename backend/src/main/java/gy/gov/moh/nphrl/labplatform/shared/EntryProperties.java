package gy.gov.moh.nphrl.labplatform.shared;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of sample registration and result entry (plan S2.13, D49). Invalid values fail startup with a fixed
 * message.
 *
 * @param lockTimeout the longest a single database lock wait of a sample registration or result entry may take
 *     ({@code labplatform.entry.lock-timeout}, default 30 seconds). Between 1 millisecond and 24 hours: a wait is always
 *     bounded. QC entry has its own limit ({@code labplatform.qc.lock-timeout}).
 */
@ConfigurationProperties("labplatform.entry")
public record EntryProperties(
        @DefaultValue(EntryProperties.DEFAULT_LOCK_TIMEOUT) Duration lockTimeout) {

    static final String DEFAULT_LOCK_TIMEOUT = "PT30S";

    public static final String INVALID_LOCK_TIMEOUT =
            "labplatform.entry.lock-timeout must be between 1 millisecond and 24 hours.";

    public EntryProperties {
        if (lockTimeout == null) {
            lockTimeout = Duration.parse(DEFAULT_LOCK_TIMEOUT);
        }
        if (!BoundedLockWaits.isValid(lockTimeout)) {
            throw new IllegalArgumentException(INVALID_LOCK_TIMEOUT);
        }
    }
}
