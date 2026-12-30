package gy.gov.moh.nphrl.labplatform.testsupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@link LetterRows} (main-application plan, stage 7, step M7.3) on a container of its own
 * ({@link MigrationStateFixture}, migrated to the head and given the shipped antibiotics, organisms and culture
 * versions by SQL, as its superuser): a letter goes to both tables in one statement with the same id and the flags it
 * was given; a second letter of the isolate reuses its letters test; a write the old table refuses leaves no new row
 * (not even the setting it would have created); {@link LetterRows#copyToNew} copies only what has no copy yet; and
 * {@link LetterRows#deleteForIsolates} empties all three; and (step M7.6a)
 * {@link LetterRows#deleteSyntheticOfDepartment} deletes one department's synthetic rows of the new tables only. The
 * container goes with the class. All data is synthetic.
 */
class LetterRowsTest {

    private static final UUID MICRO = SeededDepartments.MICRO_ID;
    private static final UUID SEROLOGY = SeededDepartments.SEROLOGY_ID;
    private static final UUID HAEM_CHEM = SeededDepartments.HAEM_CHEM_ID;

    private static final AtomicInteger NEXT = new AtomicInteger();

    private static MigrationStateFixture database;
    private static JdbcClient jdbc;
    private static SqlFixtures fixtures;
    private static UUID user;
    /** Per department other than Microbiology: its test of this class and that test's form version. */
    private static final Map<UUID, UUID[]> TESTS = new HashMap<>();

    @BeforeAll
    static void fixtures() {
        database = MigrationStateFixture.migratedToLatest();
        jdbc = database.jdbc();
        fixtures = new SqlFixtures(jdbc);
        // The first isolate writes the reference rows (antibiotics, organisms, the culture test and its versions).
        database.isolate(3, "KLEBSIELLA_PNEUMONIAE");
        user = fixtures.user("serology.entry");
    }

    @AfterAll
    static void closeTheContainer() {
        if (database != null) {
            database.close();
        }
    }

    @Test
    void aLetterGoesToBothTablesWithTheSameIdAndTheFlagsAsGiven() {
        UUID isolate = isolate(MICRO, true);

        UUID synthetic = LetterRows.insert(jdbc, isolate, MICRO, "CIP", "S", true);
        UUID real = LetterRows.insert(jdbc, isolate, MICRO, "IPM", "R", false);

        assertThat(oldRows(isolate)).containsExactlyInAnyOrder(synthetic + "|CIP|S|true", real + "|IPM|R|false");
        assertThat(newRows(isolate))
                .as("the same ids, letters and flags, TESTED, NOT_RECORDED, REPORTED")
                .containsExactlyInAnyOrder(
                        synthetic + "|CIP|S|true|TESTED|NOT_RECORDED|REPORTED",
                        real + "|IPM|R|false|TESTED|NOT_RECORDED|REPORTED");
        assertThat(tests(isolate))
                .as("one letters test for the isolate, no card, the CLSI form statement, the isolate's flag, the"
                        + " culture's entry")
                .containsExactly("FORM_LETTERS|null|CLSI|" + LetterRows.FORM_STATEMENT + "|FORM_STATEMENT|true|true");
    }

    @Test
    void aTestTakesTheIsolatesFlagAndAResultTheLettersFlag() {
        UUID isolate = isolate(MICRO, false);

        UUID letter = LetterRows.insert(jdbc, isolate, MICRO, "CIP", "I", true);

        assertThat(newRows(isolate)).containsExactly(letter + "|CIP|I|true|TESTED|NOT_RECORDED|REPORTED");
        assertThat(tests(isolate))
                .containsExactly("FORM_LETTERS|null|CLSI|" + LetterRows.FORM_STATEMENT + "|FORM_STATEMENT|false|true");
    }

    @Test
    void aWriteTheOldTableRefusesLeavesNoNewRowAndNoSetting() {
        UUID isolate = isolate(SEROLOGY, true);
        long serologySettings = serologySettings();

        assertThatThrownBy(() -> LetterRows.insert(jdbc, isolate, SEROLOGY, "CIP", "X", true))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("result_isolate_susceptibility_interpretation_check");
        assertThatThrownBy(() -> LetterRows.insert(jdbc, isolate, SEROLOGY, "NOT_AN_ANTIBIOTIC", "S", true))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("result_isolate_susceptibility_antibiotic_fk");
        assertThatThrownBy(() -> LetterRows.insert(jdbc, isolate, MICRO, "CIP", "S", true))
                .as("another department's isolate")
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("result_isolate_susceptibility_isolate_fk");

        assertThat(oldRows(isolate)).isEmpty();
        assertThat(newRows(isolate)).isEmpty();
        assertThat(tests(isolate)).isEmpty();
        assertThat(serologySettings())
                .as("no setting kept from the refused writes")
                .isEqualTo(serologySettings);

        // Not vacuous: the same isolate takes a valid letter, and Serology's setting is created with it.
        LetterRows.insert(jdbc, isolate, SEROLOGY, "CIP", "S", true);
        assertThat(newRows(isolate)).hasSize(1);
        assertThat(serologySettings()).isEqualTo(Math.max(serologySettings, 1));
        LetterRows.insert(jdbc, isolate, SEROLOGY, "IPM", "S", true);
        assertThatThrownBy(() -> LetterRows.insert(jdbc, isolate, SEROLOGY, "CIP", "R", true))
                .as("a second letter for one antibiotic")
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("result_isolate_susceptibility_isolate_antibiotic_key");
        assertThat(newRows(isolate)).hasSize(2);
        assertThat(tests(isolate)).hasSize(1);
    }

    @Test
    void copyToNewCopiesOnlyWhatHasNoCopyYet() {
        UUID isolate = isolate(MICRO, true);
        UUID kept = LetterRows.insert(jdbc, isolate, MICRO, "CIP", "S", true);
        UUID oldOnly = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO result_isolate_susceptibility (id, isolate_id, department_id, antibiotic_code,
                                                                   interpretation, is_synthetic)
                        VALUES (:id, :isolate, :micro, 'GEN', 'R', false)
                        """)
                .param("id", oldOnly)
                .param("isolate", isolate)
                .param("micro", MICRO)
                .update();

        assertThat(LetterRows.copyToNew(jdbc, isolate)).isEqualTo(1);
        assertThat(LetterRows.copyToNew(jdbc, isolate))
                .as("a second copy writes nothing")
                .isZero();

        assertThat(newRows(isolate))
                .containsExactlyInAnyOrder(
                        kept + "|CIP|S|true|TESTED|NOT_RECORDED|REPORTED",
                        oldOnly + "|GEN|R|false|TESTED|NOT_RECORDED|REPORTED");
        assertThat(tests(isolate)).hasSize(1);
    }

    @Test
    void copyToNewWritesTheTestForAnIsolateWhoseLettersWereAllWrittenToTheOldTableOnly() {
        UUID isolate = isolate(MICRO, true);
        UUID oldOnly = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO result_isolate_susceptibility (id, isolate_id, department_id, antibiotic_code,
                                                                   interpretation, is_synthetic)
                        VALUES (:id, :isolate, :micro, 'CIP', 'S', true)
                        """)
                .param("id", oldOnly)
                .param("isolate", isolate)
                .param("micro", MICRO)
                .update();
        assertThat(tests(isolate)).isEmpty();

        assertThat(LetterRows.copyToNew(jdbc, isolate)).isEqualTo(1);

        assertThat(newRows(isolate)).containsExactly(oldOnly + "|CIP|S|true|TESTED|NOT_RECORDED|REPORTED");
        assertThat(tests(isolate)).hasSize(1);
    }

    @Test
    void deleteForIsolatesEmptiesAllThree() {
        UUID isolate = isolate(MICRO, true);
        LetterRows.insert(jdbc, isolate, MICRO, "CIP", "S", true);
        LetterRows.insert(jdbc, isolate, MICRO, "IPM", "R", true);

        assertThat(LetterRows.deleteForIsolates(jdbc, List.of(isolate))).isEqualTo(2);

        assertThat(oldRows(isolate)).isEmpty();
        assertThat(newRows(isolate)).isEmpty();
        assertThat(tests(isolate)).isEmpty();
    }

    /**
     * Step M7.6a: {@link LetterRows#deleteSyntheticOfDepartment} deletes only that department's synthetic rows of the
     * two new tables, a test only once no result is left under it, and leaves the non-synthetic rows, the other
     * departments' rows and the old table as they are.
     */
    @Test
    void deleteSyntheticOfDepartmentDeletesOnlyThatDepartmentsSyntheticRowsAndLeavesNonSyntheticOnes() {
        UUID synthetic = isolate(MICRO, true);
        LetterRows.insert(jdbc, synthetic, MICRO, "CIP", "S", true);
        LetterRows.insert(jdbc, synthetic, MICRO, "IPM", "R", true);
        UUID realLetter = isolate(MICRO, true);
        UUID kept = LetterRows.insert(jdbc, realLetter, MICRO, "CIP", "R", false);
        UUID realIsolate = isolate(MICRO, false);
        LetterRows.insert(jdbc, realIsolate, MICRO, "GEN", "S", true);
        UUID serology = isolate(SEROLOGY, true);
        UUID otherDepartment = LetterRows.insert(jdbc, serology, SEROLOGY, "CIP", "S", true);
        UUID emptySerology = isolate(SEROLOGY, true);
        UUID removed = LetterRows.insert(jdbc, emptySerology, SEROLOGY, "CIP", "S", true);
        jdbc.sql("DELETE FROM ast_result WHERE id = :id").param("id", removed).update();
        assertThat(newRows(emptySerology)).isEmpty();
        assertThat(tests(emptySerology))
                .as("another department's synthetic test with no result")
                .hasSize(1);

        assertThat(LetterRows.deleteSyntheticOfDepartment(jdbc, MICRO))
                .as("at least this case's three synthetic Microbiology results")
                .isGreaterThanOrEqualTo(3);

        assertThat(newRows(synthetic)).isEmpty();
        assertThat(tests(synthetic)).as("a synthetic test with no result left").isEmpty();
        assertThat(newRows(realLetter))
                .as("a non-synthetic result stays")
                .containsExactly(kept + "|CIP|R|false|TESTED|NOT_RECORDED|REPORTED");
        assertThat(tests(realLetter)).as("and so does its synthetic test").hasSize(1);
        assertThat(newRows(realIsolate))
                .as("a synthetic result under a non-synthetic test")
                .isEmpty();
        assertThat(tests(realIsolate)).as("a non-synthetic test stays").hasSize(1);
        assertThat(newRows(serology))
                .as("another department's rows stay")
                .containsExactly(otherDepartment + "|CIP|S|true|TESTED|NOT_RECORDED|REPORTED");
        assertThat(tests(serology)).hasSize(1);
        // No result keeps this one, so only the department of the second DELETE does (Codex's review, 29 Dec 2026).
        assertThat(tests(emptySerology))
                .as("another department's test with no result stays")
                .hasSize(1);
        assertThat(oldRows(synthetic))
                .as("the old letters table is not touched")
                .hasSize(2);
        assertThat(oldRows(realIsolate)).hasSize(1);
    }

    // ---- a concurrent first use of a department's setting (code confirm, suggestion 2) ----

    /**
     * Another session inserts Haem/Chem's form-statement setting and holds its transaction open, so the letter's own
     * insert of that setting waits on the key. Once the other session commits, the letter's statement inserts nothing
     * and its snapshot (taken before that commit) sees no setting, so its test has none and the statement fails. On an
     * auto-commit connection {@link LetterRows} writes once more, and the second statement sees the committed setting.
     */
    @Test
    void onAnAutoCommitConnectionAWriteThatMissedAConcurrentSettingIsWrittenOnceMore() throws Exception {
        UUID isolate = isolate(HAEM_CHEM, true);
        thenCleanUpTheRace(isolate, HAEM_CHEM, () -> {
            UUID letter = whileAnotherSessionInsertsTheSetting(
                    HAEM_CHEM, () -> LetterRows.insert(jdbc, isolate, HAEM_CHEM, "CIP", "S", true));

            assertThat(newRows(isolate)).containsExactly(letter + "|CIP|S|true|TESTED|NOT_RECORDED|REPORTED");
            assertThat(tests(isolate)).hasSize(1);
            assertThat(settings(HAEM_CHEM))
                    .as("one setting, the other session's")
                    .isEqualTo(1);
        });
    }

    /**
     * The same race inside a caller's transaction: {@link LetterRows} does not write once more (the transaction is
     * already aborted, so a second statement would fail only with "current transaction is aborted" and hide the cause),
     * and the first failure, naming the setting column, reaches the caller; nothing of the write is kept.
     */
    @Test
    void insideACallersTransactionTheFirstFailureIsThrownAsItIs() throws Exception {
        UUID isolate = isolate(HAEM_CHEM, true);
        DriverManagerDataSource dataSource =
                new DriverManagerDataSource(database.jdbcUrl(), database.username(), database.password());
        JdbcClient inTransaction = JdbcClient.create(dataSource);
        TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        thenCleanUpTheRace(isolate, HAEM_CHEM, () -> {
            Throwable thrown = catchThrowable(() -> whileAnotherSessionInsertsTheSetting(
                    HAEM_CHEM,
                    () -> transaction.execute(
                            status -> LetterRows.insert(inTransaction, isolate, HAEM_CHEM, "CIP", "S", true))));

            assertThat(thrown).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(thrown.getMessage())
                    .contains("\"interpretation_setting_id\"")
                    .doesNotContain("current transaction is aborted");
            assertThat(oldRows(isolate)).as("nothing of the write is kept").isEmpty();
            assertThat(newRows(isolate)).isEmpty();
            assertThat(tests(isolate)).isEmpty();
            assertThat(settings(HAEM_CHEM))
                    .as("one setting, the other session's")
                    .isEqualTo(1);
        });
    }

    // ---- a concurrent first letter of one isolate (Codex's re-check of unit M7-U1) ----

    /**
     * Two sessions write the first letters of one isolate, different antibiotics, with the setting already there. The
     * first holds its transaction open with the isolate's letters test in it, so the second waits on that test's unique
     * key. Once the first commits, the second's statement inserts no test and does not see the first's: it fails whole,
     * and is written again on its auto-commit connection. Both letters end with their results, under one test.
     */
    @Test
    void twoFirstLettersOfOneIsolateAtOnceBothGetTheirResults() throws Exception {
        UUID isolate = isolate(MICRO, true);
        UUID[] first = new UUID[1];

        UUID second = whileAnotherSessionHoldsAnOpenWrite(
                other -> first[0] = LetterRows.insert(other, isolate, MICRO, "CIP", "S", true),
                () -> LetterRows.insert(jdbc, isolate, MICRO, "GEN", "R", true));

        assertThat(oldRows(isolate)).containsExactlyInAnyOrder(first[0] + "|CIP|S|true", second + "|GEN|R|true");
        assertThat(newRows(isolate))
                .containsExactlyInAnyOrder(
                        first[0] + "|CIP|S|true|TESTED|NOT_RECORDED|REPORTED",
                        second + "|GEN|R|true|TESTED|NOT_RECORDED|REPORTED");
        assertThat(tests(isolate)).hasSize(1);
    }

    /**
     * The same race with the second write inside a caller's transaction: it cannot be written again there, so it fails
     * loudly, naming the missing test's column, and nothing of it is kept; the first letter is whole.
     */
    @Test
    void insideACallersTransactionALetterWhoseTestIsNotVisibleIsRefusedWhole() {
        UUID isolate = isolate(MICRO, true);
        UUID[] first = new UUID[1];
        DriverManagerDataSource dataSource =
                new DriverManagerDataSource(database.jdbcUrl(), database.username(), database.password());
        JdbcClient inTransaction = JdbcClient.create(dataSource);
        TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));

        Throwable thrown = catchThrowable(() -> whileAnotherSessionHoldsAnOpenWrite(
                other -> first[0] = LetterRows.insert(other, isolate, MICRO, "CIP", "S", true),
                () -> transaction.execute(
                        status -> LetterRows.insert(inTransaction, isolate, MICRO, "GEN", "R", true))));

        assertThat(thrown).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(thrown.getMessage()).contains("\"ast_test_id\"").doesNotContain("current transaction is aborted");
        assertThat(oldRows(isolate)).containsExactly(first[0] + "|CIP|S|true");
        assertThat(newRows(isolate)).containsExactly(first[0] + "|CIP|S|true|TESTED|NOT_RECORDED|REPORTED");
    }

    /** {@link #whileAnotherSessionHoldsAnOpenWrite} with an insert of the department's form-statement setting. */
    private static UUID whileAnotherSessionInsertsTheSetting(UUID department, Callable<UUID> write) throws Exception {
        return whileAnotherSessionHoldsAnOpenWrite(
                other -> other.sql("""
                                INSERT INTO interpretation_setting (id, department_id, standard, guideline_text, origin,
                                                                    created_at)
                                VALUES (:id, :department, 'CLSI', :statement, 'FORM_STATEMENT', now())
                                """)
                        .param("id", UUID.randomUUID())
                        .param("department", department)
                        .param("statement", LetterRows.FORM_STATEMENT)
                        .update(),
                write);
    }

    /**
     * Runs {@code write} on a thread of its own while another session holds what {@code open} wrote in an uncommitted
     * transaction; commits that session once the write waits on a lock; returns the write's result or throws what it
     * threw.
     */
    private static UUID whileAnotherSessionHoldsAnOpenWrite(Consumer<JdbcClient> open, Callable<UUID> write)
            throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection other =
                DriverManager.getConnection(database.jdbcUrl(), database.username(), database.password())) {
            other.setAutoCommit(false);
            open.accept(JdbcClient.create(new SingleConnectionDataSource(other, true)));
            Future<UUID> pending = pool.submit(write);
            awaitAWriteWaitingOnALock();
            other.commit();
            try {
                return pending.get(60, TimeUnit.SECONDS);
            } catch (ExecutionException failed) {
                if (failed.getCause() instanceof Exception cause) {
                    throw cause;
                }
                throw failed;
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private static void awaitAWriteWaitingOnALock() throws InterruptedException {
        Instant deadline = Instant.now().plusSeconds(30);
        while (Instant.now().isBefore(deadline)) {
            long waiting = jdbc.sql("""
                            SELECT count(*) FROM pg_stat_activity
                             WHERE wait_event_type = 'Lock' AND query ILIKE '%interpretation_setting%'
                            """).query(Long.class).single();
            if (waiting > 0) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("the letter's write never waited on the setting's key");
    }

    private static long settings(UUID department) {
        return jdbc.sql("SELECT count(*) FROM interpretation_setting WHERE department_id = :department")
                .param("department", department)
                .query(Long.class)
                .single();
    }

    /** The body of a race case. */
    @FunctionalInterface
    private interface RaceCase {
        void run() throws Exception;
    }

    /**
     * Runs a race case and then its clean-up, whether the case passed or failed (register item 188 (g)), so a failed
     * first case leaves no setting behind for the second to meet as a key error. A failure of the case is always the one
     * reported: an error of the clean-up after it is attached to it as suppressed. After a case that passed, an error of
     * the clean-up fails the case.
     */
    private static void thenCleanUpTheRace(UUID isolate, UUID department, RaceCase race) throws Exception {
        try {
            race.run();
        } catch (Throwable failure) {
            try {
                cleanUpTheRace(isolate, department);
            } catch (RuntimeException cleanUp) {
                failure.addSuppressed(cleanUp);
            }
            throw failure;
        }
        cleanUpTheRace(isolate, department);
    }

    /** Deletes the isolate's rows of all three tables, then the department's settings (no test refers to them now). */
    private static void cleanUpTheRace(UUID isolate, UUID department) {
        LetterRows.deleteForIsolates(jdbc, List.of(isolate));
        jdbc.sql("DELETE FROM interpretation_setting WHERE department_id = :department")
                .param("department", department)
                .update();
    }

    // ---- helpers ----

    /**
     * One isolate of a culture result of its own, with the isolate's flag: Microbiology's through the fixture (culture
     * v3), Serology's under a test of its own (an isolate a test means to be refused, or a department without a setting).
     */
    private static UUID isolate(UUID department, boolean synthetic) {
        UUID isolate;
        if (department.equals(MICRO)) {
            isolate = database.isolate(3, "ESCHERICHIA_COLI");
        } else {
            int n = NEXT.incrementAndGet();
            Instant received = Instant.parse("2026-11-16T13:30:00Z").plusSeconds(60L * n);
            UUID patient = fixtures.patient("P-SERV" + "23456789".charAt(n % 8) + "Z");
            UUID sample = fixtures.sample(department, patient, "NPHRL-261116-%04d".formatted(8000 + n), received);
            UUID[] testAndForm = TESTS.computeIfAbsent(department, d -> {
                UUID test = fixtures.qualitativeTest(d, "letters_test");
                return new UUID[] {test, fixtures.formSchema(d, test, 1)};
            });
            UUID result =
                    fixtures.qualitativeResult(department, sample, testAndForm[0], testAndForm[1], received, user);
            isolate = fixtures.resultIsolate(department, result, 1);
        }
        jdbc.sql("UPDATE result_isolate SET is_synthetic = :synthetic WHERE id = :id")
                .param("synthetic", synthetic)
                .param("id", isolate)
                .update();
        return isolate;
    }

    private static List<String> oldRows(UUID isolate) {
        return jdbc.sql("""
                        SELECT id || '|' || antibiotic_code || '|' || interpretation || '|' || is_synthetic
                          FROM result_isolate_susceptibility WHERE isolate_id = :isolate
                        """).param("isolate", isolate).query(String.class).list();
    }

    private static List<String> newRows(UUID isolate) {
        return jdbc.sql("""
                        SELECT r.id || '|' || r.antibiotic_code || '|' || r.category || '|' || r.is_synthetic || '|'
                               || r.outcome || '|' || r.method || '|' || r.reported
                          FROM ast_result r JOIN ast_test t ON t.id = r.ast_test_id
                         WHERE t.isolate_id = :isolate AND r.department_id = t.department_id
                        """).param("isolate", isolate).query(String.class).list();
    }

    /** The isolate's tests: source, card, the setting's standard, text and origin, flag, entry equal to the result's. */
    private static List<String> tests(UUID isolate) {
        return jdbc.sql("""
                        SELECT t.source || '|' || coalesce(t.card_code, 'null') || '|' || s.standard || '|'
                               || s.guideline_text || '|' || s.origin || '|' || t.is_synthetic || '|'
                               || (t.recorded_at = r.entered_at AND t.recorded_by = r.entered_by)
                          FROM ast_test t
                          JOIN interpretation_setting s ON s.id = t.interpretation_setting_id
                          JOIN result_isolate i ON i.id = t.isolate_id
                          JOIN result r ON r.id = i.result_id
                         WHERE t.isolate_id = :isolate
                        """).param("isolate", isolate).query(String.class).list();
    }

    private static long serologySettings() {
        return jdbc.sql("SELECT count(*) FROM interpretation_setting WHERE department_id = :serology")
                .param("serology", SEROLOGY)
                .query(Long.class)
                .single();
    }
}
