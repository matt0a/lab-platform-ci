package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.config.PositivityRules;
import gy.gov.moh.nphrl.labplatform.config.PositivityRules.PositivityRule;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Recomputes daily rollups from raw results (plan §2.2, §2.3, step S2.4a). Used by the builds
 * ({@link RollupBuilds}: initial, full, nightly) and, from step S2.4b, by the {@code ResultRecorded} listener's
 * {@code REQUIRES_NEW} handler.
 *
 * <p>A recompute is idempotent and order-safe: it takes the key's advisory lock before the aggregate statement, then
 * deletes and re-inserts every region row of the key from the raw rows (never increments), records the key's progress
 * marker and raises the department's rollup version (step S2.4b), all in one transaction. Under READ COMMITTED the aggregate sees every result committed before the
 * lock was granted, so overlapping recomputes and replays end with the same rows as a fresh aggregate.
 */
@Service
class RollupService {

    private final RollupJdbc jdbc;
    private final PositivityRules positivityRules;

    RollupService(RollupJdbc jdbc, PositivityRules positivityRules) {
        this.jdbc = jdbc;
        this.positivityRules = positivityRules;
    }

    /**
     * Recomputes every region row of one key.
     *
     * @return the number of region rows now stored for the key (0 when it has no results)
     * @throws org.springframework.security.access.AccessDeniedException if the current scope may not read results of
     *     the department
     * @throws IllegalStateException with no access scope (fail closed)
     */
    @Transactional
    public int recompute(UUID departmentId, UUID testDefinitionId, LocalDate day) {
        return recompute(new RollupKey(departmentId, testDefinitionId, day));
    }

    @Transactional
    int recompute(RollupKey key) {
        AccessContextHolder.requireDepartment(key.departmentId(), Permission.RESULT_READ);
        PositivityRule rule = positivityRules
                .forTest(key.departmentId(), key.testDefinitionId())
                .orElse(PositivityRule.NONE);
        jdbc.lock(key);
        int regions = jdbc.replace(key, rule);
        jdbc.markBuilt(key);
        jdbc.raiseVersion(key.departmentId());
        return regions;
    }

    /**
     * The current rollup version of each of {@code departments}; 0 for one that has had no recompute. Read committed
     * state, so a recompute's new version appears exactly when its figures do.
     */
    @Transactional(readOnly = true)
    Map<UUID, Long> versions(Set<UUID> departments) {
        return jdbc.versions(departments);
    }

    /** Keys with raw results or rollup rows but no progress marker (system scope only). */
    @Transactional(readOnly = true)
    List<RollupKey> pendingKeys() {
        return jdbc.pendingKeys();
    }

    /** Keys on or after {@code from} with raw results or rollup rows (system scope only). */
    @Transactional(readOnly = true)
    List<RollupKey> keysFrom(LocalDate from) {
        return jdbc.keysFrom(from);
    }

    /** Deletes every progress marker in a transaction of its own (system scope only). */
    @Transactional
    int clearMarkers() {
        return jdbc.clearMarkers();
    }

    /**
     * Deletes every progress marker inside the caller's transaction (system scope only): used when raw data was
     * replaced in bulk, so the invalidation commits or rolls back together with the data.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    int invalidateInCurrentTransaction() {
        return jdbc.clearMarkers();
    }
}
