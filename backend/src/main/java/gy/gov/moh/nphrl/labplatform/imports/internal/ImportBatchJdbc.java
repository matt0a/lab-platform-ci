package gy.gov.moh.nphrl.labplatform.imports.internal;

import gy.gov.moh.nphrl.labplatform.shared.Provenance;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

/**
 * The SQL of {@code import_batch} (main-application plan 5c (d), S5.3). Allow-listed for native SQL in
 * {@code DataAccessArchitectureTest}.
 *
 * <p><b>Scoping.</b> Native SQL bypasses the department filter, so every method first requires a transaction and a
 * scope that covers the load's department: a user scope that can see it, or a department task scope of exactly it (a
 * job of that department). A system scope is refused. Every statement then carries {@code department_id = :department}
 * and {@code department_id = ANY(:allowed)}, with the scope's one department.
 *
 * <p><b>The one transition statement.</b> {@link #move} is the only statement of this class that changes
 * {@code status}, {@code version}, {@code operation_generation}, {@code operation_started_at} or {@code finished_at}
 * once a load exists: a compare-and-set on the load's id, its expected state and its expected version, which sets the
 * new state, raises the version and, in the same statement, sets what the {@link BatchStatus.Move} says
 * ({@code ImportBatchJdbcIT} holds the rule). A stale version or state changes nothing and returns false.
 *
 * <p>Holds ids, codes, counts, a hash and times only; it logs nothing.
 */
@Component
class ImportBatchJdbc {

    /** A short code: a capital letter, then at most 63 capitals, digits or underscores (the migration's CHECKs). */
    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");

    private static final String INSERT = """
            INSERT INTO import_batch (id, department_id, batch_no, test_code, profile_version, status, outcome_code,
                                      file_sha256, file_bytes, new_rows, same_rows, different_rows, invalid_rows,
                                      period_from, period_to, classification_version, operation_generation,
                                      operation_started_at, finished_at, created_by, created_at, version, is_synthetic)
            SELECT :id, :department, :batchNo, :testCode, :profileVersion, :status, CAST(:outcomeCode AS text),
                   :sha256, :bytes, :newRows, :sameRows, :differentRows, :invalidRows,
                   CAST(:periodFrom AS date), CAST(:periodTo AS date), 1, 0,
                   NULL, CAST(:finishedAt AS timestamptz), :createdBy, :createdAt, 0, :provenance
             WHERE CAST(:department AS uuid) = ANY(:allowed)
            """;

    private static final String FIND = """
            SELECT id, department_id, batch_no, test_code, profile_version, status, outcome_code, file_sha256,
                   file_bytes, new_rows, same_rows, different_rows, invalid_rows, period_from, period_to,
                   classification_version, operation_generation, operation_started_at, finished_at, created_by,
                   created_at, version, is_synthetic
              FROM import_batch
             WHERE id = :id AND department_id = :department AND department_id = ANY(:allowed)
            """;

    /**
     * The transition: the only statement that changes the five controlled columns of an existing load. The move's
     * three choices arrive as fixed codes ({@code KEEP}, {@code RAISE}, {@code NOW}, {@code CLEAR}), never as SQL.
     */
    private static final String MOVE = """
            UPDATE import_batch
               SET status = :to,
                   version = version + 1,
                   operation_generation = CASE WHEN :generation = 'RAISE' THEN operation_generation + 1
                                               ELSE operation_generation END,
                   operation_started_at = CASE WHEN :start = 'NOW' THEN CAST(:now AS timestamptz)
                                               WHEN :start = 'CLEAR' THEN NULL
                                               ELSE operation_started_at END,
                   finished_at = CASE WHEN :finish = 'NOW' THEN CAST(:now AS timestamptz) ELSE finished_at END
             WHERE id = :id AND status = :from AND version = :version
               AND department_id = :department AND department_id = ANY(:allowed)
            """;

    /**
     * The department's next load number (S5.10): the highest plus one, read under the department's staging lock, which
     * the caller holds ({@code ImportTransactionSql}), so two uploads of the department never take the same number. A
     * read: nothing here writes a controlled column.
     */
    private static final String NEXT_BATCH_NO = """
            SELECT COALESCE(MAX(batch_no), 0) + 1
              FROM import_batch
             WHERE department_id = :department AND department_id = ANY(:allowed)
            """;

    /**
     * The {@code SAME_FILE} read (plan 5c (e), S5.10a): the number of the department's latest load of the same test whose
     * file has the same SHA-256 and that is {@code STAGED}, {@code ACCEPTING} or {@code ACCEPTED}. Read under the
     * department's staging lock, which the caller holds. A read: its state filter is a list, not an assignment.
     */
    private static final String EARLIER_LOAD_OF_THE_SAME_FILE = """
            SELECT batch_no
              FROM import_batch
             WHERE department_id = :department AND department_id = ANY(:allowed)
               AND test_code = :testCode AND file_sha256 = :sha256
               AND status IN ('STAGED', 'ACCEPTING', 'ACCEPTED')
             ORDER BY batch_no DESC
             LIMIT 1
            """;

    /**
     * A department's loads, newest first, one page from a position (S5.10d; keyset on {@code (created_at, id)}, which
     * {@code import_batch_department_created_at_idx} serves). A read: nothing here writes a controlled column.
     */
    private static final String LIST = """
            SELECT id, department_id, batch_no, test_code, profile_version, status, outcome_code, file_sha256,
                   file_bytes, new_rows, same_rows, different_rows, invalid_rows, period_from, period_to,
                   classification_version, operation_generation, operation_started_at, finished_at, created_by,
                   created_at, version, is_synthetic
              FROM import_batch
             WHERE department_id = :department AND department_id = ANY(:allowed)
               AND (CAST(:afterAt AS timestamptz) IS NULL
                    OR (created_at, id) < (CAST(:afterAt AS timestamptz), CAST(:afterId AS uuid)))
             ORDER BY created_at DESC, id DESC
             LIMIT :limit
            """;

    private final JdbcClient jdbc;

    ImportBatchJdbc(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Inserts a load in one of the states a load is created in ({@link BatchStatus#CREATED_IN}), with version 0,
     * generation 0, classification version 1 and no operation; {@code finished_at} is {@code createdAt} for a load
     * created final, null for a staged one.
     *
     * @throws AccessDeniedException if the scope does not cover the department
     * @throws IllegalArgumentException for a state a load is not created in, or a malformed code
     */
    void insert(NewBatch batch) {
        Objects.requireNonNull(batch, "batch");
        UUID[] allowed = ImportScope.requireDepartment(batch.departmentId());
        if (!BatchStatus.CREATED_IN.contains(batch.status())) {
            throw new IllegalArgumentException("a load is created staged, refused or with nothing to load");
        }
        if (batch.outcomeCode() != null && !CODE.matcher(batch.outcomeCode()).matches()) {
            throw new IllegalArgumentException("an outcome is a short code");
        }
        if (batch.status() == BatchStatus.REFUSED && batch.outcomeCode() == null) {
            // A refused file records why (Erratum 2, E56); the table refuses it too.
            throw new IllegalArgumentException("a refused load records its code");
        }
        int inserted = batch.provenance()
                .bindTo(jdbc.sql(INSERT))
                .param("id", batch.id())
                .param("department", batch.departmentId())
                .param("batchNo", batch.batchNo())
                .param("testCode", batch.testCode())
                .param("profileVersion", batch.profileVersion())
                .param("status", batch.status().name())
                .param("outcomeCode", batch.outcomeCode())
                .param("sha256", batch.fileSha256())
                .param("bytes", batch.fileBytes())
                .param("newRows", batch.newRows())
                .param("sameRows", batch.sameRows())
                .param("differentRows", batch.differentRows())
                .param("invalidRows", batch.invalidRows())
                .param("periodFrom", batch.periodFrom())
                .param("periodTo", batch.periodTo())
                .param("finishedAt", batch.status().unfinished() ? null : utc(batch.createdAt()))
                .param("createdBy", batch.createdBy())
                .param("createdAt", utc(batch.createdAt()))
                .param("allowed", allowed)
                .update();
        if (inserted != 1) {
            throw new IllegalStateException("The load was not inserted.");
        }
    }

    /**
     * The department's next load number: the highest so far plus one, 1 for the first (S5.10). Call it under the
     * department's staging lock.
     *
     * @throws AccessDeniedException if the scope does not cover the department
     */
    int nextBatchNo(UUID departmentId) {
        UUID[] allowed = ImportScope.requireDepartment(departmentId);
        return jdbc.sql(NEXT_BATCH_NO)
                .param("department", departmentId)
                .param("allowed", allowed)
                .query(Integer.class)
                .single();
    }

    /**
     * The number of the latest load of {@code testCode} in the department whose file is the same as {@code sha256} and
     * that is staged, being accepted or accepted; empty if there is none (plan 5c (e), {@code SAME_FILE}; S5.10a). Call
     * it under the department's staging lock.
     *
     * @throws AccessDeniedException if the scope does not cover the department
     */
    Optional<Integer> earlierLoadOfTheSameFile(UUID departmentId, String testCode, String sha256) {
        UUID[] allowed = ImportScope.requireDepartment(departmentId);
        Objects.requireNonNull(testCode, "testCode");
        Objects.requireNonNull(sha256, "sha256");
        return jdbc.sql(EARLIER_LOAD_OF_THE_SAME_FILE)
                .param("department", departmentId)
                .param("allowed", allowed)
                .param("testCode", testCode)
                .param("sha256", sha256)
                .query(Integer.class)
                .optional();
    }

    /** The load with {@code id} in {@code departmentId}; empty for an unknown id or a load of another department. */
    Optional<BatchRow> find(UUID departmentId, UUID id) {
        UUID[] allowed = ImportScope.requireDepartment(departmentId);
        Objects.requireNonNull(id, "id");
        return jdbc.sql(FIND)
                .param("id", id)
                .param("department", departmentId)
                .param("allowed", allowed)
                .query((rs, rowNum) -> batchRow(rs))
                .optional();
    }

    /**
     * The department's loads, newest first: at most {@code limit}, those after the position ({@code afterAt},
     * {@code afterId}) when one is given (both or neither; S5.10d).
     *
     * @throws AccessDeniedException if the scope does not cover the department
     */
    List<BatchRow> list(UUID departmentId, Instant afterAt, UUID afterId, int limit) {
        UUID[] allowed = ImportScope.requireDepartment(departmentId);
        if ((afterAt == null) != (afterId == null)) {
            throw new IllegalArgumentException("a position is a time and an id");
        }
        return jdbc.sql(LIST)
                .param("department", departmentId)
                .param("allowed", allowed)
                .param("afterAt", utc(afterAt))
                .param("afterId", afterId)
                .param("limit", limit)
                .query((rs, rowNum) -> batchRow(rs))
                .list();
    }

    private static BatchRow batchRow(ResultSet rs) throws SQLException {
        return new BatchRow(
                rs.getObject("id", UUID.class),
                rs.getObject("department_id", UUID.class),
                rs.getInt("batch_no"),
                rs.getString("test_code"),
                rs.getInt("profile_version"),
                BatchStatus.valueOf(rs.getString("status")),
                rs.getString("outcome_code"),
                rs.getString("file_sha256"),
                rs.getLong("file_bytes"),
                rs.getInt("new_rows"),
                rs.getInt("same_rows"),
                rs.getInt("different_rows"),
                rs.getInt("invalid_rows"),
                rs.getObject("period_from", LocalDate.class),
                rs.getObject("period_to", LocalDate.class),
                rs.getInt("classification_version"),
                rs.getInt("operation_generation"),
                instant(rs.getObject("operation_started_at", OffsetDateTime.class)),
                instant(rs.getObject("finished_at", OffsetDateTime.class)),
                rs.getObject("created_by", UUID.class),
                instant(rs.getObject("created_at", OffsetDateTime.class)),
                rs.getInt("version"),
                Provenance.stored(rs));
    }

    /**
     * Moves the load {@code id} by {@code move}, if it is still in {@code move.from()} at {@code expectedVersion}: one
     * statement sets the new state, raises the version and sets the generation, the operation's start and the end as
     * the move says, with {@code now} as the time.
     *
     * @return true if the load moved; false if its state or version had changed, or it is not in the department
     * @throws AccessDeniedException if the scope does not cover the department
     */
    boolean move(UUID departmentId, UUID id, BatchStatus.Move move, int expectedVersion, Instant now) {
        UUID[] allowed = ImportScope.requireDepartment(departmentId);
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(move, "move");
        Objects.requireNonNull(now, "now");
        int updated = jdbc.sql(MOVE)
                .param("to", move.to().name())
                .param("generation", move.generation().name())
                .param("start", move.operationStart().name())
                .param("finish", move.finish().name())
                .param("now", utc(now))
                .param("id", id)
                .param("from", move.from().name())
                .param("version", expectedVersion)
                .param("department", departmentId)
                .param("allowed", allowed)
                .update();
        return updated == 1;
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    private static Instant instant(OffsetDateTime time) {
        return time == null ? null : time.toInstant();
    }

    /** A load to insert. */
    record NewBatch(
            UUID id,
            UUID departmentId,
            int batchNo,
            String testCode,
            int profileVersion,
            BatchStatus status,
            String outcomeCode,
            String fileSha256,
            long fileBytes,
            int newRows,
            int sameRows,
            int differentRows,
            int invalidRows,
            LocalDate periodFrom,
            LocalDate periodTo,
            UUID createdBy,
            Instant createdAt,
            Provenance provenance) {

        NewBatch {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(departmentId, "departmentId");
            Objects.requireNonNull(testCode, "testCode");
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(fileSha256, "fileSha256");
            Objects.requireNonNull(createdBy, "createdBy");
            Objects.requireNonNull(createdAt, "createdAt");
            Objects.requireNonNull(provenance, "provenance");
        }

        /** Leaves out the file's hash (plan 5c (k), Erratum 2 E64: never logged; privacy review of S5-U2, N8). */
        @Override
        public String toString() {
            return "NewBatch[id=" + id + ", departmentId=" + departmentId + ", batchNo=" + batchNo + ", status="
                    + status + "]";
        }
    }

    /** A load as stored (the columns S5.3 reads; later steps add the accept and reverse columns they need). */
    record BatchRow(
            UUID id,
            UUID departmentId,
            int batchNo,
            String testCode,
            int profileVersion,
            BatchStatus status,
            String outcomeCode,
            String fileSha256,
            long fileBytes,
            int newRows,
            int sameRows,
            int differentRows,
            int invalidRows,
            LocalDate periodFrom,
            LocalDate periodTo,
            int classificationVersion,
            int operationGeneration,
            Instant operationStartedAt,
            Instant finishedAt,
            UUID createdBy,
            Instant createdAt,
            int version,
            Provenance provenance) {

        /** Leaves out the file's hash (plan 5c (k), Erratum 2 E64: never logged; privacy review of S5-U2, N8). */
        @Override
        public String toString() {
            return "BatchRow[id=" + id + ", departmentId=" + departmentId + ", batchNo=" + batchNo + ", status="
                    + status + ", version=" + version + "]";
        }
    }
}
