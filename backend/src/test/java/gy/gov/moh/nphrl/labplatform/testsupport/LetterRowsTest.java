package gy.gov.moh.nphrl.labplatform.testsupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * {@link LetterRows} (main-application plan, stage 7, step M7.3) on a container of its own
 * ({@link MigrationStateFixture}, migrated to the head and given the shipped antibiotics, organisms and culture
 * versions by SQL, as its superuser): a letter goes to both tables in one statement with the same id and the flags it
 * was given; a second letter of the isolate reuses its letters test; a write the old table refuses leaves no new row
 * (not even the setting it would have created); {@link LetterRows#copyToNew} copies only what has no copy yet; and
 * {@link LetterRows#deleteForIsolates} empties all three. The container goes with the class. All data is synthetic.
 */
class LetterRowsTest {

    private static final UUID MICRO = SeededDepartments.MICRO_ID;
    private static final UUID SEROLOGY = SeededDepartments.SEROLOGY_ID;

    private static final AtomicInteger NEXT = new AtomicInteger();

    private static MigrationStateFixture database;
    private static JdbcClient jdbc;
    private static SqlFixtures fixtures;
    private static UUID user;
    private static UUID serologyTest;
    private static UUID serologyForm;

    @BeforeAll
    static void fixtures() {
        database = MigrationStateFixture.migratedToLatest();
        jdbc = database.jdbc();
        fixtures = new SqlFixtures(jdbc);
        // The first isolate writes the reference rows (antibiotics, organisms, the culture test and its versions).
        database.isolate(3, "KLEBSIELLA_PNEUMONIAE");
        user = fixtures.user("serology.entry");
        serologyTest = fixtures.qualitativeTest(SEROLOGY, "letters_test");
        serologyForm = fixtures.formSchema(SEROLOGY, serologyTest, 1);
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
            UUID result = fixtures.qualitativeResult(department, sample, serologyTest, serologyForm, received, user);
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
