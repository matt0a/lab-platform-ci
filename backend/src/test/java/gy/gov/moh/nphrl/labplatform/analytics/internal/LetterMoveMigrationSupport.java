package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.MigrationVersions;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import gy.gov.moh.nphrl.labplatform.testsupport.MigrationStateFixture;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The earlier state of the letter move (main-application plan, stage 7, step M7.4; 5e, "How a migration test builds its
 * earlier state"): a container of its own ({@link MigrationStateFixture}) migrated to migration A2's version, where the
 * old letters table and the empty new tables both exist, filled by SQL with the letters as the platform wrote them
 * before step M7.3 (the old table only), and one isolate written as M7.3's writers wrote it (both tables, by SQL of
 * this class: {@link #alreadyCopied}). {@link #migrateTo} then runs Flyway on to a later migration on the same
 * container. Used by {@code LetterMoveMigrationIT} (A3's version) and, from step M7.5, {@code AntibiogramMoveParityIT} (A4's version).
 *
 * <p><b>The cases</b>, all Microbiology, each culture with a patient of its own unless said, received in November 2026:
 *
 * <ol>
 *   <li>a culture without isolates (no growth);
 *   <li>an isolate with no letters;
 *   <li>an isolate with exactly one letter;
 *   <li>a culture with three isolates (two, three and one letters);
 *   <li>an {@code OTHER} specimen with {@code specimen_other};
 *   <li>a {@code REJECTED} culture with a letter (copied; never counted by the antibiogram);
 *   <li>a culture whose patient, sample, result, isolate and letters are all non-synthetic, beside the synthetic ones;
 *   <li>a letter for an antibiotic made inactive after it was written ({@code LNZ}, made inactive on this container
 *       only);
 *   <li>an isolate already written by M7.3's writer, in both tables ({@link #preWrittenIsolate});
 *   <li>a later culture of case 3's patient with the same organism (copied; not a first isolate);
 *   <li>a culture entered under form version 2, which states no breakpoints, with a letter (copied under the
 *       {@code NOT_STATED} setting; no shipped form lets this be entered, but the migration must not depend on that).
 * </ol>
 *
 * The expected counts below are worked out from that list by hand. All data is synthetic in form (role logins, codes
 * {@code P-} with six characters of the synthetic alphabet, accession numbers of the synthetic form), the non-synthetic
 * case included: only its flag differs.
 */
final class LetterMoveMigrationSupport implements AutoCloseable {

    /** Migration A2 (the new tables, empty), by description. */
    static final String TABLES = "amr_a2_create_susceptibility_tables";

    /** Migration A3 (the copy), by description. */
    static final String COPY = "amr_a3_copy_earlier_letters";

    /** Migration A4 (the counted view), by description. */
    static final String COUNTED_VIEW = "amr_a4_create_counted_result_view";

    /** Migration A1's setting: Microbiology's culture v3 statement. */
    static final UUID MICRO_SETTING = UUID.fromString("01900000-0000-7000-8000-000000000401");

    static final UUID MICRO = SeededDepartments.MICRO_ID;

    /** Every letter of the cases: 1 (case 3) + 6 (case 4) + 2 + 1 + 2 + 2 + 2 (cases 5 to 9) + 1 + 1 (cases 10, 11). */
    static final int LETTERS = 18;

    /** The isolates with letters: cases 3, 4 (three), 5 to 11. */
    static final int ISOLATES_WITH_LETTERS = 11;

    /** The letters M7.3's writer had already copied (case 9). */
    static final int PRE_WRITTEN_LETTERS = 2;

    /**
     * The first isolates the antibiogram counts in the window: cases 2, 3, 4 (three), 5, 7, 8, 9 and 11; not case 6
     * (rejected) or case 10 (case 3's patient and organism again).
     */
    static final int FIRST_ISOLATES = 10;

    /** The letters of those first isolates: every letter but case 6's and case 10's. */
    static final int LETTERS_ON_FIRST_ISOLATES = 16;

    /** The antibiogram's window: November 2026 (every case is received in it). */
    static final Instant FROM = Instant.parse("2026-11-01T04:00:00Z");

    static final Instant TO = Instant.parse("2026-12-01T04:00:00Z");

    private static final String EC = "ESCHERICHIA_COLI";
    private static final String KP = "KLEBSIELLA_PNEUMONIAE";
    private static final String PA = "PSEUDOMONAS_AERUGINOSA";
    private static final String SA = "STAPHYLOCOCCUS_AUREUS";

    private final MigrationStateFixture database;
    private final Set<UUID> isolatesWithLetters = new LinkedHashSet<>();
    private final Set<UUID> isolatesWithoutLetters = new LinkedHashSet<>();
    private UUID preWrittenIsolate;
    private UUID notStatedIsolate;

    private LetterMoveMigrationSupport(MigrationStateFixture database) {
        this.database = database;
    }

    /** A container of its own at migration A2's version, holding the cases of the class note. */
    static LetterMoveMigrationSupport beforeTheCopy() {
        LetterMoveMigrationSupport support = new LetterMoveMigrationSupport(MigrationStateFixture.migratedTo(TABLES));
        try {
            support.writeCases();
        } catch (RuntimeException e) {
            support.close();
            throw e;
        }
        return support;
    }

    /**
     * Runs Flyway on this container up to and including the migration named {@code description}, with the
     * application's placeholders as {@link MigrationStateFixture} migrates ({@code app_role} empty).
     */
    void migrateTo(String description) {
        Flyway.configure()
                .dataSource(database.jdbcUrl(), database.username(), database.password())
                .locations("classpath:db/migration")
                .placeholders(Map.of("app_role", ""))
                .target(MigrationVersions.of(description))
                .load()
                .migrate();
    }

    JdbcClient jdbc() {
        return database.jdbc();
    }

    MigrationStateFixture database() {
        return database;
    }

    /** The isolates that hold at least one letter, in the order written. */
    Set<UUID> isolatesWithLetters() {
        return isolatesWithLetters;
    }

    /** The isolates that hold none. */
    Set<UUID> isolatesWithoutLetters() {
        return isolatesWithoutLetters;
    }

    /** Case 9's isolate, whose letters M7.3's writer had already copied (its letters test exists before A3). */
    UUID preWrittenIsolate() {
        return preWrittenIsolate;
    }

    /** Case 11's isolate, entered under a form version without a breakpoint statement. */
    UUID notStatedIsolate() {
        return notStatedIsolate;
    }

    /** The culture test's id on this container. */
    UUID cultureTest() {
        return jdbc().sql("SELECT id FROM test_definition WHERE department_id = :micro AND code = 'culture'")
                .param("micro", MICRO)
                .query(UUID.class)
                .single();
    }

    /** Every old letter, whole, in id order (no identifier: ids, codes and flags only). */
    List<String> oldLetters() {
        return jdbc().sql("""
                        SELECT id || '|' || isolate_id || '|' || department_id || '|' || antibiotic_code || '|'
                               || interpretation || '|' || is_synthetic
                          FROM result_isolate_susceptibility ORDER BY id
                        """).query(String.class).list();
    }

    /** Every {@code ast_result} row as {@link #oldLetters} prints a letter (the isolate through its test). */
    List<String> newLetters() {
        return jdbc().sql("""
                        SELECT a.id || '|' || t.isolate_id || '|' || a.department_id || '|' || a.antibiotic_code || '|'
                               || a.category || '|' || a.is_synthetic
                          FROM ast_result a JOIN ast_test t ON t.id = a.ast_test_id
                         ORDER BY a.id
                        """).query(String.class).list();
    }

    @Override
    public void close() {
        database.close();
    }

    private void writeCases() {
        // 1. A culture without isolates.
        database.culture(database.patient(true), 3, "NO_GROWTH", "BLOOD", true);
        // 2. An isolate with no letters.
        UUID second = database.culture(database.patient(true), 3, "ORGANISM_ISOLATED", "URINE", true);
        isolatesWithoutLetters.add(database.isolateOf(second, 1, EC, true));
        // 3. An isolate with exactly one letter.
        UUID repeatPatient = database.patient(true);
        UUID third = database.culture(repeatPatient, 3, "ORGANISM_ISOLATED", "URINE", true);
        withLetters(database.isolateOf(third, 1, KP, true), true, "CIP", "S");
        // 4. Three isolates: two, three and one letters.
        UUID fourth = database.culture(database.patient(true), 3, "ORGANISM_ISOLATED", "BLOOD", true);
        withLetters(database.isolateOf(fourth, 1, EC, true), true, "AMP", "R", "CIP", "S");
        withLetters(database.isolateOf(fourth, 2, KP, true), true, "GEN", "S", "AMK", "S", "IPM", "I");
        withLetters(database.isolateOf(fourth, 3, PA, true), true, "CAZ", "S");
        // 5. An OTHER specimen with specimen_other.
        UUID fifth = database.culture(database.patient(true), 3, "ORGANISM_ISOLATED", "OTHER", true);
        withLetters(database.isolateOf(fifth, 1, EC, true), true, "CIP", "R", "SXT", "S");
        // 6. A REJECTED culture with a letter.
        UUID sixth = database.culture(database.patient(true), 3, "REJECTED", "URINE", true);
        withLetters(database.isolateOf(sixth, 1, KP, true), true, "CIP", "S");
        // 7. Non-synthetic rows beside the synthetic ones.
        UUID seventh = database.culture(database.patient(false), 3, "ORGANISM_ISOLATED", "URINE", false);
        withLetters(database.isolateOf(seventh, 1, EC, false), false, "CIP", "S", "GEN", "R");
        // 8. A letter for an antibiotic made inactive afterwards.
        UUID eighth = database.culture(database.patient(true), 3, "ORGANISM_ISOLATED", "BLOOD", true);
        withLetters(database.isolateOf(eighth, 1, SA, true), true, "LNZ", "S", "VAN", "S");
        jdbc().sql("UPDATE antibiotic SET active = false WHERE code = 'LNZ'").update();
        // 9. An isolate M7.3's writer already wrote to both tables.
        UUID ninth = database.culture(database.patient(true), 3, "ORGANISM_ISOLATED", "URINE", true);
        preWrittenIsolate = database.isolateOf(ninth, 1, KP, true);
        withLetters(preWrittenIsolate, true, "CIP", "R", "GEN", "S");
        alreadyCopied(preWrittenIsolate);
        // 10. Case 3's patient again, the same organism, later: not a first isolate.
        UUID tenth = database.culture(repeatPatient, 3, "ORGANISM_ISOLATED", "URINE", true);
        withLetters(database.isolateOf(tenth, 1, KP, true), true, "CIP", "R");
        // 11. Form version 2 (no breakpoint statement) with a letter.
        UUID eleventh = database.culture(database.patient(true), 2, "ORGANISM_ISOLATED", "URINE", true);
        notStatedIsolate = database.isolateOf(eleventh, 1, EC, true);
        withLetters(notStatedIsolate, true, "CIP", "S");

        long letters = jdbc().sql("SELECT count(*) FROM result_isolate_susceptibility")
                .query(Long.class)
                .single();
        long copied =
                jdbc().sql("SELECT count(*) FROM ast_result").query(Long.class).single();
        if (letters != LETTERS
                || copied != PRE_WRITTEN_LETTERS
                || isolatesWithLetters.size() != ISOLATES_WITH_LETTERS) {
            throw new IllegalStateException("The earlier state holds " + letters + " letters, " + copied
                    + " copied and " + isolatesWithLetters.size() + " isolates with letters; expected " + LETTERS
                    + ", " + PRE_WRITTEN_LETTERS + " and " + ISOLATES_WITH_LETTERS);
        }
    }

    /**
     * The new tables' rows of {@code isolate}'s old letters as M7.3's writer wrote them (5f (c)): one
     * {@code FORM_LETTERS} test under Microbiology's culture v3 statement with the culture's entry time and user and the
     * isolate's flag, and one result per letter with the letter's id and flag. Written here and not through the shared
     * test writer, which stops writing the old table in step M7.7.
     */
    private void alreadyCopied(UUID isolate) {
        UUID test = UuidV7.next();
        jdbc().sql("""
                        INSERT INTO ast_test (id, department_id, isolate_id, source, card_code, interpretation_setting_id,
                                              recorded_at, recorded_by, is_synthetic)
                        SELECT :test, i.department_id, i.id, 'FORM_LETTERS', NULL, :setting, r.entered_at, r.entered_by,
                               i.is_synthetic
                          FROM result_isolate i JOIN result r ON r.id = i.result_id
                         WHERE i.id = :isolate
                        """)
                .param("test", test)
                .param("setting", MICRO_SETTING)
                .param("isolate", isolate)
                .update();
        jdbc().sql("""
                        INSERT INTO ast_result (id, ast_test_id, department_id, antibiotic_code, outcome, category, method,
                                                reported, is_synthetic)
                        SELECT l.id, :test, l.department_id, l.antibiotic_code, 'TESTED', l.interpretation,
                               'NOT_RECORDED', 'REPORTED', l.is_synthetic
                          FROM result_isolate_susceptibility l
                         WHERE l.isolate_id = :isolate
                        """).param("test", test).param("isolate", isolate).update();
    }

    /** Old-table letters of {@code isolate}: antibiotic code and letter pairs, in order, each {@code synthetic}. */
    private void withLetters(UUID isolate, boolean synthetic, String... codesAndLetters) {
        List<String> pairs = new ArrayList<>(List.of(codesAndLetters));
        for (int i = 0; i < pairs.size(); i += 2) {
            database.letter(isolate, pairs.get(i), pairs.get(i + 1), synthetic);
        }
        isolatesWithLetters.add(isolate);
    }
}
