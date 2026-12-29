package gy.gov.moh.nphrl.labplatform.qc.internal.evaluation;

import gy.gov.moh.nphrl.labplatform.qc.internal.LimitSide;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcViolation;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Builds synthetic QC streams for the evaluator tests. Ids are UUIDv7-shaped and increase in creation order, so a
 * test controls the {@code id} tie-break by the order it creates readings and runs.
 */
final class QcStreamFixture {

    /** Day 0, 07:00 Guyana time. */
    static final Instant DAY_0 = Instant.parse("2026-05-01T11:00:00Z");

    private long next = 1;

    /** The next id: version 7, RFC 4122 variant, increasing with every call. */
    UUID id() {
        long n = next++;
        long msb = (n << 16) | 0x7000L;
        long lsb = 0x8000_0000_0000_0000L | n;
        return new UUID(msb, lsb);
    }

    QcLotTargets numericLot(int level, String mean, String sd) {
        return QcLotTargets.numeric(id(), level, new BigDecimal(mean), new BigDecimal(sd));
    }

    QcLotTargets kitLot(String expected) {
        return QcLotTargets.categorical(id(), expected);
    }

    /** A limit control level (D107), e.g. level 4 above 0.900. */
    QcLotTargets limitLot(int level, LimitSide side, String limit) {
        return QcLotTargets.limit(id(), level, side, new BigDecimal(limit));
    }

    QcReading limit(UUID runId, QcLotTargets lot, Instant measuredAt, String value) {
        return QcReading.limit(id(), runId, lot, measuredAt, new BigDecimal(value));
    }

    QcReading numeric(UUID runId, QcLotTargets lot, Instant measuredAt, String value) {
        return QcReading.numeric(id(), runId, lot, measuredAt, new BigDecimal(value));
    }

    /** A numeric reading at {@code target mean + z * target SD}, exactly. */
    QcReading atZ(UUID runId, QcLotTargets lot, Instant measuredAt, String z) {
        BigDecimal value = lot.targetMean().add(new BigDecimal(z).multiply(lot.targetSd()));
        return QcReading.numeric(id(), runId, lot, measuredAt, value);
    }

    QcReading kit(UUID runId, QcLotTargets lot, Instant measuredAt, String reads) {
        return QcReading.categorical(id(), runId, lot, measuredAt, reads);
    }

    /** Day {@code day}, {@code minutes} after 07:00 Guyana time. */
    static Instant at(int day, int minutes) {
        return DAY_0.plus(Duration.ofDays(day)).plus(Duration.ofMinutes(minutes));
    }

    static Instant day(int day) {
        return at(day, 0);
    }

    /** The violation codes of one reading, e.g. {@code [1-2s, 2-2s]}. */
    static Set<String> codes(QcStreamEvaluation evaluation, QcReading reading) {
        return evaluation.reading(reading.id()).violations().stream()
                .map(QcViolation::code)
                .collect(Collectors.toCollection(TreeSet::new));
    }
}
