package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.SamplesAndResultsApiSupport;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrFigures.AntibiogramRow;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.testsupport.LetterRows;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * What the counted view {@code ast_counted_result} counts (main-application plan, stage 7, step M7.5, design choice
 * (e)): the results of an isolate's {@code FORM_LETTERS} test that were {@code TESTED} and {@code REPORTED}, nothing
 * else. One Microbiology culture with one isolate and one reported letter (through {@link LetterRows}, as the writers
 * write it) is the baseline, and the baseline case (Erratum 1 to 5f, Y29) shows it counted in the view and in the
 * antibiogram, so each later case compares against an answer shown not to be empty; each of the two cases of the plan
 * then adds rows by direct SQL that must change no figure, and reads the view and the antibiogram's statement
 * ({@link AmrMetricsJdbc#antibiogram}, as Microbiology's lab head) in the same transaction.
 *
 * <p>Each case runs inside one REPEATABLE READ transaction that is always rolled back, set-up rows included, so the
 * shared database keeps none of its direct-SQL rows (also once the tables are append-only by grants, step M7.7a, when
 * the runtime account cannot delete them). The culture is received on a day of its own far from other test data
 * (14 April 2097), so the antibiogram of that day holds this case's rows only. All data is synthetic.
 */
class CountedResultIT extends SamplesAndResultsApiSupport {

    private static final UUID MICRO = SeededDepartments.MICRO_ID;

    private static final String MICRO_HEAD = "micro.head";

    private static final String MICRO_ENTRY = "micro.entry";

    private static final String KP = "KLEBSIELLA_PNEUMONIAE";

    /** 14 April 2097, 10:00 Guyana time (UTC-4). */
    private static final Instant RECEIVED = Instant.parse("2097-04-14T14:00:00Z");

    /** That Guyana day, as the antibiogram's window. */
    private static final Instant FROM = Instant.parse("2097-04-14T04:00:00Z");

    private static final Instant TO = Instant.parse("2097-04-15T04:00:00Z");

    private static final String PATIENT_CODE_ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";

    private static final SecureRandom RANDOM = new SecureRandom();

    @Autowired
    private AmrMetricsJdbc amrMetricsJdbc;

    @Autowired
    private PlatformTransactionManager transactionManager;

    /** The baseline itself: one first isolate, one letter counted (so the cases below compare with a real answer). */
    @Test
    void theBaselineCountsTheReportedLetter() {
        rolledBack(culture -> {
            List<AntibiogramRow> rows = antibiogram(culture);
            assertThat(rows)
                    .containsExactlyInAnyOrder(
                            new AntibiogramRow(culture.formSchema(), KP, "URINE", null, true, 1, 0, 0, 0),
                            new AntibiogramRow(culture.formSchema(), KP, "URINE", "CIP", false, 0, 1, 0, 0));
            assertThat(counted(culture.isolate())).containsExactly("CIP S");
        });
    }

    /** A letters result marked {@code NOT_REPORTED} (direct SQL) is not counted: the view and the figures are unchanged. */
    @Test
    void aLettersResultNotReportedIsNotCounted() {
        rolledBack(culture -> {
            List<AntibiogramRow> before = antibiogram(culture);
            UUID lettersTest = jdbc.sql(
                            "SELECT id FROM ast_test WHERE isolate_id = :isolate AND source = 'FORM_LETTERS'")
                    .param("isolate", culture.isolate())
                    .query(UUID.class)
                    .single();
            insertResult(lettersTest, "GEN", "R", "NOT_RECORDED", "NOT_REPORTED");

            assertThat(count("SELECT count(*) FROM ast_result WHERE ast_test_id = :test", lettersTest))
                    .as("the row is there")
                    .isEqualTo(2);
            assertThat(counted(culture.isolate())).containsExactly("CIP S");
            assertThat(antibiogram(culture)).containsExactlyInAnyOrderElementsOf(before);
        });
    }

    /**
     * A {@code VITEK_FILE} test on the same isolate (direct SQL, with a fixture card inserted in the same rolled-back
     * transaction, since no card release ships) changes no figure: neither its result for the letter's antibiotic with
     * another category, nor its result for an antibiotic the letters do not hold, is counted.
     */
    @Test
    void anInstrumentFileTestOnTheSameIsolateChangesNoFigure() {
        rolledBack(culture -> {
            List<AntibiogramRow> before = antibiogram(culture);
            jdbc.sql("""
                            INSERT INTO ast_card (code, name, display_order, active)
                            VALUES ('COUNTED_RESULT_IT_CARD', 'Counted-result test card (made-up)', 0, true)
                            """).update();
            UUID vitek = UUID.randomUUID();
            jdbc.sql("""
                            INSERT INTO ast_test (id, department_id, isolate_id, source, card_code,
                                                  interpretation_setting_id, recorded_at, recorded_by, is_synthetic)
                            SELECT :id, t.department_id, t.isolate_id, 'VITEK_FILE', 'COUNTED_RESULT_IT_CARD',
                                   t.interpretation_setting_id, t.recorded_at, t.recorded_by, true
                              FROM ast_test t
                             WHERE t.isolate_id = :isolate AND t.source = 'FORM_LETTERS'
                            """).param("id", vitek).param("isolate", culture.isolate()).update();
            insertResult(vitek, "CIP", "R", "VITEK2", "REPORTED");
            insertResult(vitek, "AMK", "S", "VITEK2", "REPORTED");

            assertThat(count("SELECT count(*) FROM ast_test WHERE isolate_id = :isolate", culture.isolate()))
                    .as("two tests on the isolate")
                    .isEqualTo(2);
            assertThat(counted(culture.isolate())).containsExactly("CIP S");
            assertThat(antibiogram(culture)).containsExactlyInAnyOrderElementsOf(before);
        });
    }

    // ---- helpers ----

    /** The case's culture: its isolate and the form version it was entered on. */
    private record Culture(UUID isolate, UUID formSchema, UUID cultureTest) {}

    /**
     * Runs {@code work} on a fresh culture in one REPEATABLE READ transaction (the antibiogram's statement requires it)
     * that is always rolled back.
     */
    private void rolledBack(Consumer<Culture> work) {
        TransactionTemplate snapshot = new TransactionTemplate(transactionManager);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        // The access scope is opened before the transaction starts, as for a request (the department filter is bound at
        // the transaction's start; a scope opened inside a transaction is refused).
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(accessContextOf(MICRO_HEAD))) {
            snapshot.executeWithoutResult(status -> {
                status.setRollbackOnly();
                work.accept(culture());
            });
        }
    }

    /**
     * A Microbiology urine culture recorded {@code ORGANISM_ISOLATED} on the culture test's current form version, with
     * one isolate and one reported letter, {@code CIP} {@code S}, in both letters tables ({@link LetterRows}).
     */
    private Culture culture() {
        UUID cultureTest = jdbc.sql("SELECT id FROM test_definition WHERE department_id = :micro AND code = 'culture'")
                .param("micro", MICRO)
                .query(UUID.class)
                .single();
        UUID formSchema = jdbc.sql("SELECT current_form_schema_id FROM test_definition WHERE id = :id")
                .param("id", cultureTest)
                .query(UUID.class)
                .single();
        UUID patient = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO patient (id, patient_code, sex, age_band, region, created_at)
                        VALUES (:id, :code, 'F', '25-34', 4, now())
                        """).param("id", patient).param("code", patientCode()).update();
        UUID sample = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO sample (id, accession_no, patient_id, department_id, received_at, priority,
                                            created_at)
                        VALUES (:id, :accession, :patient, :micro, :receivedAt, 'ROUTINE', now())
                        """)
                .param("id", sample)
                .param("accession", "NPHRL-970414-%04d".formatted(RANDOM.nextInt(10_000)))
                .param("patient", patient)
                .param("micro", MICRO)
                .param("receivedAt", RECEIVED.atOffset(ZoneOffset.UTC))
                .update();
        UUID result = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                            received_at, interpretation, attributes, status, entered_by, entered_at,
                                            released_at)
                        VALUES (:id, :sample, :micro, :test, :schema, :receivedAt, 'ORGANISM_ISOLATED',
                                CAST(:attributes AS jsonb), 'ENTERED', :enteredBy, :receivedAt, :receivedAt)
                        """)
                .param("id", result)
                .param("sample", sample)
                .param("micro", MICRO)
                .param("test", cultureTest)
                .param("schema", formSchema)
                .param("receivedAt", RECEIVED.atOffset(ZoneOffset.UTC))
                .param("attributes", """
                        {"specimen": "URINE", "category": "ORGANISM_ISOLATED", "isolates": [{"organism": "%s",
                         "screen_complete": true, "phenotypes": [], "susceptibility": {"CIP": "S"}}]}""".formatted(KP))
                .param("enteredBy", userId(MICRO_ENTRY))
                .update();
        UUID isolate = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO result_isolate (id, result_id, department_id, position, organism_code,
                                                    screen_complete, phenotypes)
                        VALUES (:id, :result, :micro, 1, :organism, true, CAST('{}' AS text[]))
                        """)
                .param("id", isolate)
                .param("result", result)
                .param("micro", MICRO)
                .param("organism", KP)
                .update();
        LetterRows.insert(jdbc, isolate, MICRO, "CIP", "S", true);
        return new Culture(isolate, formSchema, cultureTest);
    }

    /**
     * The antibiogram's rows of the case's day, inside the case's transaction and so in Microbiology's lab head's scope
     * ({@link #rolledBack}).
     */
    private List<AntibiogramRow> antibiogram(Culture culture) {
        return amrMetricsJdbc.antibiogram(MICRO, List.of(culture.cultureTest()), FROM, TO, null);
    }

    /** The view's rows of the isolate, as {@code <antibiotic> <category>}, scoped to Microbiology. */
    private List<String> counted(UUID isolate) {
        return jdbc.sql("""
                        SELECT antibiotic_code || ' ' || category FROM ast_counted_result
                         WHERE isolate_id = :isolate AND department_id = :micro
                         ORDER BY antibiotic_code
                        """)
                .param("isolate", isolate)
                .param("micro", MICRO)
                .query(String.class)
                .list();
    }

    /** A tested result of {@code test} with the given category, method and reported flag (direct SQL). */
    private void insertResult(UUID test, String antibiotic, String category, String method, String reported) {
        jdbc.sql("""
                        INSERT INTO ast_result (id, ast_test_id, department_id, antibiotic_code, outcome, category,
                                                method, reported, is_synthetic)
                        VALUES (:id, :test, :micro, :antibiotic, 'TESTED', :category, :method, :reported, true)
                        """)
                .param("id", UUID.randomUUID())
                .param("test", test)
                .param("micro", MICRO)
                .param("antibiotic", antibiotic)
                .param("category", category)
                .param("method", method)
                .param("reported", reported)
                .update();
    }

    private long count(String sql, UUID id) {
        String parameter = sql.contains(":test") ? "test" : "isolate";
        return jdbc.sql(sql).param(parameter, id).query(Long.class).single();
    }

    /** A random coded patient ({@code P-} and six characters of the synthetic alphabet). */
    private static String patientCode() {
        StringBuilder code = new StringBuilder("P-");
        for (int i = 0; i < 6; i++) {
            code.append(PATIENT_CODE_ALPHABET.charAt(RANDOM.nextInt(PATIENT_CODE_ALPHABET.length())));
        }
        return code.toString();
    }
}
