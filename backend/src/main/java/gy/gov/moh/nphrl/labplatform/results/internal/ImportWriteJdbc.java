package gy.gov.moh.nphrl.labplatform.results.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.ExecutionScope;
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
 * department task scope of exactly the load's department (the accept and reverse jobs' scope). A user scope, even a
 * lab head's of that department, another department's task scope and any system scope are refused before any
 * statement. Every statement then carries {@code department_id = :department AND department_id = ANY(:allowed)}.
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

    private static final String INSERT = """
            INSERT INTO import_write (id, department_id, batch_id, operation_generation, result_id, action,
                                      result_version, written_at, loaded_by, is_synthetic)
            SELECT :id, :department, :batch, :generation, :result, :action, :version, :writtenAt, :loadedBy,
                   :synthetic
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

    /** The live results among them, locked until the end of the transaction, with their versions. */
    private static final String LOCK_LIVE = """
            SELECT id, version
              FROM result
             WHERE id = ANY(:ids) AND department_id = :department AND department_id = ANY(:allowed)
             ORDER BY id
               FOR UPDATE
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
     *
     * @return the one department the statements may touch, as {@code :allowed}
     * @throws IllegalStateException without a transaction or without a scope
     * @throws AccessDeniedException outside a department task scope of exactly {@code departmentId}
     */
    static UUID[] requireJobScope(UUID departmentId) {
        Objects.requireNonNull(departmentId, "departmentId");
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(NO_TRANSACTION);
        }
        boolean covered = switch (AccessContextHolder.require().scope()) {
            case ExecutionScope.DepartmentTaskScope task -> task.departmentId().equals(departmentId);
            case ExecutionScope.UserScope user -> false;
            case ExecutionScope.SystemScope system -> false;
        };
        if (!covered) {
            throw new AccessDeniedException(NOT_PERMITTED);
        }
        return new UUID[] {departmentId};
    }

    /** One manifest row per result: {@code action}, the version written or found, the context's load and flag. */
    void write(ImportBatchContext context, Action action, List<Written> results, Instant writtenAt) {
        UUID[] allowed = requireJobScope(context.departmentId());
        OffsetDateTime at = writtenAt.atOffset(ZoneOffset.UTC);
        for (Written result : results) {
            int inserted = jdbc.sql(INSERT)
                    .param("id", UuidV7.next())
                    .param("department", context.departmentId())
                    .param("batch", context.batchId())
                    .param("generation", context.operationGeneration())
                    .param("result", result.resultId())
                    .param("action", action.name())
                    .param("version", result.version())
                    .param("writtenAt", at)
                    .param("loadedBy", context.loadedBy())
                    .param("synthetic", context.synthetic())
                    .param("allowed", allowed)
                    .update();
            if (inserted != 1) {
                throw new IllegalStateException("a manifest row was not written");
            }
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

    /** The live results among {@code ids}, locked {@code FOR UPDATE}, with their versions now. */
    List<Written> lockLive(UUID departmentId, List<UUID> ids) {
        UUID[] allowed = requireJobScope(departmentId);
        return jdbc.sql(LOCK_LIVE)
                .param("ids", ids.toArray(UUID[]::new))
                .param("department", departmentId)
                .param("allowed", allowed)
                .query((rs, rowNum) -> new Written(rs.getObject("id", UUID.class), rs.getLong("version")))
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
}
