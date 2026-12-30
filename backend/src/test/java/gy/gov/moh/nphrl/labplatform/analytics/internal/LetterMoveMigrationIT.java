package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static gy.gov.moh.nphrl.labplatform.analytics.internal.LetterMoveMigrationSupport.COPY;
import static gy.gov.moh.nphrl.labplatform.analytics.internal.LetterMoveMigrationSupport.ISOLATES_WITH_LETTERS;
import static gy.gov.moh.nphrl.labplatform.analytics.internal.LetterMoveMigrationSupport.LETTERS;
import static gy.gov.moh.nphrl.labplatform.analytics.internal.LetterMoveMigrationSupport.MICRO;
import static gy.gov.moh.nphrl.labplatform.analytics.internal.LetterMoveMigrationSupport.MICRO_SETTING;
import static gy.gov.moh.nphrl.labplatform.analytics.internal.LetterMoveMigrationSupport.PRE_WRITTEN_LETTERS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.MigrationVersions;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Migration A3 (main-application plan, stage 7, step M7.4; finding 6): the letters written before step M7.3 to the old
 * letters table ({@code result_isolate_susceptibility} only) copied into {@code ast_test} and {@code ast_result}, on
 * data present when it ran. A container of its own is migrated to A2's
 * version and filled by SQL with the earlier state ({@link LetterMoveMigrationSupport}: eleven cases, among them a
 * culture without isolates, an isolate without letters, one with exactly one letter, a culture with three isolates, an
 * {@code OTHER} specimen, a {@code REJECTED} culture with letters, non-synthetic rows, a letter for an antibiotic now
 * inactive, an isolate already written by M7.3's writer and a form version without a statement); then Flyway runs A3.
 *
 * <ul>
 *   <li>{@code ast_result} equals the old table by id, isolate, department, antibiotic, letter and flag, every row
 *       {@code TESTED}, {@code NOT_RECORDED}, {@code REPORTED}, with no measured value;
 *   <li>one {@code FORM_LETTERS} test per isolate with letters, none for the others, no card;
 *   <li>the pre-written isolate keeps its one test and its rows (not copied twice);
 *   <li>the new tests' ids are UUIDv7s whose time is the result's {@code entered_at}; {@code recorded_at} and
 *       {@code recorded_by} are the result's, {@code is_synthetic} the isolate's;
 *   <li>the culture v3 tests point at migration A1's setting, the version 2 test at a {@code NOT_STATED} form-statement
 *       setting with no text, the only setting A3 adds;
 *   <li>no old row is changed (letters, isolates, results), and the temporary function no longer exists.
 * </ul>
 *
 * A second case, the failure (Erratum 1 to 5f, Y24), checks what the migration does with letters it cannot copy (one
 * of each of the three cases A3's header names): it is refused with the count only, and nothing of it remains. A third
 * case shows A3's lock: a letter write left open by another session makes the copy wait, and the letter is then
 * copied. Every count is checked against the cases' own numbers first, never against an empty table.
 */
class LetterMoveMigrationIT {

    /**
     * The runbook's read-only diagnostic query for a database <b>without</b> real data (plan 5f, Erratum 1, Y24;
     * register item 188 (f)): the letters migration A3 cannot copy, and the rows in their way. Step M7.4's evidence
     * quotes this text; this constant is the copy that is run (on a database with real data, see register item 187
     * before running anything).
     *
     * <p>Run on a database where A3 was refused, which then stands right below A3 with nothing of A3 kept. It selects
     * five ids and nothing else: the old letter's id, its isolate, its department, the conflicting {@code ast_result}
     * row's id and the isolate's letters test's id (null when the isolate has no {@code FORM_LETTERS} test yet); never a
     * patient code, an accession number or a field of the sample. A letter with two rows in its way is listed twice, once
     * per row, so the query's rows can outnumber the count in A3's refusal; {@code count(DISTINCT letter_id)} equals it.
     * It lists the letters that stop A3, by the three cases A3's header names, and no other: A3's final check (a
     * {@code NOT EXISTS}) written as a {@code SELECT} alone would list every letter not yet copied, because a refused A3
     * keeps no copy (register item 188 (f)). A letter whose isolate has no letters test yet gets one from A3, so that is
     * no cause on its own: such a letter is listed only through case (1), with a null test id. After a successful A3 it
     * lists nothing.
     */
    static final String DIAGNOSTIC_QUERY = """
            SELECT l.id            AS letter_id,
                   l.isolate_id    AS isolate_id,
                   l.department_id AS department_id,
                   a.id            AS conflicting_ast_result_id,
                   t.id            AS conflicting_ast_test_id
              FROM result_isolate_susceptibility l
              JOIN result_isolate i ON i.id = l.isolate_id AND i.department_id = l.department_id
              LEFT JOIN ast_test t
                     ON t.isolate_id = l.isolate_id AND t.department_id = l.department_id
                    AND t.source = 'FORM_LETTERS'
              LEFT JOIN ast_result a
                     ON a.id = l.id
                     OR (a.ast_test_id = t.id AND a.antibiotic_code = l.antibiotic_code AND a.id <> l.id)
             WHERE
                   -- (1) a row of ast_result already holds the letter's id but is not its equal copy
                   (EXISTS (SELECT 1 FROM ast_result x WHERE x.id = l.id)
                    AND NOT EXISTS (
                        SELECT 1
                          FROM ast_result c
                          JOIN ast_test u ON u.id = c.ast_test_id AND u.department_id = c.department_id
                         WHERE c.id = l.id
                           AND u.isolate_id = l.isolate_id AND u.source = 'FORM_LETTERS'
                           AND u.is_synthetic = i.is_synthetic
                           AND c.department_id = l.department_id AND c.antibiotic_code = l.antibiotic_code
                           AND c.outcome = 'TESTED' AND c.category = l.interpretation
                           AND c.method = 'NOT_RECORDED' AND c.reported = 'REPORTED'
                           AND c.mic_sign IS NULL AND c.mic_value IS NULL AND c.mic_unit IS NULL
                           AND c.zone_mm IS NULL
                           AND c.is_synthetic = l.is_synthetic))
                   -- (2) the isolate's letters test already holds another row for the letter's antibiotic
                OR EXISTS (SELECT 1 FROM ast_result y
                            WHERE y.ast_test_id = t.id AND y.antibiotic_code = l.antibiotic_code AND y.id <> l.id)
                   -- (3) the isolate's letters test exists with a flag other than its isolate's
                OR t.is_synthetic <> i.is_synthetic
             ORDER BY l.id, a.id
            """;

    @Test
    void theEarlierLettersAreCopiedOnceEachWithTheirIdsLettersAndFlags() {
        assertThat(Long.parseLong(MigrationVersions.of(LetterMoveMigrationSupport.TABLES)))
                .as("A2 is numbered before A3")
                .isLessThan(Long.parseLong(MigrationVersions.of(COPY)));
        try (LetterMoveMigrationSupport support = LetterMoveMigrationSupport.beforeTheCopy()) {
            JdbcClient jdbc = support.jdbc();
            List<String> lettersBefore = support.oldLetters();
            List<String> isolatesBefore = rows(jdbc, """
                    SELECT id || '|' || result_id || '|' || department_id || '|' || position || '|' || organism_code
                           || '|' || screen_complete || '|' || phenotypes::text || '|' || is_synthetic
                      FROM result_isolate ORDER BY id
                    """);
            List<String> resultsBefore = rows(jdbc, """
                    SELECT id || '|' || interpretation || '|' || attributes::text || '|' || entered_by || '|'
                           || entered_at || '|' || is_synthetic
                      FROM result ORDER BY id
                    """);
            List<String> settingsBefore = rows(jdbc, "SELECT id::text FROM interpretation_setting ORDER BY id");
            UUID preWrittenTest = jdbc.sql("SELECT id FROM ast_test WHERE isolate_id = :isolate")
                    .param("isolate", support.preWrittenIsolate())
                    .query(UUID.class)
                    .single();
            assertThat(lettersBefore).hasSize(LETTERS);
            assertThat(count(jdbc, "SELECT count(*) FROM ast_result")).isEqualTo(PRE_WRITTEN_LETTERS);
            assertThat(count(jdbc, "SELECT count(*) FROM ast_test")).isEqualTo(1);

            support.migrateTo(COPY);

            // The copy: the same letters, ids and flags.
            assertThat(support.newLetters())
                    .as("ast_result equals the old table")
                    .isEqualTo(lettersBefore);
            assertThat(count(jdbc, """
                            SELECT count(*) FROM ast_result
                             WHERE outcome = 'TESTED' AND method = 'NOT_RECORDED' AND reported = 'REPORTED'
                               AND mic_sign IS NULL AND mic_value IS NULL AND mic_unit IS NULL AND zone_mm IS NULL
                            """)).isEqualTo(LETTERS);

            // One letters test per isolate with letters, none for the others.
            List<UUID> tested = jdbc.sql("""
                            SELECT isolate_id FROM ast_test
                             WHERE source = 'FORM_LETTERS' AND card_code IS NULL
                             ORDER BY isolate_id
                            """).query(UUID.class).list();
            assertThat(tested)
                    .hasSize(ISOLATES_WITH_LETTERS)
                    .doesNotHaveDuplicates()
                    .containsExactlyInAnyOrderElementsOf(support.isolatesWithLetters())
                    .doesNotContainAnyElementsOf(support.isolatesWithoutLetters());
            assertThat(count(jdbc, "SELECT count(*) FROM ast_test")).isEqualTo(ISOLATES_WITH_LETTERS);

            // The pre-written isolate is not copied twice.
            assertThat(jdbc.sql("SELECT id FROM ast_test WHERE isolate_id = :isolate")
                            .param("isolate", support.preWrittenIsolate())
                            .query(UUID.class)
                            .list())
                    .containsExactly(preWrittenTest);
            assertThat(jdbc.sql("SELECT count(*) FROM ast_result WHERE ast_test_id = :test")
                            .param("test", preWrittenTest)
                            .query(Long.class)
                            .single())
                    .isEqualTo(PRE_WRITTEN_LETTERS);

            // The new tests: UUIDv7 ids at the result's entry time; recorded_at, recorded_by and the flag from the
            // result and the isolate.
            List<Map<String, Object>> created =
                    jdbc.sql("""
                            SELECT t.id, r.entered_at = t.recorded_at AS same_time,
                                   r.entered_by = t.recorded_by AS same_user,
                                   i.is_synthetic = t.is_synthetic AS same_flag,
                                   floor(extract(epoch FROM r.entered_at) * 1000)::bigint AS entered_ms
                              FROM ast_test t
                              JOIN result_isolate i ON i.id = t.isolate_id
                              JOIN result r ON r.id = i.result_id
                             WHERE t.id <> :preWritten
                            """).param("preWritten", preWrittenTest).query().listOfRows();
            assertThat(created).hasSize(ISOLATES_WITH_LETTERS - 1);
            for (Map<String, Object> test : created) {
                UUID id = (UUID) test.get("id");
                assertThat(id.version()).as("a UUIDv7").isEqualTo(7);
                assertThat(id.variant()).as("the IETF variant").isEqualTo(2);
                assertThat(id.getMostSignificantBits() >>> 16)
                        .as("the id's time is the result's entered_at, to the millisecond")
                        .isEqualTo(((Number) test.get("entered_ms")).longValue());
                assertThat(test.get("same_time")).isEqualTo(true);
                assertThat(test.get("same_user")).isEqualTo(true);
                assertThat(test.get("same_flag")).isEqualTo(true);
            }
            assertThat(count(jdbc, "SELECT count(*) FROM ast_test WHERE NOT is_synthetic"))
                    .as("case 7's isolate is the one non-synthetic test")
                    .isEqualTo(1);

            // The settings: A1's row for culture v3, a NOT_STATED form statement for version 2, nothing else added.
            assertThat(jdbc.sql("""
                            SELECT DISTINCT interpretation_setting_id FROM ast_test WHERE isolate_id <> :notStated
                            """)
                            .param("notStated", support.notStatedIsolate())
                            .query(UUID.class)
                            .list())
                    .containsExactly(MICRO_SETTING);
            Map<String, Object> notStated = jdbc.sql("""
                            SELECT s.id, s.department_id, s.standard, s.guideline_text, s.parameter_set_name,
                                   s.parameter_set_modified_on, s.software_version, s.origin
                              FROM ast_test t JOIN interpretation_setting s ON s.id = t.interpretation_setting_id
                             WHERE t.isolate_id = :isolate
                            """)
                    .param("isolate", support.notStatedIsolate())
                    .query()
                    .singleRow();
            assertThat(notStated.get("department_id")).isEqualTo(MICRO);
            assertThat(notStated.get("standard")).isEqualTo("NOT_STATED");
            assertThat(notStated.get("origin")).isEqualTo("FORM_STATEMENT");
            assertThat(notStated.get("guideline_text")).isNull();
            assertThat(notStated.get("parameter_set_name")).isNull();
            assertThat(notStated.get("parameter_set_modified_on")).isNull();
            assertThat(notStated.get("software_version")).isNull();
            List<String> settingsAfter = rows(jdbc, "SELECT id::text FROM interpretation_setting ORDER BY id");
            assertThat(settingsAfter).hasSize(settingsBefore.size() + 1).containsAll(settingsBefore);
            assertThat(((UUID) notStated.get("id")).version()).isEqualTo(7);

            // Nothing old changed; nothing temporary left.
            assertThat(support.oldLetters()).as("the old letters are unchanged").isEqualTo(lettersBefore);
            assertThat(rows(jdbc, """
                            SELECT id || '|' || result_id || '|' || department_id || '|' || position || '|'
                                   || organism_code || '|' || screen_complete || '|' || phenotypes::text || '|'
                                   || is_synthetic
                              FROM result_isolate ORDER BY id
                            """)).as("the isolates are unchanged").isEqualTo(isolatesBefore);
            assertThat(rows(jdbc, """
                            SELECT id || '|' || interpretation || '|' || attributes::text || '|' || entered_by || '|'
                                   || entered_at || '|' || is_synthetic
                              FROM result ORDER BY id
                            """)).as("the results are unchanged").isEqualTo(resultsBefore);
            assertThat(jdbc.sql("SELECT to_regprocedure('uuid_v7_at(timestamptz)') IS NULL")
                            .query(Boolean.class)
                            .single())
                    .as("the temporary function is dropped")
                    .isTrue();
            assertThat(lettersThatStopTheCopy(jdbc))
                    .as("after a successful copy the runbook's query lists nothing")
                    .isEmpty();
        }
    }

    /**
     * The failure (Erratum 1 to 5f, Y24): on a container of its own, an earlier state that holds letters A3 cannot copy,
     * one for each of the three cases A3's header names:
     *
     * <ol>
     *   <li>an {@code ast_result} row already holds the letter's id but differs from it (another category);
     *   <li>the isolate's letters test already holds a different row (another id) for the letter's antibiotic;
     *   <li>the isolate's letters test exists, holding the letter's equal copy, with a flag other than its isolate's;
     *   <li>(the first case again, by a zone value only) a row under the letter's id, in its isolate's letters test of
     *       the right flag, equal to it but for a zone value, which a letter never carries;
     *   <li>(the first two at once) the letter's id taken by a result of another source's test, and another row for its
     *       antibiotic in the letters test.
     * </ol>
     *
     * The third isolate holds a second letter with no copy at all, stopped by its test's flag alone. Migrating to A3's
     * version is refused with the count only (6 letters); Flyway's history table holds no successful row of
     * A3; nothing is copied ({@code ast_test} and {@code ast_result} hold exactly the rows of before the attempt); and
     * nothing is left behind (no new setting, the temporary function absent, the history stopped right below A3). The
     * eleven cases of the earlier state, all copyable, are there too, so the refusal is A3's whole change, not a part of
     * it.
     * Last, the runbook's read-only query ({@link #DIAGNOSTIC_QUERY}) lists exactly the three letters, each with the row
     * in its way and its isolate's letters test, and none of the eleven cases' (register item 188 (f)).
     */
    @Test
    void lettersThatCannotBeCopiedStopTheMigrationAndNothingOfItRemains() {
        try (LetterMoveMigrationSupport support = LetterMoveMigrationSupport.beforeTheCopy()) {
            JdbcClient jdbc = support.jdbc();
            // 1. The letter's id is already taken in ast_result by a row that differs from it (R, not S).
            UUID first = uncopyableIsolate(support);
            UUID firstLetter = support.database().letter(first, "CIP", "S", true);
            UUID firstTest = lettersTest(jdbc, first, true);
            newResult(jdbc, firstLetter, firstTest, "CIP", "R", true);
            // 2. The letters test already holds another row (another id) for the letter's antibiotic.
            UUID second = uncopyableIsolate(support);
            UUID secondLetter = support.database().letter(second, "GEN", "S", true);
            UUID secondTest = lettersTest(jdbc, second, true);
            UUID secondInTheWay = UUID.randomUUID();
            newResult(jdbc, secondInTheWay, secondTest, "GEN", "S", true);
            // 3. The letters test holds the letter's equal copy, but its flag is not its (synthetic) isolate's.
            UUID third = uncopyableIsolate(support);
            UUID thirdLetter = support.database().letter(third, "AMK", "S", true);
            UUID thirdTest = lettersTest(jdbc, third, false);
            newResult(jdbc, thirdLetter, thirdTest, "AMK", "S", true);
            // 3, on its own: a second letter of the same isolate, with no copy yet. Only the test's flag stops it (the
            // first is listed by the equal-copy condition too, which compares the flag as well).
            UUID thirdSecondLetter = support.database().letter(third, "GEN", "S", true);
            // 4. A row under the letter's id, in its isolate's letters test of the right flag, that differs from it
            // only
            // by a zone value (a letter never carries one; code review of unit M7-U2a, round 1, suggestion 3).
            UUID fourth = uncopyableIsolate(support);
            UUID fourthLetter = support.database().letter(fourth, "CIP", "S", true);
            UUID fourthTest = lettersTest(jdbc, fourth, true);
            newResult(jdbc, fourthLetter, fourthTest, "CIP", "S", true, 20);
            // 5. A letter with two rows in its way: its id taken by a result of another source's test of the isolate,
            // and another row for its antibiotic in the letters test. One letter in A3's count, two rows in the query.
            UUID fifth = uncopyableIsolate(support);
            UUID fifthLetter = support.database().letter(fifth, "SXT", "S", true);
            UUID fifthTest = lettersTest(jdbc, fifth, true);
            newResult(jdbc, fifthLetter, test(jdbc, fifth, "DISALAB", true), "SXT", "S", true);
            UUID fifthInTheWay = UUID.randomUUID();
            newResult(jdbc, fifthInTheWay, fifthTest, "SXT", "S", true);

            List<String> testsBefore = rows(jdbc, "SELECT id::text FROM ast_test ORDER BY id");
            List<String> resultsBefore = rows(jdbc, """
                    SELECT id || '|' || ast_test_id || '|' || antibiotic_code || '|' || category || '|' || is_synthetic
                      FROM ast_result ORDER BY id
                    """);
            List<String> settingsBefore = rows(jdbc, "SELECT id::text FROM interpretation_setting ORDER BY id");
            assertThat(testsBefore).as("the pre-written test and these six").hasSize(7);

            assertThatThrownBy(() -> support.migrateTo(COPY))
                    .isInstanceOf(FlywayException.class)
                    .hasMessageContaining(": 6 susceptibility letters could not be copied");

            assertThat(jdbc.sql("""
                                    SELECT count(*) FROM flyway_schema_history
                                     WHERE version = :version AND success
                                    """)
                            .param("version", MigrationVersions.of(COPY))
                            .query(Long.class)
                            .single())
                    .as("no successful row of A3 in the history")
                    .isZero();
            // Migrations of other stages may stand between A2 and A3 (stage 6's R8 does since the design branch's merge
            // of 26 Dec 2026): they run and stay; A3 is refused, so the history stops right below it.
            assertThat(jdbc.sql("SELECT max(version::bigint) FROM flyway_schema_history WHERE success")
                            .query(Long.class)
                            .single())
                    .as("stopped at the migration right below A3")
                    .isEqualTo(Long.parseLong(MigrationVersions.of(COPY)) - 1);
            assertThat(rows(jdbc, "SELECT id::text FROM ast_test ORDER BY id"))
                    .as("nothing copied: the tests of before")
                    .isEqualTo(testsBefore);
            assertThat(rows(jdbc, """
                            SELECT id || '|' || ast_test_id || '|' || antibiotic_code || '|' || category || '|'
                                   || is_synthetic
                              FROM ast_result ORDER BY id
                            """))
                    .as("nothing copied: the results of before")
                    .isEqualTo(resultsBefore);
            assertThat(rows(jdbc, "SELECT id::text FROM interpretation_setting ORDER BY id"))
                    .as("no new setting")
                    .isEqualTo(settingsBefore);
            assertThat(jdbc.sql("SELECT to_regprocedure('uuid_v7_at(timestamptz)') IS NULL")
                            .query(Boolean.class)
                            .single())
                    .as("the temporary function is not left behind")
                    .isTrue();

            // The runbook's read-only query (Y24; register item 188 (f)) lists exactly the letters that stopped the
            // copy, each with the row in its way and its isolate's letters test, and none of the eleven cases'.
            assertThat(lettersThatStopTheCopy(jdbc))
                    .as("the diagnostic query on the refused state")
                    .containsExactlyInAnyOrder(
                            firstLetter + "|" + first + "|" + MICRO + "|" + firstLetter + "|" + firstTest,
                            secondLetter + "|" + second + "|" + MICRO + "|" + secondInTheWay + "|" + secondTest,
                            thirdLetter + "|" + third + "|" + MICRO + "|" + thirdLetter + "|" + thirdTest,
                            thirdSecondLetter + "|" + third + "|" + MICRO + "|null|" + thirdTest,
                            fourthLetter + "|" + fourth + "|" + MICRO + "|" + fourthLetter + "|" + fourthTest,
                            fifthLetter + "|" + fifth + "|" + MICRO + "|" + fifthLetter + "|" + fifthTest,
                            fifthLetter + "|" + fifth + "|" + MICRO + "|" + fifthInTheWay + "|" + fifthTest);
            assertThat(jdbc.sql("SELECT count(DISTINCT q.letter_id) FROM (" + DIAGNOSTIC_QUERY + ") q")
                            .query(Long.class)
                            .single())
                    .as("the letters listed, each once, are the letters A3 counted (6), though the rows are 7")
                    .isEqualTo(6);
        }
    }

    /**
     * A3's lock (code review of unit M7-U2a, round 1, suggestion 4): another session holds an uncommitted letter insert
     * (the old table only, as before step M7.3, for an isolate of the earlier state that has no letters); migrating to
     * A3's version then waits on {@code LOCK TABLE result_isolate_susceptibility} while that write is open, rather than
     * copying around it. Once the other session commits, the migration goes on, and the letter is copied with every
     * other: {@code ast_result} equals the old table, that letter included.
     *
     * <p>No timing is asserted: the case waits (up to a deadline) for {@code pg_locks} to show a SHARE lock on the old
     * letters table requested and not granted, which only A3's {@code LOCK TABLE} asks for. Without that statement no
     * statement of A3 waits on the insert (they read the old table and insert into others), so A3 ends without waiting
     * and the case fails at once.
     */
    @Test
    void aLetterWriteInProgressMakesTheCopyWaitAndTheLetterIsCopied() throws Exception {
        try (LetterMoveMigrationSupport support = LetterMoveMigrationSupport.beforeTheCopy()) {
            JdbcClient jdbc = support.jdbc();
            UUID isolate = support.isolatesWithoutLetters().iterator().next();
            UUID letter = UuidV7.next();
            ExecutorService pool = Executors.newSingleThreadExecutor();
            try (Connection writer = DriverManager.getConnection(
                    support.database().jdbcUrl(),
                    support.database().username(),
                    support.database().password())) {
                writer.setAutoCommit(false);
                try (PreparedStatement insert = writer.prepareStatement("""
                        INSERT INTO result_isolate_susceptibility (id, isolate_id, department_id, antibiotic_code,
                                                                   interpretation, is_synthetic)
                        VALUES (?, ?, ?, 'CIP', 'S', true)
                        """)) {
                    insert.setObject(1, letter);
                    insert.setObject(2, isolate);
                    insert.setObject(3, MICRO);
                    insert.executeUpdate();
                }
                Future<?> migration = pool.submit(() -> support.migrateTo(COPY));
                awaitTheCopyWaitingOnTheLetterTable(jdbc, migration);
                assertThat(migration)
                        .as("the copy waits while the letter write is open")
                        .isNotDone();
                writer.commit();
                migration.get(60, TimeUnit.SECONDS);
            } finally {
                pool.shutdownNow();
            }

            assertThat(support.oldLetters()).hasSize(LETTERS + 1);
            assertThat(support.newLetters())
                    .as("the letter written while A3 waited is copied with the others")
                    .isEqualTo(support.oldLetters())
                    .anyMatch(row -> row.startsWith(letter + "|" + isolate + "|"));
        }
    }

    /**
     * Waits until a SHARE lock on the old letters table is requested and not granted, A3's {@code LOCK TABLE} (or
     * fails at a deadline of 30 seconds, or as soon as the migration has ended without waiting).
     */
    private static void awaitTheCopyWaitingOnTheLetterTable(JdbcClient jdbc, Future<?> migration) throws Exception {
        Instant deadline = Instant.now().plusSeconds(30);
        while (Instant.now().isBefore(deadline)) {
            // The lock table, not the statement's text: pg_stat_activity keeps only the first kilobyte of a statement,
            // and Flyway sends A3's first statement with the migration's header comment before it.
            long waiting = jdbc.sql("""
                            SELECT count(*) FROM pg_locks
                             WHERE locktype = 'relation' AND NOT granted AND mode = 'ShareLock'
                               AND relation = 'result_isolate_susceptibility'::regclass
                            """).query(Long.class).single();
            if (waiting > 0) {
                return;
            }
            if (migration.isDone()) {
                migration.get();
                throw new AssertionError("the copy ended without waiting on the open letter write");
            }
            Thread.sleep(20);
        }
        throw new AssertionError("the copy never waited on the open letter write");
    }

    /** {@link #DIAGNOSTIC_QUERY}'s rows, each as its five ids joined by {@code |} ({@code null} for none). */
    static List<String> lettersThatStopTheCopy(JdbcClient jdbc) {
        return jdbc.sql(DIAGNOSTIC_QUERY)
                .query((row, n) -> row.getString("letter_id") + "|" + row.getString("isolate_id") + "|"
                        + row.getString("department_id") + "|" + row.getString("conflicting_ast_result_id") + "|"
                        + row.getString("conflicting_ast_test_id"))
                .list();
    }

    /** A synthetic Microbiology culture with one isolate, for the failure case; returns the isolate. */
    private static UUID uncopyableIsolate(LetterMoveMigrationSupport support) {
        UUID culture =
                support.database().culture(support.database().patient(true), 3, "ORGANISM_ISOLATED", "URINE", true);
        return support.database().isolateOf(culture, 1, "ESCHERICHIA_COLI", true);
    }

    /** The isolate's letters test, written by SQL before A3, with the given flag; returns its id. */
    private static UUID lettersTest(JdbcClient jdbc, UUID isolate, boolean synthetic) {
        return test(jdbc, isolate, "FORM_LETTERS", synthetic);
    }

    /** A test of the isolate from {@code source}, without a card, written by SQL before A3; returns its id. */
    private static UUID test(JdbcClient jdbc, UUID isolate, String source, boolean synthetic) {
        UUID test = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO ast_test (id, department_id, isolate_id, source, card_code,
                                              interpretation_setting_id, recorded_at, recorded_by, is_synthetic)
                        SELECT :test, i.department_id, i.id, :source, NULL, :setting, r.entered_at,
                               r.entered_by, :synthetic
                          FROM result_isolate i JOIN result r ON r.id = i.result_id
                         WHERE i.id = :isolate
                        """)
                .param("test", test)
                .param("source", source)
                .param("setting", MICRO_SETTING)
                .param("synthetic", synthetic)
                .param("isolate", isolate)
                .update();
        return test;
    }

    /** A tested, reported letters result of {@code test}, with no MIC and no zone, written by SQL before A3. */
    private static void newResult(
            JdbcClient jdbc, UUID id, UUID test, String antibiotic, String category, boolean synthetic) {
        newResult(jdbc, id, test, antibiotic, category, synthetic, null);
    }

    /** As {@link #newResult(JdbcClient, UUID, UUID, String, String, boolean)}, with {@code zone} (null for none). */
    private static void newResult(
            JdbcClient jdbc, UUID id, UUID test, String antibiotic, String category, boolean synthetic, Integer zone) {
        jdbc.sql("""
                        INSERT INTO ast_result (id, ast_test_id, department_id, antibiotic_code, outcome, category,
                                                zone_mm, method, reported, is_synthetic)
                        VALUES (:id, :test, :micro, :antibiotic, 'TESTED', :category, CAST(:zone AS integer),
                                'NOT_RECORDED', 'REPORTED', :synthetic)
                        """)
                .param("id", id)
                .param("test", test)
                .param("micro", MICRO)
                .param("antibiotic", antibiotic)
                .param("category", category)
                .param("zone", zone)
                .param("synthetic", synthetic)
                .update();
    }

    private static List<String> rows(JdbcClient jdbc, String sql) {
        return jdbc.sql(sql).query(String.class).list();
    }

    private static long count(JdbcClient jdbc, String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }
}
