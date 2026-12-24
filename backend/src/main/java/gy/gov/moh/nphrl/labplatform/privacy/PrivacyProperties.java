package gy.gov.moh.nphrl.labplatform.privacy;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of the privacy threshold (plan stage 4, rules R0 and R1; D140, D240). Invalid values stop the start. A whole
 * number outside the range gets a fixed message that never repeats the value; a value that is not a whole number (or not
 * a boolean, for {@code hide-for-record-readers}) is refused by Spring's own binding, whose error names it. These are
 * settings, never data.
 *
 * @param minimumCount the threshold {@code k} ({@code labplatform.privacy.minimum-count}, default
 *     {@value #DEFAULT_MINIMUM_COUNT}): a count from 1 to {@code k - 1} is hidden from figures-only readers and in files
 *     that leave the department. From {@value #LOWEST_MINIMUM_COUNT} to {@value #HIGHEST_MINIMUM_COUNT}. A department's
 *     configuration may raise it for that department ({@code privacy.minimumCount}), never lower it.
 * @param hideForRecordReaders whether record readers see small counts hidden too
 *     ({@code labplatform.privacy.hide-for-record-readers}, default false, as D240 decides): true is "hidden for
 *     everybody". It changes no type, endpoint or screen, only which values come back hidden.
 */
@ConfigurationProperties("labplatform.privacy")
public record PrivacyProperties(
        @DefaultValue(PrivacyProperties.DEFAULT_MINIMUM_COUNT_TEXT)
        int minimumCount,

        @DefaultValue("false") boolean hideForRecordReaders) {

    /** The default threshold (D140). */
    public static final int DEFAULT_MINIMUM_COUNT = 5;

    static final String DEFAULT_MINIMUM_COUNT_TEXT = "5";

    /** The lowest threshold the setting accepts (D140). */
    public static final int LOWEST_MINIMUM_COUNT = 5;

    /** The highest threshold the setting, and a department's configuration, accept (plan R1). */
    public static final int HIGHEST_MINIMUM_COUNT = 50;

    static final String INVALID_MINIMUM_COUNT = "labplatform.privacy.minimum-count must be a whole number from "
            + LOWEST_MINIMUM_COUNT + " to " + HIGHEST_MINIMUM_COUNT + ".";

    public PrivacyProperties {
        if (minimumCount < LOWEST_MINIMUM_COUNT || minimumCount > HIGHEST_MINIMUM_COUNT) {
            throw new IllegalArgumentException(INVALID_MINIMUM_COUNT);
        }
    }
}
