package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The two native statements of idempotent creates (allow-listed in {@code DataAccessArchitectureTest}):
 *
 * <ul>
 *   <li>{@link #find}: the caller's own record for a key, deliberately <em>not</em> department-filtered, so that a
 *       replay after the caller lost access to the record's department can be recognised and answered 404 instead
 *       of being run as a new create. It is keyed by the caller's own user id (never a client value); the service
 *       checks the caller's permission in {@link Stored#departmentId()} before anything of it is returned.
 *   <li>{@link #claim}: {@code INSERT ... ON CONFLICT (user_id, idem_key) DO NOTHING}, called only after the
 *       department was checked. A concurrent claim of the same key waits for the other transaction: if it
 *       committed, nothing is inserted (the caller then replays it); if it rolled back, this insert succeeds.
 * </ul>
 */
@Component
class IdempotencyStore {

    private final JdbcClient jdbc;

    IdempotencyStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * A record as read for a replay.
     *
     * @param responseBody the stored response as JSON text; null while in progress
     */
    record Stored(
            UUID id, UUID departmentId, String fingerprint, String state, Integer statusCode, String responseBody) {

        @Override
        public String toString() {
            return "Stored[id=" + id + ", state=" + state + "]";
        }
    }

    /** The record of {@code userId}'s key, as committed (or written by this transaction). */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Stored> find(UUID userId, UUID key) {
        return jdbc.sql("""
                        SELECT id, department_id, request_fingerprint, state, status_code, response_body::text AS body
                          FROM idempotency_record
                         WHERE user_id = :userId AND idem_key = :key
                        """)
                .param("userId", userId)
                .param("key", key)
                .query((row, number) -> new Stored(
                        row.getObject("id", UUID.class),
                        row.getObject("department_id", UUID.class),
                        row.getString("request_fingerprint"),
                        row.getString("state"),
                        (Integer) row.getObject("status_code", Integer.class),
                        row.getString("body")))
                .optional();
    }

    /** Claims {@code key} for {@code userId}; false if a committed record already holds it. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean claim(UUID id, UUID departmentId, UUID userId, UUID key, String fingerprint, Instant now) {
        return jdbc.sql("""
                        INSERT INTO idempotency_record (id, department_id, user_id, idem_key, request_fingerprint,
                                                        state, created_at)
                        VALUES (:id, :departmentId, :userId, :key, :fingerprint, 'IN_PROGRESS', :now)
                        ON CONFLICT (user_id, idem_key) DO NOTHING
                        """)
                        .param("id", id)
                        .param("departmentId", departmentId)
                        .param("userId", userId)
                        .param("key", key)
                        .param("fingerprint", fingerprint)
                        .param("now", now.atOffset(ZoneOffset.UTC))
                        .update()
                == 1;
    }
}
