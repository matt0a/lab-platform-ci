package gy.gov.moh.nphrl.labplatform.testsupport;

import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.postgresql.util.PSQLException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Test support for susceptibility letters (main-application plan, stage 7, step M7.3; since step M7.7 the only tables
 * are {@code ast_test} and {@code ast_result}): every test that writes a letter by SQL writes it here, as the writers of
 * the application and the seed do.
 *
 * <p><b>A letter</b> (5f (c)): the isolate's {@code FORM_LETTERS} test, written once for the isolate
 * (no card; the department's form-statement setting, "CLSI M100, 36th edition", created for a department that has none
 * yet; {@code recorded_at} and {@code recorded_by} from the culture result's {@code entered_at} and {@code entered_by};
 * the isolate's {@code is_synthetic}), and per letter an {@code ast_result} row with an id of its own, {@code TESTED}, the
 * letter as category, {@code NOT_RECORDED}, {@code REPORTED} and the letter's {@code is_synthetic}.
 *
 * <p>{@link #insertAll} (and {@link #insert}, one letter) is <b>one statement</b>, so it is one transaction even on an
 * auto-commit connection, and nothing of a refused write commits. <b>What names the refusal</b> of one letter with one
 * thing wrong: the letter, {@code ast_result_category_check}; the antibiotic, {@code ast_result_antibiotic_fk}; a second
 * letter for one antibiotic, {@code ast_result_test_antibiotic_key}; the first letter of another department's isolate,
 * {@code ast_test_isolate_fk}; an isolate that does not exist, the NOT NULL of {@code ast_test_id} (it gets no test).
 *
 * <p>The two delete methods ({@link #deleteForIsolates} and, from step M7.6a, {@link #deleteSyntheticOfDepartment})
 * delete with the {@link JdbcClient} they are given: the test context's, until the second of stage 4's step M4.3 and
 * unit M7-U3 to merge moves their call sites to the owner's connection (5f (h), "The owner connection for test
 * clean-ups"). All data is synthetic; nothing here holds a patient identifier.
 */
public final class LetterRows {

    /** The breakpoint statement of culture v3, the only form version with letters (migration A1's row). */
    public static final String FORM_STATEMENT = "CLSI M100, 36th edition";

    /** PostgreSQL's SQLSTATE of a null in a NOT NULL column. */
    private static final String NOT_NULL_VIOLATION = "23502";

    /** The columns that refer to the two rows a concurrent writer may insert first: the setting and the letters test. */
    private static final Set<String> COLUMNS_OF_A_CONCURRENT_ROW = Set.of("interpretation_setting_id", "ast_test_id");

    /** One letter of an isolate: the antibiotic code and the letter as recorded. */
    public record Letter(UUID isolate, String antibiotic, String letter) {

        public Letter {
            Objects.requireNonNull(isolate, "isolate");
        }
    }

    /**
     * The department's form-statement setting: inserted if absent (a department other than Microbiology has none),
     * then found by its unique key. Runs only once a letter exists ({@code letters}).
     */
    private static final String SETTING_CTES = """
            new_setting AS (
                INSERT INTO interpretation_setting (id, department_id, standard, guideline_text, origin, created_at)
                SELECT :settingId, :department, 'CLSI', :statement, 'FORM_STATEMENT', now()
                 WHERE EXISTS (SELECT 1 FROM letters)
                ON CONFLICT ON CONSTRAINT interpretation_setting_key DO NOTHING
                RETURNING id
            ), setting AS (
                SELECT id FROM new_setting
                UNION ALL
                SELECT s.id FROM interpretation_setting s
                 WHERE s.department_id = :department AND s.standard = 'CLSI' AND s.guideline_text = :statement
                   AND s.parameter_set_name IS NULL AND s.parameter_set_modified_on IS NULL
                   AND s.software_version IS NULL AND s.origin = 'FORM_STATEMENT'
            )""";

    /**
     * Each isolate's letters test (inserted once, else the one that exists), then one result per letter. The isolates
     * are {@code :testIsolates}, each with its new test id at the same place of {@code :testIds}. The tests are joined
     * with a LEFT JOIN on purpose: a letter whose test this statement cannot see (another session has just inserted it),
     * or whose isolate does not exist, asks for a result with no test, which the NOT NULL of {@code ast_test_id} refuses,
     * so nothing of the write commits. An inner join would drop the result without a word.
     */
    private static final String TESTS_AND_RESULTS = """
            , new_tests AS (
                INSERT INTO ast_test (id, department_id, isolate_id, source, card_code, interpretation_setting_id,
                                      recorded_at, recorded_by, is_synthetic)
                SELECT CAST(n.id AS uuid), :department, i.id, 'FORM_LETTERS', NULL, (SELECT id FROM setting LIMIT 1),
                       r.entered_at, r.entered_by, i.is_synthetic
                  FROM unnest(CAST(:testIds AS text[]), CAST(:testIsolates AS text[])) AS n(id, isolate)
                  JOIN result_isolate i ON i.id = CAST(n.isolate AS uuid)
                  JOIN result r ON r.id = i.result_id
                 WHERE EXISTS (SELECT 1 FROM letters)
                ON CONFLICT (isolate_id) WHERE source = 'FORM_LETTERS' DO NOTHING
                RETURNING id, isolate_id
            ), tests AS (
                SELECT id, isolate_id FROM new_tests
                UNION ALL
                SELECT a.id, a.isolate_id FROM ast_test a
                 WHERE a.isolate_id = ANY(CAST(:testIsolates AS uuid[])) AND a.source = 'FORM_LETTERS'
            )
            INSERT INTO ast_result (id, ast_test_id, department_id, antibiotic_code, outcome, category, method,
                                    reported, is_synthetic)
            SELECT l.id, t.id, l.department_id, l.antibiotic_code, 'TESTED', l.interpretation, 'NOT_RECORDED',
                   'REPORTED', l.is_synthetic
              FROM letters l LEFT JOIN tests t ON t.isolate_id = l.isolate_id
            """;

    /** The letters asked for, as rows; the setting and the tests, then one result per letter. */
    private static final String INSERT = """
            WITH letters AS (
                SELECT CAST(t.id AS uuid) AS id, CAST(t.isolate AS uuid) AS isolate_id,
                       CAST(:department AS uuid) AS department_id, t.code AS antibiotic_code, t.letter AS interpretation,
                       CAST(:synthetic AS boolean) AS is_synthetic
                  FROM unnest(CAST(:ids AS text[]), CAST(:isolates AS text[]), CAST(:codes AS text[]),
                              CAST(:letters AS text[])) AS t(id, isolate, code, letter)
            ), """ + SETTING_CTES + TESTS_AND_RESULTS;

    private LetterRows() {}

    /**
     * One letter of an isolate, with the isolate's letters test when it has none yet, in one statement; returns the id
     * of its {@code ast_result} row.
     *
     * @param department the letter's department (the isolate's, unless a test means the write to be refused)
     * @param letter {@code S}, {@code I} or {@code R}; anything else is refused by {@code ast_result_category_check}, and
     *     nothing is written
     * @param synthetic the letter's flag (the test takes the isolate's flag)
     */
    public static UUID insert(
            JdbcClient jdbc, UUID isolate, UUID department, String antibiotic, String letter, boolean synthetic) {
        return insertAll(jdbc, department, synthetic, List.of(new Letter(isolate, antibiotic, letter)))
                .getFirst();
    }

    /**
     * Letters of one department, all with the same flag, in one statement (set-based, for fixtures of thousands of
     * letters); returns their ids in the given order.
     *
     * <p>Every letter asks for a result, so the statement writes them all or is refused; the count check at the end is a
     * second look, and no case is known in which it would find a gap. On an auto-commit connection it runs after the
     * statement has committed, so it would report a gap and not undo it.
     */
    public static List<UUID> insertAll(JdbcClient jdbc, UUID department, boolean synthetic, List<Letter> letters) {
        Objects.requireNonNull(department, "department");
        List<UUID> ids = new ArrayList<>();
        List<String> isolates = new ArrayList<>();
        List<String> codes = new ArrayList<>();
        List<String> values = new ArrayList<>();
        Set<UUID> distinct = new LinkedHashSet<>();
        for (Letter letter : letters) {
            ids.add(UuidV7.next());
            isolates.add(letter.isolate().toString());
            codes.add(letter.antibiotic());
            values.add(letter.letter());
            distinct.add(letter.isolate());
        }
        if (letters.isEmpty()) {
            return ids;
        }
        int results = againIfAConcurrentRowWasNotYetVisible(() -> jdbc.sql(INSERT)
                .param("ids", ids.stream().map(UUID::toString).toArray(String[]::new))
                .param("isolates", isolates.toArray(String[]::new))
                .param("codes", codes.toArray(String[]::new))
                .param("letters", values.toArray(String[]::new))
                .param("department", department)
                .param("synthetic", synthetic)
                .param("settingId", UuidV7.next())
                .param("statement", FORM_STATEMENT)
                .param("testIds", newIds(distinct.size()))
                .param("testIsolates", distinct.stream().map(UUID::toString).toArray(String[]::new))
                .update());
        if (results != ids.size()) {
            throw new IllegalStateException("Asked for " + ids.size() + " letters but wrote " + results + " results");
        }
        return ids;
    }

    /**
     * Runs the write, and again if it failed only because a row another session had just committed was not visible to
     * it (a letter of an isolate that does not exist looks the same, and is refused on the last attempt as on the first).
     * The statement inserts two rows that a concurrent writer may insert first: the department's setting (review of
     * unit M7-U1, code 5) and the isolate's letters test (Codex's re-check of that unit). The loser waits on the
     * winner's key and then does nothing, and its statement's snapshot, taken before the winner committed, does not see
     * the winner's row; the row that refers to it would get null and is refused, so the whole statement fails and writes
     * nothing. On an auto-commit connection the next attempt, a new statement with a new snapshot, finds the committed
     * row; at most three attempts, since one write can lose each of the two races once. <b>Inside a caller's transaction
     * there is no further attempt</b> (code confirm, suggestion 2): the failure has aborted that transaction, so another
     * statement would fail only with "current transaction is aborted" and hide the cause; the first failure is thrown as
     * it is.
     */
    private static int againIfAConcurrentRowWasNotYetVisible(Supplier<Integer> write) {
        for (int attempt = 1; ; attempt++) {
            try {
                return write.get();
            } catch (DataIntegrityViolationException failure) {
                if (attempt == 3
                        || TransactionSynchronizationManager.isActualTransactionActive()
                        || !namesAMissingRow(failure)) {
                    throw failure;
                }
            }
        }
    }

    /**
     * Whether the refusal is a null in a column that refers to one of the two rows a concurrent writer may insert: read
     * from the SQLSTATE and the column field of the server's error, not from its message, whose text depends on the
     * server's language.
     */
    private static boolean namesAMissingRow(DataIntegrityViolationException failure) {
        return failure.getMostSpecificCause() instanceof PSQLException refused
                && NOT_NULL_VIOLATION.equals(refused.getSQLState())
                && refused.getServerErrorMessage() != null
                && COLUMNS_OF_A_CONCURRENT_ROW.contains(
                        String.valueOf(refused.getServerErrorMessage().getColumn()));
    }

    /**
     * Deletes the isolates' letters, {@code ast_result} first, then {@code ast_test}, with {@code jdbc}: the test
     * context's client until the owner rule of 5f (h) moves the call.
     *
     * @return the number of {@code ast_result} rows deleted
     */
    public static int deleteForIsolates(JdbcClient jdbc, Collection<UUID> isolates) {
        UUID[] ids = isolates.toArray(UUID[]::new);
        int results = jdbc.sql("""
                        DELETE FROM ast_result
                         WHERE ast_test_id IN (SELECT id FROM ast_test WHERE isolate_id = ANY(:ids))
                        """).param("ids", ids).update();
        jdbc.sql("DELETE FROM ast_test WHERE isolate_id = ANY(:ids)")
                .param("ids", ids)
                .update();
        return results;
    }

    /**
     * Deletes the department's synthetic rows of the two tables, {@code ast_result} first, then the
     * {@code ast_test} rows no result is left under (a synthetic test may hold a non-synthetic result, which stays, and
     * so does its test), with {@code jdbc}; on the test context's auto-commit client each statement commits before the
     * caller goes on. The set-up line before a seed test's direct call of a component's delete (5f, step M7.6a,
     * "Direct calls to a component's delete"), valid before step M7.7a (the component then finds none of these rows)
     * and after it (the component deletes none). The owner rule of 5f (h) moves
     * the call sites later.
     *
     * @return the number of {@code ast_result} rows deleted
     */
    public static int deleteSyntheticOfDepartment(JdbcClient jdbc, UUID department) {
        Objects.requireNonNull(department, "department");
        int results = jdbc.sql("DELETE FROM ast_result WHERE is_synthetic AND department_id = :department")
                .param("department", department)
                .update();
        jdbc.sql("""
                        DELETE FROM ast_test t
                         WHERE t.is_synthetic AND t.department_id = :department
                           AND NOT EXISTS (SELECT 1 FROM ast_result r WHERE r.ast_test_id = t.id)
                        """).param("department", department).update();
        return results;
    }

    private static String[] newIds(int count) {
        String[] ids = new String[count];
        for (int i = 0; i < count; i++) {
            ids[i] = UuidV7.next().toString();
        }
        return ids;
    }
}
