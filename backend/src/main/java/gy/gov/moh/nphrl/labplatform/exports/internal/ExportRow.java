package gy.gov.moh.nphrl.labplatform.exports.internal;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * One exported result: exactly the fields of {@link ExportColumn}, plus the test id and the exact turnaround minutes
 * that the summary needs and the value's display precision that the Excel cell format uses (none is written to the file
 * as a value). No patient code, accession number, row id, user or free
 * text exists in this type, so none can reach a file.
 *
 * @param row row number in this file, from 1
 * @param testDefinitionId the result's test (for the summary and the test labels only; never written)
 * @param testCode test code
 * @param testName test name
 * @param value {@code result.value_numeric}, or null
 * @param unit the test's unit (numeric tests), or null
 * @param valueDecimals the display precision of a numeric test's value (the Excel cell's number format; never written
 *     as a column), or null
 * @param interpretation {@code result.interpretation}, or null
 * @param flags abnormal flags, in stored order
 * @param priority sample priority
 * @param collectedAt sample collection time, or null
 * @param receivedAt sample receipt time
 * @param releasedAt result release time, or null while the result is not released
 * @param turnaroundMinutes {@code released_at − received_at} in minutes, as PostgreSQL computes it for the metrics; null
 *     while the result is not released
 * @param region patient region, 1–10
 * @param sex patient sex code
 * @param ageBand patient age band
 * @param synthetic true when the result, its sample and its patient are synthetic
 */
record ExportRow(
        long row,
        UUID testDefinitionId,
        String testCode,
        String testName,
        BigDecimal value,
        String unit,
        Integer valueDecimals,
        String interpretation,
        List<String> flags,
        String priority,
        Instant collectedAt,
        Instant receivedAt,
        Instant releasedAt,
        Double turnaroundMinutes,
        int region,
        String sex,
        String ageBand,
        boolean synthetic) {

    private static final BigDecimal SIXTY = BigDecimal.valueOf(60);

    ExportRow {
        Objects.requireNonNull(testDefinitionId, "testDefinitionId");
        Objects.requireNonNull(receivedAt, "receivedAt");
        if ((releasedAt == null) != (turnaroundMinutes == null)) {
            throw new IllegalArgumentException("a turnaround exists exactly when the result is released");
        }
        flags = List.copyOf(flags);
    }

    /**
     * Turnaround in hours, rounded half up to 2 decimals (about 36 seconds), as both formats write it; null while the
     * result is not released.
     */
    BigDecimal turnaroundHours() {
        if (turnaroundMinutes == null) {
            return null;
        }
        return BigDecimal.valueOf(turnaroundMinutes).divide(SIXTY, 2, RoundingMode.HALF_UP);
    }

    /** The flags as one text, separated by semicolons; empty when none. */
    String flagsText() {
        return String.join(";", flags);
    }
}
