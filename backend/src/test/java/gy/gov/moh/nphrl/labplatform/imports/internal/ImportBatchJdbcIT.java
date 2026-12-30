package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.imports.SyntheticLoads;
import gy.gov.moh.nphrl.labplatform.imports.internal.BatchStatus.Move;
import gy.gov.moh.nphrl.labplatform.imports.internal.ImportBatchJdbc.BatchRow;
import gy.gov.moh.nphrl.labplatform.imports.internal.ImportBatchJdbc.NewBatch;
import gy.gov.moh.nphrl.labplatform.imports.internal.ImportRowJdbc.RowClass;
import gy.gov.moh.nphrl.labplatform.imports.internal.ImportRowJdbc.StagedRow;
import gy.gov.moh.nphrl.labplatform.shared.Provenances;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The imports module's tables and their SQL (main-application plan 5c (d), (l), S5.3), in the shared isolation context
 * ({@code ci} profile) on PostgreSQL 17.
 *
 * <ul>
 *   <li>A load is inserted in the state it is created in and read back whole; a final one carries its end time.
 *   <li>Every move of plan 5c (d) sets, in its one statement, exactly the columns {@link BatchStatus.Move} names; a
 *       stale version or state changes nothing; only that statement updates the table.
 *   <li>The department predicate: another department's load is neither found nor moved, and a scope that does not cover
 *       the department, a system scope, no scope and no transaction are refused.
 *   <li>Staged rows: written into a load of their own department only, read back by row number.
 *   <li>{@link SyntheticLoads#deleteAll()}: the synthetic loads and their rows go, a non-synthetic load stays.
 *   <li>The table's own guards: the end time against the state, no default for {@code is_synthetic}, the accession
 *       number's format and its pairing with the sample.
 * </ul>
 *
 * Synthetic data only. Every load this class writes is removed after each test, so no other test of the shared database
 * meets one.
 */
class ImportBatchJdbcIT extends DepartmentIsolationIT {

    private static final String REASON = "import-batch-test";
    private static final Instant CREATED = Instant.parse("2026-11-16T14:00:00Z");
    private static final Instant LATER = Instant.parse("2026-11-16T15:00:00Z");
    private static final String SHA = "ab".repeat(32);

    @Autowired
    private ImportBatchJdbc batches;

    @Autowired
    private ImportRowJdbc rows;

    @Autowired
    private SyntheticLoads syntheticLoads;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private TransactionTemplate transaction;

    private int nextBatchNo = 1;

    @BeforeEach
    void transactionTemplate() {
        transaction = new TransactionTemplate(transactionManager);
        removeEveryLoad();
    }

    @AfterEach
    void removeEveryLoad() {
        jdbc.sql("DELETE FROM import_row").update();
        jdbc.sql("DELETE FROM import_batch").update();
    }

    // ---- insert and read ----

    @Test
    void aStagedLoadIsInsertedAndReadBackWhole() {
        NewBatch batch = newBatch(HAEM_CHEM, BatchStatus.STAGED, true);

        inHead(HAEM_CHEM, () -> batches.insert(batch));
        BatchRow row =
                inHead(HAEM_CHEM, () -> batches.find(HAEM_CHEM, batch.id())).orElseThrow();

        assertThat(row.id()).isEqualTo(batch.id());
        assertThat(row.departmentId()).isEqualTo(HAEM_CHEM);
        assertThat(row.batchNo()).isEqualTo(batch.batchNo());
        assertThat(row.testCode()).isEqualTo("glucose");
        assertThat(row.profileVersion()).isEqualTo(1);
        assertThat(row.status()).isEqualTo(BatchStatus.STAGED);
        assertThat(row.outcomeCode()).isNull();
        assertThat(row.fileSha256()).isEqualTo(SHA);
        assertThat(row.fileBytes()).isEqualTo(1234L);
        assertThat(List.of(row.newRows(), row.sameRows(), row.differentRows(), row.invalidRows()))
                .containsExactly(3, 1, 1, 2);
        assertThat(row.periodFrom()).isEqualTo(LocalDate.parse("2026-11-10"));
        assertThat(row.periodTo()).isEqualTo(LocalDate.parse("2026-11-16"));
        assertThat(row.classificationVersion()).isEqualTo(1);
        assertThat(row.operationGeneration()).isZero();
        assertThat(row.operationStartedAt()).isNull();
        assertThat(row.finishedAt()).isNull();
        assertThat(row.createdBy()).isEqualTo(userId(HAEM_CHEM_HEAD));
        assertThat(row.createdAt()).isEqualTo(CREATED);
        assertThat(row.version()).isZero();
        assertThat(row.provenance().synthetic()).isTrue();
        // The file's hash is never printed (E64; privacy review of S5-U2, N8), as no staged row prints its values.
        assertThat(batch.toString()).doesNotContain(SHA).contains(batch.id().toString());
        assertThat(row.toString()).doesNotContain(SHA).contains(batch.id().toString());
    }

    @Test
    void aLoadCreatedFinalEndsAtItsCreationAndKeepsItsCode() {
        NewBatch refused = new NewBatch(
                UuidV7.next(),
                HAEM_CHEM,
                nextBatchNo++,
                "glucose",
                1,
                BatchStatus.REFUSED,
                "HEADER_NOT_THE_TEMPLATE",
                SHA,
                10,
                0,
                0,
                0,
                0,
                null,
                null,
                userId(HAEM_CHEM_HEAD),
                CREATED,
                Provenances.REAL);

        inHead(HAEM_CHEM, () -> batches.insert(refused));
        BatchRow row =
                inHead(HAEM_CHEM, () -> batches.find(HAEM_CHEM, refused.id())).orElseThrow();

        assertThat(row.status()).isEqualTo(BatchStatus.REFUSED);
        assertThat(row.outcomeCode()).isEqualTo("HEADER_NOT_THE_TEMPLATE");
        assertThat(row.finishedAt()).isEqualTo(CREATED);
        assertThat(row.provenance().synthetic()).isFalse();
        assertThat(row.periodFrom()).isNull();
    }

    @Test
    void aLoadIsNotInsertedInAStateItIsNotCreatedIn() {
        for (BatchStatus status : List.of(
                BatchStatus.ACCEPTING,
                BatchStatus.ACCEPTED,
                BatchStatus.REVERSING,
                BatchStatus.REVERSED,
                BatchStatus.DISCARDED)) {
            NewBatch batch = newBatch(HAEM_CHEM, status, true);
            assertThatThrownBy(() -> inHead(HAEM_CHEM, () -> batches.insert(batch)))
                    .as("%s", status)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(count("SELECT count(*) FROM import_batch")).isZero();
    }

    // ---- moves ----

    /**
     * Each move from a load placed in its source state (by test-only SQL, with a known generation, start, end and
     * version): the one statement sets the target state, raises the version by one and sets the generation, the start
     * and the end exactly as the move says, and changes no other column.
     */
    @ParameterizedTest
    @EnumSource(Move.class)
    void everyMoveSetsItsColumnsInOneStatement(Move move) {
        NewBatch batch = newBatch(HAEM_CHEM, BatchStatus.STAGED, true);
        inHead(HAEM_CHEM, () -> batches.insert(batch));
        Instant earlierStart = Instant.parse("2026-11-16T14:10:00Z");
        Instant earlierEnd = Instant.parse("2026-11-16T14:20:00Z");
        jdbc.sql("""
                        UPDATE import_batch
                           SET status = :status, operation_generation = 4, version = 7,
                               operation_started_at = :started, finished_at = :finished
                         WHERE id = :id
                        """)
                .param("status", move.from().name())
                // The start is set exactly while an operation runs (import_batch_operation_started_check).
                .param("started", running(move.from()) ? OffsetDateTime.ofInstant(earlierStart, ZoneOffset.UTC) : null)
                .param(
                        "finished",
                        move.from().unfinished() ? null : OffsetDateTime.ofInstant(earlierEnd, ZoneOffset.UTC))
                .param("id", batch.id())
                .update();
        Map<String, Object> before = otherColumns(batch.id());

        boolean moved = inHead(HAEM_CHEM, () -> batches.move(HAEM_CHEM, batch.id(), move, 7, LATER));

        assertThat(moved).isTrue();
        BatchRow row =
                inHead(HAEM_CHEM, () -> batches.find(HAEM_CHEM, batch.id())).orElseThrow();
        assertThat(row.status()).isEqualTo(move.to());
        assertThat(row.version()).isEqualTo(8);
        assertThat(row.operationGeneration()).isEqualTo(move.generation() == BatchStatus.Generation.RAISE ? 5 : 4);
        Instant expectedStart = switch (move.operationStart()) {
            case NOW -> LATER;
            case CLEAR -> null;
            case KEEP -> running(move.from()) ? earlierStart : null;
        };
        assertThat(row.operationStartedAt()).isEqualTo(expectedStart);
        assertThat(row.operationStartedAt() != null)
                .as("set exactly while an operation runs")
                .isEqualTo(running(move.to()));
        Instant expectedEnd =
                move.finish() == BatchStatus.Finish.NOW ? LATER : (move.from().unfinished() ? null : earlierEnd);
        assertThat(row.finishedAt()).isEqualTo(expectedEnd);
        assertThat(otherColumns(batch.id())).as("no other column changes").isEqualTo(before);
    }

    @Test
    void aStaleVersionOrAStaleStateChangesNothing() {
        NewBatch batch = newBatch(HAEM_CHEM, BatchStatus.STAGED, true);
        inHead(HAEM_CHEM, () -> batches.insert(batch));
        Map<String, Object> before = allColumns(batch.id());

        assertThat(inHead(HAEM_CHEM, () -> batches.move(HAEM_CHEM, batch.id(), Move.ACCEPT_REQUESTED, 1, LATER)))
                .as("a stale version")
                .isFalse();
        assertThat(inHead(HAEM_CHEM, () -> batches.move(HAEM_CHEM, batch.id(), Move.REVERSE_REQUESTED, 0, LATER)))
                .as("a stale state: the load is not ACCEPTED")
                .isFalse();
        assertThat(allColumns(batch.id())).isEqualTo(before);

        assertThat(inHead(HAEM_CHEM, () -> batches.move(HAEM_CHEM, batch.id(), Move.ACCEPT_REQUESTED, 0, LATER)))
                .isTrue();
        assertThat(inHead(HAEM_CHEM, () -> batches.move(HAEM_CHEM, batch.id(), Move.ACCEPT_REQUESTED, 0, LATER)))
                .as("the same request twice: the second finds the version moved")
                .isFalse();
    }

    /**
     * Plan 5c (d): only the transition statement writes {@code status}, {@code version}, {@code operation_generation},
     * {@code operation_started_at} and {@code finished_at} of an existing load. The class's statements are its
     * {@code static final String} fields; exactly one of them is an {@code UPDATE}, and it is the transition.
     */
    @Test
    void theTransitionIsTheOnlyUpdateOfTheClass() throws IllegalAccessException {
        List<String> updates = new ArrayList<>();
        int statements = 0;
        for (Field field : ImportBatchJdbc.class.getDeclaredFields()) {
            if (field.getType() == String.class && Modifier.isStatic(field.getModifiers())) {
                field.setAccessible(true);
                String sql = (String) field.get(null);
                statements++;
                if (sql.strip().toUpperCase(java.util.Locale.ROOT).startsWith("UPDATE")) {
                    updates.add(field.getName());
                }
            }
        }
        assertThat(statements)
                .as("insert, find, move, the next load number (S5.10), the SAME_FILE read (S5.10a) and the list"
                        + " (S5.10d)")
                .isEqualTo(6);
        assertThat(updates).containsExactly("MOVE");
        // Every literal of the class file, not only its static fields (code review of S5-U2, round 1, B9): an inline
        // statement, an INSERT ... ON CONFLICT DO UPDATE or any assignment to a controlled column outside MOVE fails.
        // It sees text blocks, folded constant concatenations, compile-time constants inlined from other classes,
        // concatenation recipes and constant format patterns. Its limits (code review of S5-U2, round 2, suggestion 5):
        // it does not see a statement built at run time from pieces, a non-constant static field of another class, SQL
        // read from a resource, or a write to the five columns from another allow-listed class (ImportRowJdbc or any
        // other); the plan asks this of this class only. And a later read filter such as "AND status = :s" in FIND
        // would fail it falsely: the pattern matches any "status =", not only a SET.
        Field moveField;
        try {
            moveField = ImportBatchJdbc.class.getDeclaredField("MOVE");
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException(e);
        }
        moveField.setAccessible(true);
        String move = (String) moveField.get(null);
        java.util.regex.Pattern writes = java.util.regex.Pattern.compile("(?is)\\bUPDATE\\b|\\bON\\s+CONFLICT\\b"
                + "|\\b(status|version|operation_generation|operation_started_at|finished_at)\\s*=");
        List<String> writing = gy.gov.moh.nphrl.labplatform.ClassFileStrings.literals(ImportBatchJdbc.class).stream()
                .filter(literal -> writes.matcher(literal).find())
                .toList();
        assertThat(writing)
                .as("the class's literals that write a controlled column")
                .containsExactly(move);
    }

    // ---- SAME_FILE's reach ----

    /**
     * Plan 5c (e), S5.10a (privacy review of unit S5-U4a, note 5 a): the {@code SAME_FILE} read finds the same file only
     * in a load of the same department and the same test that is {@code STAGED}, {@code ACCEPTING} or {@code ACCEPTED}.
     * Loads with the same hash in another department, for another test, or {@code REFUSED}, {@code NOTHING_TO_LOAD} or
     * {@code DISCARDED} are not found; the positive control is a {@code STAGED} load of the same department and test,
     * found, and found again once moved to {@code ACCEPTING} and to {@code ACCEPTED} (by test-only SQL).
     */
    @Test
    void theSameFileIsFoundOnlyInALiveLoadOfTheSameDepartmentAndTest() {
        NewBatch otherDepartment = newBatch(SEROLOGY, BatchStatus.STAGED, true);
        NewBatch otherTest = withTest(newBatch(HAEM_CHEM, BatchStatus.STAGED, true), "wbc");
        NewBatch refused = refused(newBatch(HAEM_CHEM, BatchStatus.REFUSED, true));
        NewBatch nothingToLoad = newBatch(HAEM_CHEM, BatchStatus.NOTHING_TO_LOAD, true);
        NewBatch discarded = newBatch(HAEM_CHEM, BatchStatus.STAGED, true);
        inHead(SEROLOGY, () -> batches.insert(otherDepartment));
        inHead(HAEM_CHEM, () -> {
            batches.insert(otherTest);
            batches.insert(refused);
            batches.insert(nothingToLoad);
            batches.insert(discarded);
        });
        jdbc.sql("UPDATE import_batch SET status = 'DISCARDED', finished_at = now() WHERE id = :id")
                .param("id", discarded.id())
                .update();
        assertThat(jdbc.sql("SELECT count(*) FROM import_batch WHERE file_sha256 = :sha")
                        .param("sha", SHA)
                        .query(Long.class)
                        .single())
                .as("five loads hold the same hash")
                .isEqualTo(5);

        assertThat(inHead(HAEM_CHEM, () -> batches.earlierLoadOfTheSameFile(HAEM_CHEM, "glucose", SHA)))
                .as("another department, another test, REFUSED, NOTHING_TO_LOAD, DISCARDED: none is the same file")
                .isEmpty();

        NewBatch staged = newBatch(HAEM_CHEM, BatchStatus.STAGED, true);
        inHead(HAEM_CHEM, () -> batches.insert(staged));
        assertThat(inHead(HAEM_CHEM, () -> batches.earlierLoadOfTheSameFile(HAEM_CHEM, "glucose", SHA)))
                .as("the positive control: a STAGED load of the same department and test")
                .contains(staged.batchNo());
        assertThat(inHead(HAEM_CHEM, () -> batches.earlierLoadOfTheSameFile(HAEM_CHEM, "glucose", "cd".repeat(32))))
                .as("another hash in the same department and test")
                .isEmpty();
        jdbc.sql("UPDATE import_batch SET status = 'ACCEPTING', operation_started_at = now() WHERE id = :id")
                .param("id", staged.id())
                .update();
        assertThat(inHead(HAEM_CHEM, () -> batches.earlierLoadOfTheSameFile(HAEM_CHEM, "glucose", SHA)))
                .as("ACCEPTING")
                .contains(staged.batchNo());
        jdbc.sql("""
                        UPDATE import_batch SET status = 'ACCEPTED', operation_started_at = NULL, finished_at = now()
                         WHERE id = :id
                        """).param("id", staged.id()).update();
        assertThat(inHead(HAEM_CHEM, () -> batches.earlierLoadOfTheSameFile(HAEM_CHEM, "glucose", SHA)))
                .as("ACCEPTED")
                .contains(staged.batchNo());
        assertThat(inHead(SEROLOGY, () -> batches.earlierLoadOfTheSameFile(SEROLOGY, "glucose", SHA)))
                .as("Serology's own STAGED load of the same test and hash is found in Serology")
                .contains(otherDepartment.batchNo());
    }

    // ---- department isolation ----

    @Test
    void anotherDepartmentsLoadIsNeitherFoundNorMoved() {
        NewBatch batch = newBatch(HAEM_CHEM, BatchStatus.STAGED, true);
        inHead(HAEM_CHEM, () -> batches.insert(batch));
        Map<String, Object> before = allColumns(batch.id());

        // A Serology scope asking about the Haem/Chem load under its own department: the predicate finds nothing.
        assertThat(inHead(SEROLOGY, () -> batches.find(SEROLOGY, batch.id()))).isEmpty();
        assertThat(inHead(SEROLOGY, () -> batches.move(SEROLOGY, batch.id(), Move.ACCEPT_REQUESTED, 0, LATER)))
                .isFalse();
        assertThat(inHead(SEROLOGY, () -> rows.rows(SEROLOGY, batch.id()))).isEmpty();
        assertThat(inHead(SEROLOGY, () -> batches.list(SEROLOGY, null, null, 10)))
                .isEmpty();
        assertThat(inHead(HAEM_CHEM, () -> batches.list(HAEM_CHEM, null, null, 10)))
                .as("control: its own department lists it")
                .extracting(BatchRow::id)
                .containsExactly(batch.id());
        // Naming the load's own department from a Serology scope is refused before any statement.
        assertThatThrownBy(() -> inHead(SEROLOGY, () -> batches.find(HAEM_CHEM, batch.id())))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage(ImportScope.NOT_PERMITTED);
        assertThatThrownBy(() ->
                        inHead(SEROLOGY, () -> batches.move(HAEM_CHEM, batch.id(), Move.ACCEPT_REQUESTED, 0, LATER)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> inHead(SEROLOGY, () -> rows.rows(HAEM_CHEM, batch.id())))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> inHead(SEROLOGY, () -> batches.list(HAEM_CHEM, null, null, 10)))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage(ImportScope.NOT_PERMITTED);
        assertThat(allColumns(batch.id())).isEqualTo(before);
    }

    @Test
    void aTaskOfTheDepartmentIsAllowedAndAnyOtherScopeIsRefused() {
        NewBatch batch = newBatch(HAEM_CHEM, BatchStatus.STAGED, true);
        inHead(HAEM_CHEM, () -> batches.insert(batch));

        java.util.Optional<BatchRow> inTask = AccessContextHolder.callInDepartmentTask(
                HAEM_CHEM,
                REASON,
                Set.of(Permission.RESULT_READ),
                () -> transaction.execute(status -> batches.find(HAEM_CHEM, batch.id())));
        assertThat(inTask).isPresent();
        assertThatThrownBy(() -> AccessContextHolder.callInDepartmentTask(
                        SEROLOGY,
                        REASON,
                        Set.of(Permission.RESULT_READ),
                        () -> transaction.execute(status -> batches.find(HAEM_CHEM, batch.id()))))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> AccessContextHolder.callInSystemScope(
                        REASON, () -> transaction.execute(status -> batches.find(HAEM_CHEM, batch.id()))))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> transaction.execute(status -> batches.find(HAEM_CHEM, batch.id())))
                .as("no scope")
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> {
                    try (AccessContextHolder.OpenScope user =
                            AccessContextHolder.openUserScope(accessContextOf(HAEM_CHEM_HEAD))) {
                        batches.find(HAEM_CHEM, batch.id());
                    }
                })
                .as("no transaction")
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(ImportScope.NO_TRANSACTION);
    }

    // ---- staged rows ----

    @Test
    void stagedRowsAreWrittenIntoALoadOfTheirOwnDepartmentOnly() {
        DepartmentRows haem = departmentRows(HAEM_CHEM);
        String accessionNo = accessionNoOf(haem.sampleId());
        NewBatch batch = newBatch(HAEM_CHEM, BatchStatus.STAGED, true);
        inHead(HAEM_CHEM, () -> batches.insert(batch));
        StagedRow named = new StagedRow(
                2, haem.sampleId(), accessionNo, "{\"value\": 5.4}", RowClass.NEW, "[]", List.of(), null, null);
        StagedRow invalid = new StagedRow(
                3,
                null,
                null,
                "{}",
                RowClass.INVALID,
                "[{\"field\": \"value\", \"code\": \"NOT_A_NUMBER\"}]",
                List.of(),
                null,
                null);

        assertThat(inHead(HAEM_CHEM, () -> rows.insert(HAEM_CHEM, batch.id(), List.of(invalid, named))))
                .isEqualTo(2);
        List<StagedRow> stored = inHead(HAEM_CHEM, () -> rows.rows(HAEM_CHEM, batch.id()));

        assertThat(stored).extracting(StagedRow::rowNo).containsExactly(2, 3);
        assertThat(stored.get(0).sampleId()).isEqualTo(haem.sampleId());
        assertThat(stored.get(0).accessionNo()).isEqualTo(accessionNo);
        assertThat(stored.get(0).rowClass()).isEqualTo(RowClass.NEW);
        assertThat(stored.get(1).accessionNo()).isNull();
        assertThat(stored.get(1).problemsJson()).contains("NOT_A_NUMBER");
        assertThat(stored.get(0).toString()).doesNotContain(accessionNo).doesNotContain("5.4");
        // A Serology row pointing at the Haem/Chem load: the composite key refuses it.
        assertThatThrownBy(() -> inHead(SEROLOGY, () -> rows.insert(SEROLOGY, batch.id(), List.of(invalid))))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(count("SELECT count(*) FROM import_row")).isEqualTo(2);
    }

    /**
     * Plan 5c (d), "What is never stored": the accession number lives only in {@code sample_id} and
     * {@code accession_no}, never as a key of {@code "values"} (review of S5-U2's last three commits, suggestion 1). The
     * values are written through the module's own insert as a bound JSON text, so the key-exists operator stays in the
     * migration's SQL. A row whose values hold the key {@code accession_no} is refused by the named check, with the
     * number nowhere in the message; beside it, the same row without the key is taken, and so is a row in which
     * {@code accession_no} is only a string value (the check reads keys, not values).
     */
    @Test
    void aStagedRowsValuesNeverHoldTheAccessionNumber() {
        NewBatch batch = newBatch(HAEM_CHEM, BatchStatus.STAGED, true);
        inHead(HAEM_CHEM, () -> batches.insert(batch));
        StagedRow withTheKey = new StagedRow(
                2,
                null,
                null,
                "{\"accession_no\": \"NPHRL-261123-0001\", \"value\": 5.4}",
                RowClass.INVALID,
                "[]",
                List.of(),
                null,
                null);
        StagedRow withoutIt =
                new StagedRow(2, null, null, "{\"value\": 5.4}", RowClass.INVALID, "[]", List.of(), null, null);
        StagedRow asAValueOnly = new StagedRow(
                3, null, null, "{\"kit_lot\": \"accession_no\"}", RowClass.INVALID, "[]", List.of(), null, null);

        assertThatThrownBy(() -> inHead(HAEM_CHEM, () -> rows.insert(HAEM_CHEM, batch.id(), List.of(withTheKey))))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("import_row_values_without_accession_no_check")
                .hasMessageNotContaining("NPHRL-261123-0001");
        assertThat(count("SELECT count(*) FROM import_row")).isZero();
        assertThat(inHead(HAEM_CHEM, () -> rows.insert(HAEM_CHEM, batch.id(), List.of(withoutIt, asAValueOnly))))
                .as("positive control: the same row without the key, and the name as a value only")
                .isEqualTo(2);
    }

    // ---- the seed's deletes ----

    @Test
    void theSeedsDeleteRemovesSyntheticLoadsAndTheirRowsOnly() {
        NewBatch synthetic = newBatch(HAEM_CHEM, BatchStatus.STAGED, true);
        NewBatch real = newBatch(HAEM_CHEM, BatchStatus.STAGED, false);
        StagedRow row = new StagedRow(2, null, null, "{}", RowClass.INVALID, "[]", List.of(), null, null);
        inHead(HAEM_CHEM, () -> {
            batches.insert(synthetic);
            batches.insert(real);
            rows.insert(HAEM_CHEM, synthetic.id(), List.of(row));
            return rows.insert(HAEM_CHEM, real.id(), List.of(row));
        });

        SyntheticLoads.Deleted deleted = AccessContextHolder.callInSystemScope(
                SyntheticLoads.SEED_SCOPE_REASON, () -> transaction.execute(status -> syntheticLoads.deleteAll()));

        assertThat(deleted).isEqualTo(new SyntheticLoads.Deleted(1, 1));
        assertThat(jdbc.sql("SELECT id FROM import_batch").query(UUID.class).list())
                .containsExactly(real.id());
        assertThat(jdbc.sql("SELECT batch_id FROM import_row").query(UUID.class).list())
                .containsExactly(real.id());
    }

    /**
     * B10 (code review of S5-U2, round 1): a synthetic load whose rows were committed after the reset deleted the rows
     * (an upload between the reset's two statements) is left for the next reset, not a foreign-key failure that rolls
     * the reset back. The interleaving is played by running the second statement alone.
     */
    @Test
    void theSeedsLoadDeleteLeavesALoadThatGainedRowsInsteadOfFailing() throws ReflectiveOperationException {
        NewBatch withRows = newBatch(HAEM_CHEM, BatchStatus.STAGED, true);
        NewBatch withoutRows = newBatch(HAEM_CHEM, BatchStatus.STAGED, true);
        StagedRow row = new StagedRow(2, null, null, "{}", RowClass.INVALID, "[]", List.of(), null, null);
        inHead(HAEM_CHEM, () -> {
            batches.insert(withRows);
            batches.insert(withoutRows);
            return rows.insert(HAEM_CHEM, withRows.id(), List.of(row));
        });
        Field deleteBatches = SyntheticLoadsJdbc.class.getDeclaredField("DELETE_BATCHES");
        deleteBatches.setAccessible(true);

        int deleted = jdbc.sql((String) deleteBatches.get(null)).update();

        assertThat(deleted).isEqualTo(1);
        assertThat(jdbc.sql("SELECT id FROM import_batch").query(UUID.class).list())
                .containsExactly(withRows.id());
    }

    @Test
    void theSeedsDeleteIsRefusedOutsideTheSeedsScopeOrTransaction() {
        NewBatch synthetic = newBatch(HAEM_CHEM, BatchStatus.STAGED, true);
        inHead(HAEM_CHEM, () -> batches.insert(synthetic));

        assertThatThrownBy(() -> AccessContextHolder.callInSystemScope(
                        "not-the-seed", () -> transaction.execute(status -> syntheticLoads.deleteAll())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(SyntheticLoadsJdbc.REFUSED);
        assertThatThrownBy(() -> AccessContextHolder.callInSystemScope(
                        SyntheticLoads.SEED_SCOPE_REASON, () -> syntheticLoads.deleteAll()))
                .as("no transaction")
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> inHead(HAEM_CHEM, () -> syntheticLoads.deleteAll()))
                .as("a user scope")
                .isInstanceOf(IllegalStateException.class);
        assertThat(count("SELECT count(*) FROM import_batch")).isOne();
    }

    // ---- the table's own guards ----

    @Test
    void theTableRefusesAnEndTimeThatDisagreesWithTheStateAndAMissingSyntheticFlag() {
        NewBatch batch = newBatch(HAEM_CHEM, BatchStatus.STAGED, true);
        inHead(HAEM_CHEM, () -> batches.insert(batch));

        assertThatThrownBy(() -> jdbc.sql("UPDATE import_batch SET finished_at = now() WHERE id = :id")
                        .param("id", batch.id())
                        .update())
                .as("a staged load has no end")
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("import_batch_finished_when_settled_check");
        assertThatThrownBy(() -> jdbc.sql("UPDATE import_batch SET status = 'ACCEPTED' WHERE id = :id")
                        .param("id", batch.id())
                        .update())
                .as("an accepted load has an end")
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("import_batch_finished_when_settled_check");
        assertThatThrownBy(() -> jdbc.sql("UPDATE import_batch SET operation_started_at = now() WHERE id = :id")
                        .param("id", batch.id())
                        .update())
                .as("a staged load runs no operation, so it has no start")
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("import_batch_operation_started_check");
        assertThatThrownBy(() -> jdbc.sql("UPDATE import_batch SET status = 'ACCEPTING' WHERE id = :id")
                        .param("id", batch.id())
                        .update())
                .as("an accept that runs has its start")
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("import_batch_operation_started_check");
        assertThatThrownBy(
                        () -> jdbc.sql("UPDATE import_batch SET status = 'REFUSED', finished_at = now() WHERE id = :id")
                                .param("id", batch.id())
                                .update())
                .as("a refused load records its code")
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("import_batch_refused_has_code_check");
        NewBatch refusedWithoutCode = new NewBatch(
                UuidV7.next(),
                HAEM_CHEM,
                nextBatchNo++,
                "glucose",
                1,
                BatchStatus.REFUSED,
                null,
                SHA,
                1,
                0,
                0,
                0,
                0,
                null,
                null,
                userId(HAEM_CHEM_HEAD),
                CREATED,
                Provenances.SYNTHETIC);
        assertThatThrownBy(() -> inHead(HAEM_CHEM, () -> batches.insert(refusedWithoutCode)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a refused load records its code");
        assertThatThrownBy(() -> jdbc.sql("""
                                INSERT INTO import_batch (id, department_id, batch_no, test_code, profile_version,
                                    status, file_sha256, file_bytes, new_rows, same_rows, different_rows, invalid_rows,
                                    classification_version, operation_generation, created_by, created_at, version)
                                VALUES (:id, :department, 999, 'glucose', 1, 'STAGED', :sha, 1, 0, 0, 0, 0, 1, 0,
                                        :user, now(), 0)
                                """)
                        .param("id", UuidV7.next())
                        .param("department", HAEM_CHEM)
                        .param("sha", SHA)
                        .param("user", userId(HAEM_CHEM_HEAD))
                        .update())
                .as("is_synthetic has no default")
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("is_synthetic");

        // D292: a row's number is its spreadsheet row; the header is row 1, so the first data row is 2 (code review
        // round 2, suggestion 4).
        String row = """
                INSERT INTO import_row (batch_id, department_id, row_no, sample_id, accession_no, "values", class,
                                        problems, different_fields)
                VALUES (:batch, :department, :rowNo, NULL, NULL, '{}', 'INVALID', '[]', '{}')
                """;
        assertThatThrownBy(() -> jdbc.sql(row)
                        .param("batch", batch.id())
                        .param("department", HAEM_CHEM)
                        .param("rowNo", 1)
                        .update())
                .as("row 1 is the header, never a staged row")
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("import_row_row_no_check");
        assertThat(jdbc.sql(row)
                        .param("batch", batch.id())
                        .param("department", HAEM_CHEM)
                        .param("rowNo", 2)
                        .update())
                .as("positive control: the first data row")
                .isOne();
    }

    @Test
    void aStagedRowKeepsAnAccessionNumberOnlyWellFormedAndWithItsSample() {
        DepartmentRows haem = departmentRows(HAEM_CHEM);
        NewBatch batch = newBatch(HAEM_CHEM, BatchStatus.STAGED, true);
        inHead(HAEM_CHEM, () -> batches.insert(batch));
        String insert = """
                INSERT INTO import_row (batch_id, department_id, row_no, sample_id, accession_no, "values", class,
                                        problems, different_fields)
                VALUES (:batch, :department, :rowNo, :sample, :accessionNo, '{}', 'INVALID', '[]', '{}')
                """;

        assertThatThrownBy(() -> jdbc.sql(insert)
                        .param("batch", batch.id())
                        .param("department", HAEM_CHEM)
                        .param("rowNo", 2)
                        .param("sample", haem.sampleId())
                        .param("accessionNo", "XNAME-0001")
                        .update())
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("import_row_accession_no_format_check")
                // The failing row is not in the message because the JDBC driver is set to leave the server's detail
                // out (logServerErrorDetail: false, application.yaml). That says nothing of the database server's own
                // log, which writes "Failing row contains (...)" unless log_error_verbosity is terse: a hosting item on
                // the deferred register (privacy review of S5-U2, N4).
                .hasMessageNotContaining("XNAME-0001");
        assertThatThrownBy(() -> jdbc.sql(insert)
                        .param("batch", batch.id())
                        .param("department", HAEM_CHEM)
                        .param("rowNo", 3)
                        .param("sample", null)
                        .param("accessionNo", accessionNoOf(haem.sampleId()))
                        .update())
                .as("an accession number without its sample")
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("import_row_sample_with_accession_no_check");
    }

    // ---- helpers ----

    /** An accept or reverse runs: the states in which {@code operation_started_at} is set. */
    private static boolean running(BatchStatus status) {
        return status == BatchStatus.ACCEPTING || status == BatchStatus.REVERSING;
    }

    private NewBatch newBatch(UUID department, BatchStatus status, boolean synthetic) {
        return new NewBatch(
                UuidV7.next(),
                department,
                nextBatchNo++,
                "glucose",
                1,
                status,
                null,
                SHA,
                1234,
                3,
                1,
                1,
                2,
                LocalDate.parse("2026-11-10"),
                LocalDate.parse("2026-11-16"),
                userId(department.equals(HAEM_CHEM) ? HAEM_CHEM_HEAD : SEROLOGY_HEAD),
                CREATED,
                synthetic ? Provenances.SYNTHETIC : Provenances.REAL);
    }

    /** {@code batch} for another test. */
    private static NewBatch withTest(NewBatch batch, String testCode) {
        return new NewBatch(
                batch.id(),
                batch.departmentId(),
                batch.batchNo(),
                testCode,
                batch.profileVersion(),
                batch.status(),
                batch.outcomeCode(),
                batch.fileSha256(),
                batch.fileBytes(),
                batch.newRows(),
                batch.sameRows(),
                batch.differentRows(),
                batch.invalidRows(),
                batch.periodFrom(),
                batch.periodTo(),
                batch.createdBy(),
                batch.createdAt(),
                batch.provenance());
    }

    /** {@code batch} as a refused load: its code, no counts, no period. */
    private static NewBatch refused(NewBatch batch) {
        return new NewBatch(
                batch.id(),
                batch.departmentId(),
                batch.batchNo(),
                batch.testCode(),
                batch.profileVersion(),
                BatchStatus.REFUSED,
                "HEADER_NOT_THE_TEMPLATE",
                batch.fileSha256(),
                batch.fileBytes(),
                0,
                0,
                0,
                0,
                null,
                null,
                batch.createdBy(),
                batch.createdAt(),
                batch.provenance());
    }

    /** Runs {@code work} as the department's lab head, in a transaction. */
    private <T> T inHead(UUID department, Supplier<T> work) {
        String head = department.equals(HAEM_CHEM) ? HAEM_CHEM_HEAD : SEROLOGY_HEAD;
        try (AccessContextHolder.OpenScope user = AccessContextHolder.openUserScope(accessContextOf(head))) {
            return transaction.execute(status -> work.get());
        }
    }

    private void inHead(UUID department, Runnable work) {
        inHead(department, () -> {
            work.run();
            return null;
        });
    }

    private Map<String, Object> allColumns(UUID id) {
        return jdbc.sql("SELECT * FROM import_batch WHERE id = :id")
                .param("id", id)
                .query()
                .singleRow();
    }

    /** Every column but the five the transition controls. */
    private Map<String, Object> otherColumns(UUID id) {
        Map<String, Object> columns = new java.util.HashMap<>(allColumns(id));
        for (String controlled :
                List.of("status", "version", "operation_generation", "operation_started_at", "finished_at")) {
            columns.remove(controlled);
        }
        return columns;
    }

    private String accessionNoOf(UUID sampleId) {
        return jdbc.sql("SELECT accession_no FROM sample WHERE id = :id")
                .param("id", sampleId)
                .query(String.class)
                .single();
    }

    private long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }
}
