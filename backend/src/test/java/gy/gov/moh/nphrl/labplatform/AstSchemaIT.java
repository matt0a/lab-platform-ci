package gy.gov.moh.nphrl.labplatform;

import static gy.gov.moh.nphrl.labplatform.ConstraintAssertions.assertViolates;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Migration A2 (main-application plan, stage 7, step M7.2, design choice (c)): the susceptibility tests and their
 * results, checked by direct SQL, one case per CHECK and key. Each case runs inside a transaction that is rolled back,
 * set-up rows included, so the shared database keeps none of its rows (also once the tables are append-only by grants,
 * step M7.7a). Each refusal names the constraint it is about ({@link ConstraintAssertions}), so a case fails if its own
 * constraint is missing even when another would refuse the row. From step M7.6c (Erratum 1 to section 5f, Y19) also
 * every letter but S, I and R refused, and the delete direction of the isolate, test and antibiotic keys. All data is
 * synthetic.
 */
class AstSchemaIT extends SamplesAndResultsApiSupport {

    private static final UUID MICRO = SeededDepartments.MICRO_ID;

    /** Migration A1's row: Microbiology's culture v3 statement ({@code InterpretationSettingsIT} pins its key). */
    private static final UUID MICRO_SETTING = UUID.fromString("01900000-0000-7000-8000-000000000401");

    @Autowired
    private TransactionTemplate transactions;

    // ---- accepted rows (so the checks below are not refusing everything) ----

    @Test
    void aLettersTestWithAReportedLetterAndAnInstrumentResultWithAllItsValuesAreAccepted() {
        rolledBack(f -> {
            UUID letters = insertTest(f, "FORM_LETTERS", null, f.isolate(), MICRO_SETTING);
            insertResult(letters, row("CIP", "TESTED", "S", "NOT_RECORDED", "REPORTED"));
            UUID disalab = insertTest(f, "DISALAB", null, f.isolate(), MICRO_SETTING);
            Map<String, Object> measured = row("CIP", "TESTED", "R", "VITEK2", "UNKNOWN");
            measured.put("sign", ">=");
            measured.put("value", new BigDecimal("999999.123456"));
            measured.put("unit", "UG_PER_ML");
            measured.put("zone", 100);
            insertResult(disalab, measured);
            insertResult(disalab, row("IPM", "NOT_CLAIMED", null, "VITEK2", null));
            insertResult(disalab, row("AMK", "NOT_TESTED", null, "NOT_RECORDED", null));

            assertThat(count("SELECT count(*) FROM ast_result WHERE ast_test_id IN (:a, :b)", letters, disalab))
                    .isEqualTo(4);
        });
    }

    @Test
    void aDisaLabTestWithoutACardIsAccepted() {
        rolledBack(f -> {
            UUID test = insertTest(f, "DISALAB", null, f.isolate(), MICRO_SETTING);
            assertThat(count("SELECT count(*) FROM ast_test WHERE id IN (:a, :b)", test, test))
                    .isEqualTo(1);
        });
    }

    // ---- ast_result: the outcome, the category and the reported flag ----

    @Test
    void aCategoryWithoutTestedIsRefused() {
        rolledBack(f -> assertViolates(
                "ast_result_category_tested_check",
                () -> insertResult(lettersTest(f), row("CIP", "NOT_TESTED", "S", "NOT_RECORDED", null))));
    }

    @Test
    void testedWithoutACategoryIsRefused() {
        rolledBack(f -> assertViolates(
                "ast_result_category_tested_check",
                () -> insertResult(lettersTest(f), row("CIP", "TESTED", null, "NOT_RECORDED", "REPORTED"))));
    }

    @Test
    void testedWithoutTheReportedFlagIsRefused() {
        rolledBack(f -> assertViolates(
                "ast_result_reported_tested_check",
                () -> insertResult(lettersTest(f), row("CIP", "TESTED", "S", "NOT_RECORDED", null))));
    }

    @Test
    void theReportedFlagOnNotClaimedIsRefused() {
        rolledBack(f -> assertViolates(
                "ast_result_reported_tested_check",
                () -> insertResult(lettersTest(f), row("CIP", "NOT_CLAIMED", null, "VITEK2", "REPORTED"))));
    }

    @Test
    void categorySddIsRefusedInThisVersion() {
        rolledBack(f -> assertViolates(
                "ast_result_category_check",
                () -> insertResult(lettersTest(f), row("CIP", "TESTED", "SDD", "NOT_RECORDED", "REPORTED"))));
    }

    @Test
    void anOutcomeOutsideTheListIsRefused() {
        rolledBack(f -> assertViolates(
                "ast_result_outcome_check",
                () -> insertResult(lettersTest(f), row("CIP", "SKIPPED", null, "NOT_RECORDED", null))));
    }

    @Test
    void aMethodOutsideTheListIsRefused() {
        rolledBack(f -> assertViolates(
                "ast_result_method_check",
                () -> insertResult(lettersTest(f), row("CIP", "TESTED", "S", "ETEST", "REPORTED"))));
    }

    @Test
    void aReportedFlagOutsideTheListIsRefused() {
        rolledBack(f -> assertViolates(
                "ast_result_reported_check",
                () -> insertResult(lettersTest(f), row("CIP", "TESTED", "S", "NOT_RECORDED", "MAYBE"))));
    }

    // ---- ast_result: the MIC and the zone ----

    @Test
    void aMicValueWithoutItsUnitIsRefused() {
        rolledBack(f -> assertViolates(
                "ast_result_mic_value_unit_check", () -> insertResult(lettersTest(f), mic(null, "0.5", null))));
    }

    @Test
    void aSignWithoutAValueIsRefused() {
        rolledBack(f -> assertViolates(
                "ast_result_mic_sign_value_check", () -> insertResult(lettersTest(f), mic("<=", null, null))));
    }

    @Test
    void aSignOutsideTheListIsRefused() {
        rolledBack(f -> assertViolates(
                "ast_result_mic_sign_check", () -> insertResult(lettersTest(f), mic("~", "0.5", "UG_PER_ML"))));
    }

    @Test
    void aUnitOutsideTheListIsRefused() {
        rolledBack(f -> assertViolates(
                "ast_result_mic_unit_check", () -> insertResult(lettersTest(f), mic(null, "0.5", "MG_PER_L"))));
    }

    @Test
    void aMicOfZeroIsRefused() {
        rolledBack(f -> assertViolates(
                "ast_result_mic_value_check", () -> insertResult(lettersTest(f), mic(null, "0", "UG_PER_ML"))));
    }

    @Test
    void aNegativeMicIsRefused() {
        rolledBack(f -> assertViolates(
                "ast_result_mic_value_check", () -> insertResult(lettersTest(f), mic(null, "-0.5", "UG_PER_ML"))));
    }

    @Test
    void aMicWithSevenDigitsBeforeThePointIsRefused() {
        rolledBack(f -> assertViolates(
                "ast_result_mic_value_check", () -> insertResult(lettersTest(f), mic(null, "1000000", "UG_PER_ML"))));
    }

    @Test
    void aMicWithSevenDigitsAfterThePointIsRefused() {
        rolledBack(f -> assertViolates(
                "ast_result_mic_value_check", () -> insertResult(lettersTest(f), mic(null, "0.1234567", "UG_PER_ML"))));
    }

    @Test
    void aZoneOf101IsRefused() {
        rolledBack(f -> {
            Map<String, Object> zone = row("CIP", "TESTED", "S", "DISK_DIFFUSION", "REPORTED");
            zone.put("zone", 101);
            assertViolates("ast_result_zone_mm_check", () -> insertResult(lettersTest(f), zone));
        });
    }

    @Test
    void aMeasuredValueOnAnAntibioticNotTestedIsRefused() {
        rolledBack(f -> {
            Map<String, Object> zone = row("CIP", "NOT_TESTED", null, "DISK_DIFFUSION", null);
            zone.put("zone", 20);
            assertViolates("ast_result_values_tested_check", () -> insertResult(lettersTest(f), zone));
        });
    }

    // ---- ast_result: keys ----

    @Test
    void oneAntibioticTwiceInATestIsRefused() {
        rolledBack(f -> {
            UUID test = lettersTest(f);
            insertResult(test, row("CIP", "TESTED", "S", "NOT_RECORDED", "REPORTED"));
            assertViolates(
                    "ast_result_test_antibiotic_key",
                    () -> insertResult(test, row("CIP", "TESTED", "R", "NOT_RECORDED", "REPORTED")));
        });
    }

    // ---- ast_test ----

    @Test
    void aSourceOutsideTheListIsRefused() {
        rolledBack(f -> assertViolates(
                "ast_test_source_check", () -> insertTest(f, "SPREADSHEET", null, f.isolate(), MICRO_SETTING)));
    }

    @Test
    void anInstrumentFileTestWithoutACardIsRefused() {
        rolledBack(f -> assertViolates(
                "ast_test_vitek_card_check", () -> insertTest(f, "VITEK_FILE", null, f.isolate(), MICRO_SETTING)));
    }

    @Test
    void aLettersTestWithACardIsRefused() {
        rolledBack(f -> {
            // No card release ships in stage 6, so the card is a fixture row of this rolled-back transaction.
            jdbc.sql("""
                            INSERT INTO ast_card (code, name, display_order, active)
                            VALUES ('AST_SCHEMA_IT_CARD', 'Schema test card (made-up)', 0, true)
                            """).update();
            assertViolates(
                    "ast_test_form_letters_card_check",
                    () -> insertTest(f, "FORM_LETTERS", "AST_SCHEMA_IT_CARD", f.isolate(), MICRO_SETTING));
        });
    }

    @Test
    void twoLettersTestsForOneIsolateAreRefused() {
        rolledBack(f -> {
            insertTest(f, "FORM_LETTERS", null, f.isolate(), MICRO_SETTING);
            assertViolates(
                    "ast_test_form_letters_isolate_key",
                    () -> insertTest(f, "FORM_LETTERS", null, f.isolate(), MICRO_SETTING));
        });
    }

    @Test
    void aTestOfAnotherDepartmentsIsolateIsRefused() {
        rolledBack(f -> {
            UUID serologyIsolate = departmentRows(SEROLOGY).resultIsolateId();
            assertViolates(
                    "ast_test_isolate_fk", () -> insertTest(f, "FORM_LETTERS", null, serologyIsolate, MICRO_SETTING));
        });
    }

    @Test
    void aTestWithAnotherDepartmentsSettingIsRefused() {
        rolledBack(f -> {
            UUID serologySetting = UUID.randomUUID();
            jdbc.sql("""
                            INSERT INTO interpretation_setting (id, department_id, standard, guideline_text, origin,
                                                                created_at)
                            VALUES (:id, :serology, 'CLSI', 'Schema test statement', 'DEPARTMENT_SETTING', now())
                            """)
                    .param("id", serologySetting)
                    .param("serology", SEROLOGY)
                    .update();
            assertViolates(
                    "ast_test_interpretation_setting_fk",
                    () -> insertTest(f, "FORM_LETTERS", null, f.isolate(), serologySetting));
        });
    }

    @Test
    void anInsertWithoutIsSyntheticIsRefused() {
        rolledBack(f -> assertThatThrownBy(() -> jdbc.sql("""
                                INSERT INTO ast_test (id, department_id, isolate_id, source,
                                                      interpretation_setting_id, recorded_at, recorded_by)
                                VALUES (:id, :micro, :isolate, 'FORM_LETTERS', :setting, now(), :user)
                                """)
                        .param("id", UUID.randomUUID())
                        .param("micro", MICRO)
                        .param("isolate", f.isolate())
                        .param("setting", MICRO_SETTING)
                        .param("user", f.user())
                        .update())
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("is_synthetic"));
        rolledBack(f -> {
            UUID test = lettersTest(f);
            assertThatThrownBy(() -> jdbc.sql("""
                                    INSERT INTO ast_result (id, ast_test_id, department_id, antibiotic_code, outcome,
                                                            category, method, reported)
                                    VALUES (:id, :test, :micro, 'CIP', 'TESTED', 'S', 'NOT_RECORDED', 'REPORTED')
                                    """)
                            .param("id", UUID.randomUUID())
                            .param("test", test)
                            .param("micro", MICRO)
                            .update())
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .hasMessageContaining("is_synthetic");
        });
    }

    // ---- the keys and check directions added by the review of unit M7-U1 (code 1) ----

    @Test
    void aResultUnderAnotherDepartmentsTestIsRefused() {
        rolledBack(f -> {
            UUID microTest = lettersTest(f);
            Map<String, Object> serologyRow = row("CIP", "TESTED", "S", "NOT_RECORDED", "REPORTED");
            assertViolates("ast_result_test_fk", () -> insertResult(microTest, SEROLOGY, serologyRow));
        });
    }

    /** The other direction of the card rule: an instrument file's test with a (fixture) card is accepted. */
    @Test
    void anInstrumentFileTestWithACardIsAccepted() {
        rolledBack(f -> {
            jdbc.sql("""
                            INSERT INTO ast_card (code, name, display_order, active)
                            VALUES ('AST_SCHEMA_IT_CARD', 'Schema test card (made-up)', 0, true)
                            """).update();
            UUID test = insertTest(f, "VITEK_FILE", "AST_SCHEMA_IT_CARD", f.isolate(), MICRO_SETTING);
            assertThat(count("SELECT count(*) FROM ast_test WHERE id IN (:a, :b)", test, test))
                    .isEqualTo(1);
        });
    }

    @Test
    void anUnknownCardIsRefused() {
        rolledBack(f -> assertViolates(
                "ast_test_card_fk", () -> insertTest(f, "DISALAB", "NO_SUCH_CARD", f.isolate(), MICRO_SETTING)));
    }

    @Test
    void anUnknownAntibioticIsRefused() {
        rolledBack(f -> assertViolates(
                "ast_result_antibiotic_fk",
                () -> insertResult(lettersTest(f), row("ZZZ", "TESTED", "S", "NOT_RECORDED", "REPORTED"))));
    }

    @Test
    void anUnknownRecordingUserIsRefused() {
        rolledBack(f -> assertViolates(
                "ast_test_recorded_by_fk",
                () -> insertTest(
                        new Fixture(f.isolate(), UUID.randomUUID()),
                        "FORM_LETTERS",
                        null,
                        f.isolate(),
                        MICRO_SETTING)));
    }

    @Test
    void aTestOfAnUnknownDepartmentIsRefused() {
        rolledBack(f -> assertViolates(
                "ast_test_department_fk",
                () -> insertTest(f, UUID.randomUUID(), "DISALAB", null, f.isolate(), MICRO_SETTING)));
    }

    @Test
    void aResultOfAnUnknownDepartmentIsRefused() {
        rolledBack(f -> {
            UUID test = lettersTest(f);
            assertViolates(
                    "ast_result_department_fk",
                    () -> insertResult(test, UUID.randomUUID(), row("CIP", "TESTED", "S", "NOT_RECORDED", "REPORTED")));
        });
    }

    @Test
    void aMicUnitWithoutAValueIsRefused() {
        rolledBack(f -> assertViolates(
                "ast_result_mic_value_unit_check", () -> insertResult(lettersTest(f), mic(null, null, "UG_PER_ML"))));
    }

    @Test
    void aZoneOfMinusOneIsRefused() {
        rolledBack(f -> {
            Map<String, Object> zone = row("CIP", "TESTED", "S", "DISK_DIFFUSION", "REPORTED");
            zone.put("zone", -1);
            assertViolates("ast_result_zone_mm_check", () -> insertResult(lettersTest(f), zone));
        });
    }

    @Test
    void aSecondTestWithTheSameIdIsRefused() {
        rolledBack(f -> {
            UUID id = UUID.randomUUID();
            insertTest(f, id, MICRO, "DISALAB", null, f.isolate(), MICRO_SETTING);
            assertViolates(
                    "ast_test_pkey", () -> insertTest(f, id, MICRO, "DISALAB", null, f.isolate(), MICRO_SETTING));
        });
    }

    @Test
    void aSecondResultWithTheSameIdIsRefused() {
        rolledBack(f -> {
            UUID test = lettersTest(f);
            UUID id = UUID.randomUUID();
            insertResult(test, id, MICRO, row("CIP", "TESTED", "S", "NOT_RECORDED", "REPORTED"));
            assertViolates(
                    "ast_result_pkey",
                    () -> insertResult(test, id, MICRO, row("GEN", "TESTED", "S", "NOT_RECORDED", "REPORTED")));
        });
    }

    /**
     * The composite keys the department ties refer to. Each one's first column is a primary key, so no row can break
     * it on its own: what matters is that it exists and covers exactly these columns, which the composite foreign keys
     * need (a foreign key needs a unique constraint on the columns it names).
     */
    @Test
    void theCompositeKeysOfTheDepartmentTiesExist() {
        List<String> keys = jdbc.sql("""
                        SELECT conname || ' ' || pg_get_constraintdef(oid) FROM pg_constraint
                         WHERE conname IN ('ast_test_id_department_key', 'interpretation_setting_id_department_key')
                         ORDER BY conname
                        """).query(String.class).list();

        assertThat(keys)
                .containsExactly(
                        "ast_test_id_department_key UNIQUE (id, department_id)",
                        "interpretation_setting_id_department_key UNIQUE (id, department_id)");
    }

    /**
     * The isolates' own composite key, which {@code ast_test_isolate_fk} refers to (moved here from the old letters
     * table's test, step M7.7c; Erratum 1 to section 5f, Y20).
     */
    @Test
    void theCompositeKeyOfTheIsolatesExists() {
        List<String> constraints = jdbc.sql("""
                        SELECT conname || ' ' || contype::text || ' ' || pg_get_constraintdef(oid)
                          FROM pg_constraint
                         WHERE conrelid = 'result_isolate'::regclass AND conname = 'result_isolate_id_department_key'
                        """).query(String.class).list();

        assertThat(constraints).containsExactly("result_isolate_id_department_key u UNIQUE (id, department_id)");
    }

    // ---- the refused letters and the delete direction of the three keys (Erratum 1 to section 5f, Y19: M7.6c) ----

    /** Every letter but S, I and R is refused by the category check, each in a rolled-back transaction of its own. */
    @Test
    void aCategoryOtherThanSIOrRIsRefused() {
        for (String letter : List.of("X", "s", "", "NS", "SDD")) {
            rolledBack(f -> assertViolates(
                    "ast_result_category_check",
                    () -> insertResult(lettersTest(f), row("CIP", "TESTED", letter, "NOT_RECORDED", "REPORTED"))));
        }
    }

    /**
     * (i) An isolate that has a susceptibility test cannot be deleted. The test is written by SQL with no old letter on
     * the isolate, so no key of the old letters table can refuse the delete first.
     */
    @Test
    void anIsolateWithASusceptibilityTestCannotBeDeleted() {
        rolledBack(f -> {
            lettersTest(f);
            assertViolates(
                    "ast_test_isolate_fk",
                    () -> jdbc.sql("DELETE FROM result_isolate WHERE id = :id")
                            .param("id", f.isolate())
                            .update());
        });
    }

    /**
     * (ii) A susceptibility test that has results cannot be deleted. Under 5f (h)'s owner rule (Erratum 1 to section
     * 5f, Y8): once the runtime account may not delete from {@code ast_test} at all (migration A6) and the shared
     * containers run on two accounts (stage 4's M4.3), the whole case, its inserts and the delete in one rolled-back
     * transaction, runs on the owner's connection; until both are on the line it uses this context's client, as the
     * other cases do.
     */
    @Test
    void aTestWithResultsCannotBeDeleted() {
        rolledBack(f -> {
            UUID test = lettersTest(f);
            insertResult(test, row("CIP", "TESTED", "S", "NOT_RECORDED", "REPORTED"));
            assertViolates(
                    "ast_result_test_fk",
                    () -> jdbc.sql("DELETE FROM ast_test WHERE id = :id")
                            .param("id", test)
                            .update());
        });
    }

    /**
     * (iii) An antibiotic that a result names cannot be deleted. The antibiotic is a fresh row of this rolled-back
     * transaction, with a code no shipped file, card entry or old letter names, so no older key (the old letters
     * table's, a card entry's) can refuse the delete first. It stays on this context's connection: the runtime account
     * may delete from {@code antibiotic} (the audit log's migration grants it every table then in the schema, and no
     * later migration revokes anything on {@code antibiotic}), so only the key can refuse the delete.
     */
    @Test
    void anAntibioticAResultNamesCannotBeDeleted() {
        rolledBack(f -> {
            jdbc.sql("""
                            INSERT INTO antibiotic (code, name, aware_group, active, display_order, release_id)
                            VALUES ('ZZ_AST_SCHEMA_IT', 'Schema test antibiotic (made-up)', 'ACCESS', false, 9999, NULL)
                            """).update();
            insertResult(lettersTest(f), row("ZZ_AST_SCHEMA_IT", "TESTED", "S", "NOT_RECORDED", "REPORTED"));
            assertViolates(
                    "ast_result_antibiotic_fk",
                    () -> jdbc.sql("DELETE FROM antibiotic WHERE code = 'ZZ_AST_SCHEMA_IT'")
                            .update());
        });
    }

    // ---- helpers ----

    /** A Microbiology isolate and the user recorded as entering, both inside the case's transaction. */
    private record Fixture(UUID isolate, UUID user) {}

    /** Runs {@code work} in a transaction that is always rolled back, set-up rows included. */
    private void rolledBack(Consumer<Fixture> work) {
        transactions.executeWithoutResult(status -> {
            status.setRollbackOnly();
            work.accept(new Fixture(departmentRows(MICRO).resultIsolateId(), userId("micro.entry")));
        });
    }

    private UUID lettersTest(Fixture f) {
        return insertTest(f, "FORM_LETTERS", null, f.isolate(), MICRO_SETTING);
    }

    private UUID insertTest(Fixture f, String source, String card, UUID isolate, UUID setting) {
        return insertTest(f, UUID.randomUUID(), MICRO, source, card, isolate, setting);
    }

    private UUID insertTest(Fixture f, UUID department, String source, String card, UUID isolate, UUID setting) {
        return insertTest(f, UUID.randomUUID(), department, source, card, isolate, setting);
    }

    private UUID insertTest(
            Fixture f, UUID id, UUID department, String source, String card, UUID isolate, UUID setting) {
        jdbc.sql("""
                        INSERT INTO ast_test (id, department_id, isolate_id, source, card_code,
                                              interpretation_setting_id, recorded_at, recorded_by, is_synthetic)
                        VALUES (:id, :micro, :isolate, :source, CAST(:card AS text), :setting, :recordedAt, :user, true)
                        """)
                .param("id", id)
                .param("micro", department)
                .param("isolate", isolate)
                .param("source", source)
                .param("card", card)
                .param("setting", setting)
                .param("recordedAt", Instant.parse("2026-11-16T14:00:00Z").atOffset(ZoneOffset.UTC))
                .param("user", f.user())
                .update();
        return id;
    }

    /** The columns of one result; a null leaves the column null. */
    private static Map<String, Object> row(
            String antibiotic, String outcome, String category, String method, String reported) {
        Map<String, Object> row = new HashMap<>();
        row.put("antibiotic", antibiotic);
        row.put("outcome", outcome);
        row.put("category", category);
        row.put("method", method);
        row.put("reported", reported);
        row.put("sign", null);
        row.put("value", null);
        row.put("unit", null);
        row.put("zone", null);
        return row;
    }

    /** A tested result with a MIC: sign, value (as text, so nothing rounds it before the database) and unit. */
    private static Map<String, Object> mic(String sign, String value, String unit) {
        Map<String, Object> row = row("CIP", "TESTED", "S", "VITEK2", "REPORTED");
        row.put("sign", sign);
        row.put("value", value);
        row.put("unit", unit);
        return row;
    }

    private void insertResult(UUID test, Map<String, Object> row) {
        insertResult(test, UUID.randomUUID(), MICRO, row);
    }

    private void insertResult(UUID test, UUID department, Map<String, Object> row) {
        insertResult(test, UUID.randomUUID(), department, row);
    }

    private void insertResult(UUID test, UUID id, UUID department, Map<String, Object> row) {
        Map<String, Object> params = new HashMap<>(row);
        params.put("id", id);
        params.put("test", test);
        params.put("micro", department);
        Object value = params.get("value");
        params.put("value", value == null ? null : value.toString());
        jdbc.sql("""
                        INSERT INTO ast_result (id, ast_test_id, department_id, antibiotic_code, outcome, category,
                                                mic_sign, mic_value, mic_unit, zone_mm, method, reported,
                                                is_synthetic)
                        VALUES (:id, :test, :micro, :antibiotic, :outcome, CAST(:category AS text),
                                CAST(:sign AS text), CAST(CAST(:value AS text) AS numeric), CAST(:unit AS text),
                                CAST(:zone AS integer), :method, CAST(:reported AS text), true)
                        """).params(params).update();
    }

    private long count(String sql, UUID a, UUID b) {
        return jdbc.sql(sql).param("a", a).param("b", b).query(Long.class).single();
    }
}
