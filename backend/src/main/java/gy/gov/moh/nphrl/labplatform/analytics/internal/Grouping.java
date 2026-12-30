package gy.gov.moh.nphrl.labplatform.analytics.internal;

import java.util.Arrays;
import java.util.Optional;

/**
 * How a metric's values are grouped into a series (plan S2.5): by America/Guyana calendar day, by Monday-based week, by
 * the patient's region (1-10), or by test. Days and weeks are those of {@code received_at} for results and of
 * {@code run_at} for QC runs.
 */
enum Grouping {
    DAY("day"),
    WEEK("week"),
    REGION("region"),
    TEST("test");

    private final String code;

    Grouping(String code) {
        this.code = code;
    }

    /** The query parameter value, e.g. {@code week}. */
    String code() {
        return code;
    }

    static Optional<Grouping> fromCode(String code) {
        return Arrays.stream(values())
                .filter(grouping -> grouping.code.equals(code))
                .findFirst();
    }
}
