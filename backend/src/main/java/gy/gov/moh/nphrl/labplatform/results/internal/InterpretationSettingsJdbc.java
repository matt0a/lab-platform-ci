package gy.gov.moh.nphrl.labplatform.results.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The native SQL of the interpretation settings (main-application plan, stage 7, step M7.1, Codex round 1, finding
 * 10; allow-listed in {@code DataAccessArchitectureTest}): {@code INSERT ... ON CONFLICT DO NOTHING} on the unique key,
 * then the {@code SELECT} of the row by that key. The table is append-only in use, so a setting is never updated: a
 * concurrent first use waits for the other transaction's insert, meets the conflict and selects the committed row.
 *
 * <p><b>Guards</b>, in this order, before any SQL: a transaction ({@link Propagation#MANDATORY}: the result save's);
 * {@code RESULT_ENTER} in the setting's department in the current {@link AccessContext} (refused with the fixed text of
 * the other department checks, which names no department). Native SQL bypasses the department filter and the write
 * guard, so both statements name the department as a bound parameter and carry {@code department_id = ANY(:allowed)}
 * with that one department. Nothing is selected but the setting's id.
 */
@Component
class InterpretationSettingsJdbc {

    /**
     * Every optional value is cast: a null bound without a type would otherwise reach the select list as text, which
     * the date column refuses.
     */
    private static final String INSERT = """
            INSERT INTO interpretation_setting (id, department_id, standard, guideline_text, parameter_set_name,
                                                parameter_set_modified_on, software_version, origin, created_at)
            SELECT CAST(:id AS uuid), CAST(:department AS uuid), CAST(:standard AS text), CAST(:guideline AS text),
                   CAST(:parameterSet AS text), CAST(:parameterSetModifiedOn AS date), CAST(:softwareVersion AS text),
                   CAST(:origin AS text), CAST(:createdAt AS timestamptz)
             WHERE CAST(:department AS uuid) = ANY(:allowed)
            ON CONFLICT ON CONSTRAINT interpretation_setting_key DO NOTHING
            """;

    /** {@code IS NOT DISTINCT FROM}: the key's nulls are not distinct, so a null matches a null. */
    private static final String ID_BY_KEY = """
            SELECT id FROM interpretation_setting
             WHERE department_id = :department AND department_id = ANY(:allowed)
               AND standard = :standard
               AND guideline_text IS NOT DISTINCT FROM CAST(:guideline AS text)
               AND parameter_set_name IS NOT DISTINCT FROM CAST(:parameterSet AS text)
               AND parameter_set_modified_on IS NOT DISTINCT FROM CAST(:parameterSetModifiedOn AS date)
               AND software_version IS NOT DISTINCT FROM CAST(:softwareVersion AS text)
               AND origin = :origin
            """;

    private final JdbcClient jdbc;

    InterpretationSettingsJdbc(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The id of the department's setting with this key: inserted now, or the one that already exists.
     *
     * @throws AccessDeniedException without {@code RESULT_ENTER} in {@code departmentId}; nothing is written
     * @throws org.springframework.transaction.IllegalTransactionStateException outside a transaction
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID resolve(UUID departmentId, InterpretationSettingKey key, Instant createdAt) {
        UUID[] allowed = requireEntry(departmentId);
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(createdAt, "createdAt");
        jdbc.sql(INSERT)
                .param("id", UuidV7.next())
                .param("department", departmentId)
                .param("standard", key.standard().name())
                .param("guideline", key.guidelineText())
                .param("parameterSet", key.parameterSetName())
                .param("parameterSetModifiedOn", key.parameterSetModifiedOn())
                .param("softwareVersion", key.softwareVersion())
                .param("origin", key.origin().name())
                .param("createdAt", createdAt.atOffset(ZoneOffset.UTC))
                .param("allowed", allowed)
                .update();
        // Inserted now, or earlier, or by a concurrent first use that committed (READ COMMITTED: this statement sees
        // it).
        return jdbc.sql(ID_BY_KEY)
                .param("department", departmentId)
                .param("allowed", allowed)
                .param("standard", key.standard().name())
                .param("guideline", key.guidelineText())
                .param("parameterSet", key.parameterSetName())
                .param("parameterSetModifiedOn", key.parameterSetModifiedOn())
                .param("softwareVersion", key.softwareVersion())
                .param("origin", key.origin().name())
                .query(UUID.class)
                .single();
    }

    /** The department alone, after the check of the class comment. */
    private static UUID[] requireEntry(UUID departmentId) {
        Objects.requireNonNull(departmentId, "departmentId");
        AccessContext access = AccessContextHolder.require();
        if (!access.hasPermission(departmentId, Permission.RESULT_ENTER)) {
            throw new AccessDeniedException("Not permitted in this department.");
        }
        return new UUID[] {departmentId};
    }
}
