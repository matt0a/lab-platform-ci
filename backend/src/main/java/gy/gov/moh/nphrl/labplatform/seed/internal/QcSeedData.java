package gy.gov.moh.nphrl.labplatform.seed.internal;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The generated QC rows, in insert order (lots, then runs, then readings), exactly as {@link SeedJdbc} writes them.
 * Every row is synthetic. Readings are raw: z-scores, violations and run statuses are computed by the QC engine in
 * stage 2 (backfill), so runs are written {@code ACCEPTED}, like a new run.
 */
record QcSeedData(List<Lot> lots, List<Run> runs, List<Measurement> measurements) {

    static final String NUMERIC = "NUMERIC";
    static final String CATEGORICAL = "CATEGORICAL";
    /** S3.13 U4a (D107): a control read as a number and judged against one fixed, one-sided kit limit. */
    static final String LIMIT = "LIMIT";

    /** {@code qc_lot.limit_side} of a limit lot: a valid reading lies strictly below the limit. */
    static final String BELOW = "BELOW";

    /** {@code qc_lot.limit_side} of a limit lot: a valid reading lies strictly above the limit. */
    static final String ABOVE = "ABOVE";

    QcSeedData {
        lots = List.copyOf(lots);
        runs = List.copyOf(runs);
        measurements = List.copyOf(measurements);
    }

    /**
     * A {@code qc_lot} row: numeric ({@code level}, {@code targetMean}, {@code targetSd}), categorical
     * ({@code controlName}, {@code expectedValue}) or limit ({@code level}, {@code controlName}, {@code limitSide},
     * {@code limitValue}; S3.13 U4a).
     *
     * @param testCode for logs and tests only (not a column)
     * @param limitSide {@link #BELOW} or {@link #ABOVE} for a limit lot; null otherwise
     * @param limitValue the kit limit of a limit lot; null otherwise
     * @param validTo exclusive; null while in use
     */
    record Lot(
            UUID id,
            UUID departmentId,
            UUID testDefinitionId,
            String testCode,
            String controlType,
            Integer level,
            String controlName,
            String lotNo,
            BigDecimal targetMean,
            BigDecimal targetSd,
            String expectedValue,
            String limitSide,
            BigDecimal limitValue,
            Instant validFrom,
            Instant validTo) {}

    /**
     * A {@code qc_run} row: one run of one test on one day.
     *
     * @param day seed day number, 0-179 (not a column)
     */
    record Run(UUID id, UUID departmentId, UUID testDefinitionId, Instant runAt, int day) {}

    /**
     * A raw {@code qc_measurement} row (unevaluated).
     *
     * @param day seed day number, 0-179 (not a column)
     */
    record Measurement(
            UUID id,
            UUID departmentId,
            UUID testDefinitionId,
            String controlType,
            UUID runId,
            UUID lotId,
            BigDecimal valueNumeric,
            String valueText,
            Instant measuredAt,
            int day) {}
}
