package gy.gov.moh.nphrl.labplatform.results.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.ExecutionScope;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.results.ImportBatchContext;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The SQL of the write manifest {@code import_write} and of a reverse's check and delete (main-application plan 5c (f)
 * and (g), S5.9b; Errata 2 E43, E47, E63 and E73). Allow-listed for native SQL in {@code DataAccessArchitectureTest}.
 *
 * <p><b>The door</b> (E63's table, E73): every method first calls {@link #requireJobScope}: a transaction, and a
 * department task scope of exactly the load's department holding {@code RESULT_ENTER} there (the accept and reverse
 * jobs' scope). A user scope, even a lab head's of that department, another department's task scope, a task scope of
 * the department without {@code RESULT_ENTER} and any system scope are refused before any statement. Every statement
 * then carries {@code department_id = :department AND department_id = ANY(:allowed)}, {@code :allowed} built from the
 * scope's department.
 *
 * <p><b>A reverse does not trust the manifest alone</b> (privacy review of unit S5-U3, note 4): {@link #lockLive}
 * also reads whether each result still looks like one the load wrote (the load's test, no {@code recorded_event_id},
 * the load's flag, and its entry time equal to the time of the load's row for it; what the four can and cannot tell
 * apart: {@link #LOCK_LIVE}); one that does not counts as changed, so the reverse is refused.
 *
 * <p>The manifest is class B (append-only by grants, section 5d (d)): this class only inserts into it and reads it.
 * It holds ids, versions, a time and the flag; never a value, an accession number or a row number.
 */
@Component
class ImportWriteJdbc {

    static final String NO_TRANSACTION = "Import writes run only in a transaction.";

    static final String NOT_PERMITTED = "Not permitted in this department.";

    /** The tables whose rows refer to a result and refuse a reverse ({@link #REFERENCED}; {@code ResultReferencesIT}). */
    static final Set<String> REFERRING_TABLES = Set.of("alert_event", "result_isolate");

    /** The result's own rows, deleted with it ({@link #deleteWithComponents}). */
    static final String OWN_TABLE = "result_component";

    /** The two actions of {@code import_write_action_check}. */
    enum Action {
        INSERTED,
        DELETED
    }

    /**
     * All of one operation's manifest rows in one statement: the ids, result ids and versions as three arrays of the
     * same length, unnested in step (code review of unit S5-U3, suggestion 6: one round trip, not one per row).
     */
    private static final String INSERT = """
            INSERT INTO import_write (id, department_id, batch_id, operation_generation, result_id, action,
                                      result_version, written_at, loaded_by, is_synthetic)
            SELECT w.id, :department, :batch, :generation, w.result_id, :action, w.result_version, :writtenAt,
                   :loadedBy, :synthetic
              FROM unnest(CAST(:ids AS uuid[]), CAST(:results AS uuid[]), CAST(:versions AS bigint[]))
                   AS w (id, result_id, result_version)
             WHERE CAST(:department AS uuid) = ANY(:allowed)
            """;

    /** The results the load inserted, with the version each was written at. */
    private static final String INSERTED = """
            SELECT result_id, result_version
              FROM import_write
             WHERE batch_id = :batch AND action = 'INSERTED'
               AND department_id = :department AND department_id = ANY(:allowed)
             ORDER BY result_id
            """;

    /**
     * The live results among them, locked until the end of the transaction, with their versions and whether each
     * still looks like a result the load wrote, by four conditions: the load's test; no event (a loaded result
     * publishes none); the load's flag; and an {@code entered_at} equal to the {@code written_at} of the load's own
     * {@code INSERTED} row for it ({@code insertNew} writes both from one instant, truncated to the microsecond that
     * both {@code timestamptz} columns keep, so the two are equal exactly; confirm round of unit S5-U3).
     *
     * <p><b>What the four catch:</b> a manifest row that names a typed result entered since V18 (it carries its
     * event), a result of another test or of the other flag, or a result whose {@code entered_at} is not the
     * {@code written_at} of the row that names it: an event-less result (seeded, from before V18, or written by another
     * load's accept) named by a row written at any other instant. <b>What they cannot tell apart:</b> an event-less
     * result of the same test and flag whose {@code entered_at} is, to the microsecond, the naming row's
     * {@code written_at}: a row forged by someone who writes the manifest as its owner and copies the result's entry
     * time. This is defence in depth only: the application writes manifest rows through {@code insertNew} alone, from
     * ids it has just saved.
     */
    private static final String LOCK_LIVE = """
            SELECT r.id, r.version,
                   (r.test_definition_id = :test AND r.recorded_event_id IS NULL AND r.is_synthetic = :synthetic
                    AND EXISTS (SELECT 1
                                  FROM import_write iw
                                 WHERE iw.batch_id = :batch AND iw.result_id = r.id AND iw.action = 'INSERTED'
                                   AND iw.written_at = r.entered_at
                                   AND iw.department_id = :department AND iw.department_id = ANY(:allowed)))
                       AS loaded
              FROM result r
             WHERE r.id = ANY(:ids) AND r.department_id = :department AND r.department_id = ANY(:allowed)
             ORDER BY r.id
               FOR UPDATE OF r
            """;

    /**
     * The results among them that a row of another table refers to: the tables {@code ResultReferencesIT} pins
     * ({@code result_component} rows are the result's own and are deleted with it).
     */
    private static final String REFERENCED = """
            SELECT r.id
              FROM result r
             WHERE r.id = ANY(:ids) AND r.department_id = :department AND r.department_id = ANY(:allowed)
               AND (EXISTS (SELECT 1 FROM alert_event a WHERE a.result_id = r.id)
                    OR EXISTS (SELECT 1 FROM result_isolate i WHERE i.result_id = r.id))
            """;

    private static final String DELETE_COMPONENTS = """
            DELETE FROM result_component
             WHERE result_id = ANY(:ids) AND department_id = :department AND department_id = ANY(:allowed)
            """;

    private static final String DELETE_RESULTS = """
            DELETE FROM result
             WHERE id = ANY(:ids) AND department_id = :department AND department_id = ANY(:allowed)
            """;

    private final JdbcClient jdbc;

    ImportWriteJdbc(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The door of every write and read of a load's results: fails closed, naming neither the department nor the user.
     * The scope must be a department task scope of exactly {@code departmentId} that holds {@code RESULT_ENTER} there,
     * as the accept and reverse jobs declare it (plan 5c (i): both kinds declare exactly {@code {RESULT_ENTER,
     * RESULT_READ}}); a task scope of the department opened for another reason (the rollups' {@code RESULT_READ}
     * only) is refused. {@code :allowed} is built from the scope's own department, not from the argument, so the
     * statements' {@code department_id = ANY(:allowed)} is a second check of its own.
     *
     * @return the one department the statements may touch, as {@code :allowed}: the scope's
     * @throws IllegalStateException without a transaction or without a scope
     * @throws AccessDeniedException outside a department task scope of exactly {@code departmentId}, or in one without
     *     {@code RESULT_ENTER}
     */
    static UUID[] requireJobScope(UUID departmentId) {
        Objects.requireNonNull(departmentId, "departmentId");
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(NO_TRANSACTION);
        }
        AccessContext access = AccessContextHolder.require();
        UUID scopeDepartment = switch (access.scope()) {
            case ExecutionScope.DepartmentTaskScope task -> task.departmentId();
            case ExecutionScope.UserScope user -> null;
            case ExecutionScope.SystemScope system -> null;
        };
        if (scopeDepartment == null
                || !scopeDepartment.equals(departmentId)
                || !access.hasPermission(scopeDepartment, Permission.RESULT_ENTER)) {
            throw new AccessDeniedException(NOT_PERMITTED);
        }
        return new UUID[] {scopeDepartment};
    }

    /**
     * One manifest row per result, all in one statement: {@code action}, the version written or found, the context's
     * load and flag. Every row must be written (the count is checked).
     */
    void write(ImportBatchContext context, Action action, List<Written> results, Instant writtenAt) {
        UUID[] allowed = requireJobScope(context.departmentId());
        OffsetDateTime at = writtenAt.atOffset(ZoneOffset.UTC);
        UUID[] ids = new UUID[results.size()];
        UUID[] resultIds = new UUID[results.size()];
        Long[] versions = new Long[results.size()];
        for (int i = 0; i < results.size(); i++) {
            ids[i] = UuidV7.next();
            resultIds[i] = results.get(i).resultId();
            versions[i] = results.get(i).version();
        }
        int inserted = jdbc.sql(INSERT)
                .param("ids", ids)
                .param("results", resultIds)
                .param("versions", versions)
                .param("department", context.departmentId())
                .param("batch", context.batchId())
                .param("generation", context.operationGeneration())
                .param("action", action.name())
                .param("writtenAt", at)
                .param("loadedBy", context.loadedBy())
                .param("synthetic", context.synthetic())
                .param("allowed", allowed)
                .update();
        if (inserted != results.size()) {
            throw new IllegalStateException("a manifest row was not written");
        }
    }

    /** The results the load inserted, by result id, with the version each was written at. */
    List<Written> inserted(ImportBatchContext context) {
        UUID[] allowed = requireJobScope(context.departmentId());
        return jdbc.sql(INSERTED)
                .param("batch", context.batchId())
                .param("department", context.departmentId())
                .param("allowed", allowed)
                .query((rs, rowNum) -> new Written(rs.getObject("result_id", UUID.class), rs.getLong("result_version")))
                .list();
    }

    /**
     * The live results among {@code ids}, locked {@code FOR UPDATE}, with their versions now and whether each still
     * looks like a result of {@code context}'s load (the four conditions of {@link #LOCK_LIVE}, and their limit).
     */
    List<Locked> lockLive(ImportBatchContext context, List<UUID> ids) {
        UUID[] allowed = requireJobScope(context.departmentId());
        return jdbc.sql(LOCK_LIVE)
                .param("ids", ids.toArray(UUID[]::new))
                .param("batch", context.batchId())
                .param("department", context.departmentId())
                .param("allowed", allowed)
                .param("test", context.testDefinitionId())
                .param("synthetic", context.synthetic())
                .query((rs, rowNum) ->
                        new Locked(rs.getObject("id", UUID.class), rs.getLong("version"), rs.getBoolean("loaded")))
                .list();
    }

    /** The results among {@code ids} that an {@code alert_event} or a {@code result_isolate} row refers to. */
    List<UUID> referenced(UUID departmentId, List<UUID> ids) {
        UUID[] allowed = requireJobScope(departmentId);
        return jdbc.sql(REFERENCED)
                .param("ids", ids.toArray(UUID[]::new))
                .param("department", departmentId)
                .param("allowed", allowed)
                .query(UUID.class)
                .list();
    }

    /** Deletes the results {@code ids} with their components; returns how many results were deleted. */
    int deleteWithComponents(UUID departmentId, List<UUID> ids) {
        UUID[] allowed = requireJobScope(departmentId);
        UUID[] array = ids.toArray(UUID[]::new);
        jdbc.sql(DELETE_COMPONENTS)
                .param("ids", array)
                .param("department", departmentId)
                .param("allowed", allowed)
                .update();
        return jdbc.sql(DELETE_RESULTS)
                .param("ids", array)
                .param("department", departmentId)
                .param("allowed", allowed)
                .update();
    }

    /** A result and a version: as written by the load, or as found now. */
    record Written(UUID resultId, long version) {

        Written {
            Objects.requireNonNull(resultId, "resultId");
        }
    }

    /**
     * A live result locked by a reverse: its version now, and whether it still looks like one the load wrote (the
     * load's test, no event, the load's flag, entered when the load's row for it was written).
     */
    record Locked(UUID resultId, long version, boolean loaded) {

        Locked {
            Objects.requireNonNull(resultId, "resultId");
        }
    }
}
