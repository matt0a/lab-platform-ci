package gy.gov.moh.nphrl.labplatform.analytics.internal;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;
import java.util.UUID;

/**
 * One rollup key: a department, one of its tests and an America/Guyana calendar day (plan §2.2, §2.3). Every region
 * row of a key is recomputed together.
 *
 * <p>Holds no patient data: two configuration ids and a date.
 */
record RollupKey(UUID departmentId, UUID testDefinitionId, LocalDate day) {

    /** Days are Guyana calendar days (UTC-4, no daylight saving). */
    static final ZoneId ZONE = ZoneId.of("America/Guyana");

    RollupKey {
        Objects.requireNonNull(departmentId, "departmentId");
        Objects.requireNonNull(testDefinitionId, "testDefinitionId");
        Objects.requireNonNull(day, "day");
    }

    /** The key of a result received at {@code receivedAt} (the Guyana day of that instant). */
    static RollupKey of(UUID departmentId, UUID testDefinitionId, Instant receivedAt) {
        return new RollupKey(departmentId, testDefinitionId, LocalDate.ofInstant(receivedAt, ZONE));
    }

    /** Start of the day (inclusive), as a UTC instant. */
    Instant start() {
        return day.atStartOfDay(ZONE).toInstant();
    }

    /** Start of the next day (exclusive), as a UTC instant. */
    Instant end() {
        return day.plusDays(1).atStartOfDay(ZONE).toInstant();
    }

    /**
     * Text hashed into the key's advisory lock, {@code rollup:<department>:<test>:<yyyy-MM-dd>}; the same text as the
     * SQL form in plan §2.2 ({@code 'rollup:' || department_id || ':' || test_definition_id || ':' || day}).
     */
    String lockName() {
        return "rollup:" + departmentId + ":" + testDefinitionId + ":" + day;
    }
}
