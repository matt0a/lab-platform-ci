package gy.gov.moh.nphrl.labplatform.qc.internal;

import static gy.gov.moh.nphrl.labplatform.ConstraintAssertions.assertViolates;
import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * V31 (plan S3.13 U4a1, D107) on PostgreSQL 17: the LIMIT control type of {@code qc_lot} and {@code qc_measurement}
 * with its CHECKs. Every LIMIT combination the checks must refuse is refused by the named constraint; a NUMERIC or
 * CATEGORICAL row cannot carry the limit columns or {@code KIT_LIMIT}; existing NUMERIC and CATEGORICAL rows are
 * unchanged by the migration on an upgraded database; the new columns have comments. Direct SQL; each test rolls back
 * (the upgrade test uses its own schema, dropped afterwards).
 */
@DataJpaTest
@Import(TestcontainersConfiguration.class)
class QcLimitMigrationIT {

    private static final UUID HAEM_CHEM = SeededDepartments.HAEM_CHEM_ID;
    private static final UUID SEROLOGY = SeededDepartments.SEROLOGY_ID;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private DataSource dataSource;

    private UUID enteredBy;
    private UUID elisa;
    private UUID glucose;
    private UUID ns1;

    private void createFixtures() {
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        String suffix = Long.toString(System.nanoTime(), 36);
        enteredBy = fixtures.user("serology.limit" + suffix);
        elisa = fixtures.qualitativeTest(SEROLOGY, "elisa" + suffix);
        glucose = fixtures.numericTest(HAEM_CHEM, "glucose" + suffix, "mmol/L");
        ns1 = fixtures.qualitativeTest(SEROLOGY, "ns1" + suffix);
    }

    /**
     * The constraints on the shared test database. Its fixtures (a user and three tests) are created inside each test's
     * rolled-back transaction, so nothing is left behind; the upgrade test below runs outside a transaction and so
     * creates no fixtures in the shared schema.
     */
    @Nested
    class Constraints {

        @BeforeEach
        void fixtures() {
            createFixtures();
        }

        // ---- qc_lot ----

        @Test
        void aCompleteLimitLotIsStored() {
            UUID lot = insertLot(Map.of());

            Map<String, Object> row = jdbc.sql("""
                            SELECT control_type, level, control_name, limit_side, limit_value, target_mean, target_sd,
                                   expected_value
                              FROM qc_lot WHERE id = :id
                            """).param("id", lot).query().singleRow();
            assertThat(row)
                    .containsEntry("control_type", "LIMIT")
                    .containsEntry("level", 4)
                    .containsEntry("control_name", "Antigen positive control")
                    .containsEntry("limit_side", "ABOVE")
                    .containsEntry("target_mean", null)
                    .containsEntry("target_sd", null)
                    .containsEntry("expected_value", null);
            assertThat((java.math.BigDecimal) row.get("limit_value")).isEqualByComparingTo("0.900");
        }

        @ParameterizedTest(name = "LIMIT lot without {0}")
        @ValueSource(strings = {"side", "limitValue", "level", "controlName"})
        void aLimitLotNeedsItsLevelNameSideAndLimit(String missing) {
            assertViolates("qc_lot_limit_fields_check", () -> insertLot(nulled(missing)));
        }

        @ParameterizedTest(name = "LIMIT lot with {0} = {1}")
        @CsvSource({"targetMean, 1.0", "targetSd, 0.1", "expectedValue, POS"})
        void aLimitLotHasNoTargetsAndNoExpectedReading(String field, String value) {
            assertViolates("qc_lot_limit_fields_check", () -> insertLot(Map.of(field, value)));
        }

        @Test
        void anUnknownLimitSideIsRejected() {
            assertViolates("qc_lot_limit_side_check", () -> insertLot(Map.of("side", "BETWEEN")));
        }

        @ParameterizedTest(name = "NUMERIC lot with {0}")
        @ValueSource(strings = {"side", "limitValue"})
        void aNumericLotCannotCarryALimit(String field) {
            Map<String, Object> row = new HashMap<>(Map.of(
                    "department",
                    HAEM_CHEM,
                    "test",
                    glucose,
                    "controlType",
                    "NUMERIC",
                    "level",
                    2,
                    "controlName",
                    "",
                    "targetMean",
                    "15.0",
                    "targetSd",
                    "0.4",
                    "side",
                    "",
                    "limitValue",
                    ""));
            row.put(field, field.equals("side") ? "ABOVE" : "0.900");

            assertViolates("qc_lot_limit_fields_check", () -> insertLot(row));
        }

        @ParameterizedTest(name = "CATEGORICAL lot with {0}")
        @ValueSource(strings = {"side", "limitValue"})
        void aCategoricalLotCannotCarryALimit(String field) {
            Map<String, Object> row = new HashMap<>(Map.of(
                    "test",
                    ns1,
                    "controlType",
                    "CATEGORICAL",
                    "level",
                    "",
                    "controlName",
                    "Positive control",
                    "expectedValue",
                    "POS",
                    "side",
                    "",
                    "limitValue",
                    ""));
            row.put(field, field.equals("side") ? "BELOW" : "0.150");

            assertViolates("qc_lot_limit_fields_check", () -> insertLot(row));
        }

        @Test
        void aLimitLotsLevelIsStillOneToNine() {
            assertViolates("qc_lot_level_check", () -> insertLot(Map.of("level", 10)));
        }

        // ---- qc_measurement ----

        @Test
        void anEvaluatedLimitReadingOutsideItsLimitIsStored() {
            UUID lot = insertLot(Map.of());
            UUID run = insertRun();

            UUID reading = insertReading(Map.of("run", run, "lot", lot, "violations", "{KIT_LIMIT}"));

            Map<String, Object> row = jdbc.sql("""
                            SELECT control_type, value_text, z_score, array_to_string(violations, ',') AS violations
                              FROM qc_measurement WHERE id = :id
                            """).param("id", reading).query().singleRow();
            assertThat(row)
                    .containsEntry("control_type", "LIMIT")
                    .containsEntry("value_text", null)
                    .containsEntry("z_score", null)
                    .containsEntry("violations", "KIT_LIMIT");
        }

        @Test
        void anUnevaluatedLimitReadingIsStoredRawAsTheSeedWill() {
            UUID lot = insertLot(Map.of());
            UUID run = insertRun();

            insertReading(Map.of("run", run, "lot", lot, "evaluatedAt", ""));

            assertThat(jdbc.sql("SELECT count(*) FROM qc_measurement WHERE qc_run_id = :run AND evaluated_at IS NULL")
                            .param("run", run)
                            .query(Long.class)
                            .single())
                    .isEqualTo(1L);
        }

        @Test
        void aLimitReadingWithAZScoreIsRejected() {
            UUID lot = insertLot(Map.of());
            UUID run = insertRun();

            assertViolates(
                    "qc_measurement_limit_value_check",
                    () -> insertReading(Map.of("run", run, "lot", lot, "zScore", "-2.0")));
        }

        @Test
        void aLimitReadingWithATextValueIsRejected() {
            UUID lot = insertLot(Map.of());
            UUID run = insertRun();

            assertViolates(
                    "qc_measurement_limit_value_check",
                    () -> insertReading(Map.of("run", run, "lot", lot, "valueText", "POS")));
        }

        @Test
        void aLimitReadingWithOnlyATextValueIsRejected() {
            UUID lot = insertLot(Map.of());
            UUID run = insertRun();

            assertViolates(
                    "qc_measurement_limit_value_check",
                    () -> insertReading(Map.of("run", run, "lot", lot, "valueNumeric", "", "valueText", "POS")));
        }

        @Test
        void aLimitReadingWithoutAValueIsRejected() {
            UUID lot = insertLot(Map.of());
            UUID run = insertRun();

            assertViolates(
                    "qc_measurement_limit_value_check",
                    () -> insertReading(Map.of("run", run, "lot", lot, "valueNumeric", "")));
        }

        @ParameterizedTest(name = "LIMIT reading with {0}")
        @ValueSource(
                strings = {"{1-3s}", "{1-2s}", "{KIT_CONTROL_MISMATCH}", "{KIT_LIMIT,1-3s}", "{kit_limit}", "{NULL}"})
        void aLimitReadingCarriesOnlyKitLimit(String violations) {
            UUID lot = insertLot(Map.of());
            UUID run = insertRun();

            assertViolates(
                    "qc_measurement_violations_check",
                    () -> insertReading(Map.of("run", run, "lot", lot, "violations", violations)));
        }

        @Test
        void aNumericReadingCannotCarryKitLimit() {
            UUID run = insertRun(HAEM_CHEM, glucose);
            UUID lot = insertLot(Map.of(
                    "department",
                    HAEM_CHEM,
                    "test",
                    glucose,
                    "controlType",
                    "NUMERIC",
                    "level",
                    2,
                    "controlName",
                    "",
                    "targetMean",
                    "15.0",
                    "targetSd",
                    "0.4",
                    "side",
                    "",
                    "limitValue",
                    ""));

            assertViolates(
                    "qc_measurement_violations_check",
                    () -> insertReading(Map.of(
                            "department",
                            HAEM_CHEM,
                            "test",
                            glucose,
                            "controlType",
                            "NUMERIC",
                            "run",
                            run,
                            "lot",
                            lot,
                            "valueNumeric",
                            "15.2",
                            "zScore",
                            "0.5",
                            "violations",
                            "{KIT_LIMIT}")));
        }

        @Test
        void aCategoricalReadingCannotCarryKitLimit() {
            UUID run = insertRun(SEROLOGY, ns1);
            UUID lot = insertLot(Map.of(
                    "test",
                    ns1,
                    "controlType",
                    "CATEGORICAL",
                    "level",
                    "",
                    "controlName",
                    "Positive control",
                    "expectedValue",
                    "POS",
                    "side",
                    "",
                    "limitValue",
                    ""));

            assertViolates(
                    "qc_measurement_violations_check",
                    () -> insertReading(Map.of(
                            "test",
                            ns1,
                            "controlType",
                            "CATEGORICAL",
                            "run",
                            run,
                            "lot",
                            lot,
                            "valueNumeric",
                            "",
                            "valueText",
                            "NEG",
                            "violations",
                            "{KIT_LIMIT}")));
        }

        @Test
        void aNumericReadingAgainstALimitLotIsRejected() {
            UUID lot = insertLot(Map.of());
            UUID run = insertRun();

            // A reading that claims to be NUMERIC: its control type doesn't match the lot's.
            assertViolates(
                    "qc_measurement_qc_lot_fk",
                    () -> insertReading(Map.of(
                            "run", run, "lot", lot, "controlType", "NUMERIC", "zScore", "0.5", "violations", "{}")));
        }

        @Test
        void anUnevaluatedLimitReadingWithViolationsIsStillRejected() {
            UUID lot = insertLot(Map.of());
            UUID run = insertRun();

            assertViolates(
                    "qc_measurement_evaluation_check",
                    () -> insertReading(
                            Map.of("run", run, "lot", lot, "evaluatedAt", "", "violations", "{KIT_LIMIT}")));
        }

        // ---- comments ----

        @ParameterizedTest(name = "qc_lot.{0} has a comment")
        @ValueSource(strings = {"limit_side", "limit_value"})
        void theNewColumnsHaveComments(String column) {
            String comment =
                    jdbc.sql("""
                            SELECT col_description('qc_lot'::regclass, a.attnum)
                              FROM pg_attribute a
                             WHERE a.attrelid = 'qc_lot'::regclass AND a.attname = :column
                            """).param("column", column).query(String.class).single();

            assertThat(comment).isNotBlank().contains("LIMIT");
        }

        @Test
        void theControlTypeCommentsNameLimit() {
            List<String> comments = jdbc.sql("""
                            SELECT col_description(a.attrelid, a.attnum)
                              FROM pg_attribute a
                             WHERE a.attrelid IN ('qc_lot'::regclass, 'qc_measurement'::regclass)
                               AND a.attname = 'control_type'
                            """).query(String.class).list();

            assertThat(comments)
                    .hasSize(2)
                    .allSatisfy(comment -> assertThat(comment)
                            .contains("NUMERIC")
                            .contains("CATEGORICAL")
                            .contains("LIMIT"));
        }
    }

    // ---- an upgraded database: existing rows are unaffected ----

    /**
     * V1-V30 applied, a NUMERIC and a CATEGORICAL lot with evaluated readings stored, then V31: every existing lot,
     * run and reading is unchanged (column by column, versions included), and the lots' new limit columns are NULL.
     */
    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void v31LeavesExistingNumericAndCategoricalRowsUnchanged() {
        String schema = "v31_upgrade_" + Long.toString(System.nanoTime(), 36);
        try {
            flyway(schema, "30").migrate();
            seedUpgradeRows(schema);
            List<String> lotsBefore = rows(schema, "qc_lot");
            List<String> runsBefore = rows(schema, "qc_run");
            List<String> readingsBefore = rows(schema, "qc_measurement");
            assertThat(lotsBefore).hasSize(2);
            assertThat(readingsBefore).hasSize(2);

            flyway(schema, "31").migrate();

            assertThat(jdbc.sql("SELECT (to_jsonb(l) - 'limit_side' - 'limit_value')::text FROM " + schema
                                    + ".qc_lot l ORDER BY id")
                            .query(String.class)
                            .list())
                    .isEqualTo(lotsBefore);
            assertThat(jdbc.sql("SELECT count(*) FROM " + schema
                                    + ".qc_lot WHERE limit_side IS NULL AND limit_value IS NULL")
                            .query(Long.class)
                            .single())
                    .isEqualTo(2L);
            assertThat(rows(schema, "qc_run")).isEqualTo(runsBefore);
            assertThat(rows(schema, "qc_measurement")).isEqualTo(readingsBefore);
        } finally {
            jdbc.sql("DROP SCHEMA IF EXISTS " + schema + " CASCADE").update();
        }
    }

    private void seedUpgradeRows(String schema) {
        UUID user = UUID.randomUUID();
        jdbc.sql("INSERT INTO " + schema + ".app_user (id, username, password_hash, display_name, enabled, created_at)"
                        + " VALUES (:id, 'serology.upgrade', :hash, 'Synthetic test user', true, now())")
                .param("id", user)
                .param("hash", "$2a$10$" + "a".repeat(53))
                .update();
        UUID numericTest = UUID.randomUUID();
        UUID kitTest = UUID.randomUUID();
        jdbc.sql("INSERT INTO " + schema + ".test_definition (id, department_id, code, name, result_type, unit,"
                        + " display_decimals) VALUES (:id, :department, 'glucose', 'Synthetic glucose', 'NUMERIC',"
                        + " 'mmol/L', 1)")
                .param("id", numericTest)
                .param("department", HAEM_CHEM)
                .update();
        jdbc.sql("INSERT INTO " + schema + ".test_definition (id, department_id, code, name, result_type)"
                        + " VALUES (:id, :department, 'dengue_ns1', 'Synthetic dengue NS1', 'QUALITATIVE')")
                .param("id", kitTest)
                .param("department", SEROLOGY)
                .update();
        UUID numericLot = UUID.randomUUID();
        UUID kitLot = UUID.randomUUID();
        jdbc.sql("INSERT INTO " + schema + ".qc_lot (id, department_id, test_definition_id, control_type, level,"
                        + " lot_no, target_mean, target_sd, valid_from) VALUES (:id, :department, :test, 'NUMERIC', 2,"
                        + " 'GLU-L2-2611', 15.0, 0.4, '2026-08-01T00:00:00Z')")
                .param("id", numericLot)
                .param("department", HAEM_CHEM)
                .param("test", numericTest)
                .update();
        jdbc.sql("INSERT INTO " + schema + ".qc_lot (id, department_id, test_definition_id, control_type,"
                        + " control_name, lot_no, expected_value, valid_from) VALUES (:id, :department, :test,"
                        + " 'CATEGORICAL', 'Positive control', 'NS1-PC-2611', 'POS', '2026-08-01T00:00:00Z')")
                .param("id", kitLot)
                .param("department", SEROLOGY)
                .param("test", kitTest)
                .update();
        UUID numericRun = upgradeRun(schema, HAEM_CHEM, numericTest);
        UUID kitRun = upgradeRun(schema, SEROLOGY, kitTest);
        jdbc.sql("INSERT INTO " + schema + ".qc_measurement (id, department_id, test_definition_id, control_type,"
                        + " qc_run_id, qc_lot_id, value_numeric, measured_at, z_score, violations, evaluated_at,"
                        + " entered_by) VALUES (:id, :department, :test, 'NUMERIC', :run, :lot, 16.36,"
                        + " '2026-11-16T12:00:00Z', 3.4, '{1-2s,1-3s}', '2026-11-16T12:01:00Z', :user)")
                .param("id", UUID.randomUUID())
                .param("department", HAEM_CHEM)
                .param("test", numericTest)
                .param("run", numericRun)
                .param("lot", numericLot)
                .param("user", user)
                .update();
        jdbc.sql("INSERT INTO " + schema + ".qc_measurement (id, department_id, test_definition_id, control_type,"
                        + " qc_run_id, qc_lot_id, value_text, measured_at, violations, evaluated_at, entered_by)"
                        + " VALUES (:id, :department, :test, 'CATEGORICAL', :run, :lot, 'NEG',"
                        + " '2026-11-16T12:00:00Z', '{KIT_CONTROL_MISMATCH}', '2026-11-16T12:01:00Z', :user)")
                .param("id", UUID.randomUUID())
                .param("department", SEROLOGY)
                .param("test", kitTest)
                .param("run", kitRun)
                .param("lot", kitLot)
                .param("user", user)
                .update();
    }

    private UUID upgradeRun(String schema, UUID department, UUID test) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO " + schema + ".qc_run (id, department_id, test_definition_id, run_at, status)"
                        + " VALUES (:id, :department, :test, '2026-11-16T12:00:00Z', 'REJECTED')")
                .param("id", id)
                .param("department", department)
                .param("test", test)
                .update();
        return id;
    }

    /** Every row of the table as JSON text, in id order. */
    private List<String> rows(String schema, String table) {
        return jdbc.sql("SELECT to_jsonb(t)::text FROM " + schema + "." + table + " t ORDER BY id")
                .query(String.class)
                .list();
    }

    private Flyway flyway(String schema, String target) {
        return Flyway.configure()
                .dataSource(dataSource)
                .schemas(schema)
                .locations("classpath:db/migration")
                .target(target)
                .load();
    }

    // ---- SQL helpers ----

    /** The default LIMIT lot row with {@code key} set to NULL. */
    private static Map<String, Object> nulled(String key) {
        Map<String, Object> row = new HashMap<>();
        row.put(key, "");
        return row;
    }

    /**
     * Inserts a lot by SQL: a valid LIMIT lot of the Serology ELISA test (level 4, "Antigen positive control", ABOVE
     * 0.900) unless overridden. Keys: department, test, controlType, level, controlName, side, limitValue,
     * targetMean, targetSd, expectedValue ("" for NULL).
     */
    private UUID insertLot(Map<String, Object> overrides) {
        Map<String, Object> row = new HashMap<>();
        row.put("department", SEROLOGY);
        row.put("test", elisa);
        row.put("controlType", "LIMIT");
        row.put("level", 4);
        row.put("controlName", "Antigen positive control");
        row.put("side", "ABOVE");
        row.put("limitValue", "0.900");
        row.put("targetMean", "");
        row.put("targetSd", "");
        row.put("expectedValue", "");
        row.putAll(overrides);
        row.replaceAll((key, value) -> "".equals(value) ? null : value);
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, level, control_name,
                                            lot_no, target_mean, target_sd, expected_value, limit_side, limit_value,
                                            valid_from)
                        VALUES (:id, :department, :test, :controlType, CAST(CAST(:level AS text) AS smallint),
                                CAST(:controlName AS text), 'HIVE-2611', CAST(:targetMean AS numeric),
                                CAST(:targetSd AS numeric), CAST(:expectedValue AS text), CAST(:side AS text),
                                CAST(:limitValue AS numeric), now())
                        """).param("id", id).params(row).update();
        return id;
    }

    private UUID insertRun() {
        return insertRun(SEROLOGY, elisa);
    }

    private UUID insertRun(UUID department, UUID test) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_run (id, department_id, test_definition_id, run_at, status)
                        VALUES (:id, :department, :test, now(), 'REJECTED')
                        """)
                .param("id", id)
                .param("department", department)
                .param("test", test)
                .update();
        return id;
    }

    /**
     * Inserts a reading by SQL: a valid, evaluated LIMIT reading of the ELISA test (0.840, no z-score, no rules)
     * unless overridden. Keys: department, test, controlType, run, lot, valueNumeric / valueText / zScore /
     * evaluatedAt (text, "" for NULL), violations (array literal). "run" and "lot" are required.
     */
    private UUID insertReading(Map<String, Object> overrides) {
        Map<String, Object> row = new HashMap<>();
        row.put("department", SEROLOGY);
        row.put("test", elisa);
        row.put("controlType", "LIMIT");
        row.put("valueNumeric", "0.840");
        row.put("valueText", "");
        row.put("zScore", "");
        row.put("violations", "{}");
        row.put("evaluatedAt", "2026-11-17T06:00:00Z");
        row.put("enteredBy", enteredBy);
        row.putAll(overrides);
        for (String key : List.of("valueNumeric", "valueText", "zScore", "evaluatedAt")) {
            if ("".equals(row.get(key))) {
                row.put(key, null);
            }
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_measurement (id, department_id, test_definition_id, control_type, qc_run_id,
                                                    qc_lot_id, value_numeric, value_text, measured_at, z_score,
                                                    violations, evaluated_at, entered_by)
                        VALUES (:id, :department, :test, :controlType, :run, :lot, CAST(:valueNumeric AS numeric),
                                CAST(:valueText AS text), now(), CAST(:zScore AS numeric), CAST(:violations AS text[]),
                                CAST(:evaluatedAt AS timestamptz), :enteredBy)
                        """).param("id", id).params(row).update();
        return id;
    }
}
