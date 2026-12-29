package gy.gov.moh.nphrl.labplatform.analytics.internal;

import java.util.Arrays;
import java.util.Optional;

/**
 * How an AMR metric's values are grouped into a series (plan Stage 3b, metric matrix): by America/Guyana calendar month
 * of the sample's {@code received_at}, by the facility that sent the sample, by specimen group (blood, urine, other),
 * or by organism (first isolates only).
 */
enum AmrGrouping {
    MONTH("month"),
    FACILITY("facility"),
    SPECIMEN("specimen"),
    ORGANISM("organism");

    private final String code;

    AmrGrouping(String code) {
        this.code = code;
    }

    /** The query parameter value, e.g. {@code month}. */
    String code() {
        return code;
    }

    static Optional<AmrGrouping> fromCode(String code) {
        return Arrays.stream(values())
                .filter(grouping -> grouping.code.equals(code))
                .findFirst();
    }
}
