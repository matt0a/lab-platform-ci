package gy.gov.moh.nphrl.labplatform.config.internal;

import static gy.gov.moh.nphrl.labplatform.ConstraintAssertions.assertViolates;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.WithSystemScope;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.shared.internal.ExactDecimalJsonFormatMapper;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.type.format.FormatMapper;
import org.hibernate.type.format.jackson.Jackson3JsonFormatMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Repository slice tests for the config module on PostgreSQL 17 (V2 + V4): save/reload of every entity, the
 * jsonb round trip through Hibernate's Jackson 3 format mapper, and the unique, check and (composite) foreign
 * key constraints that keep tests and schemas inside their own department. Each test rolls back.
 */
@WithSystemScope
@DataJpaTest
@Import(TestcontainersConfiguration.class)
class ConfigRepositoriesIT {

    private static final String CHECKSUM = "a".repeat(64);
    private static final Instant LOADED_AT = Instant.parse("2026-11-17T12:00:00Z");

    /** Exact decimals, as the jsonb columns return them (S1.8 review). */
    private static final JsonMapper JSON = gy.gov.moh.nphrl.labplatform.shared.ExactJson.mapper();

    /** A small but realistic schema: nested objects, arrays, numbers, x- keywords and non-ASCII text. */
    private static final JsonNode SCHEMA = JSON.readTree("""
            {
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "$id": "nphrl:haem-chem/glucose/v1",
              "type": "object",
              "additionalProperties": false,
              "required": ["value"],
              "properties": {
                "value": {
                  "type": "number", "title": "Glucose (mmol/L)", "minimum": 0.5, "maximum": 50,
                  "x-unit": "mmol/L", "x-decimals": 1,
                  "x-reference-range": {"low": 3.9, "high": 6.1},
                  "x-critical-range": {"low": 2.5, "high": 25.0}
                },
                "comment": {"type": "string", "title": "Comment", "description": "Notes – µmol/L ×10⁹", "maxLength": 500}
              }
            }
            """);

    private static final JsonNode UI = JSON.readTree("""
            {"version": 1,
             "layout": [{"type": "section", "title": "Result", "fields": ["value"]},
                        {"type": "section", "title": "Notes", "fields": ["comment"]}],
             "widgets": {"value": "number", "comment": "textarea"}}
            """);

    @Autowired
    private DepartmentRepository departments;

    @Autowired
    private TestDefinitionRepository tests;

    @Autowired
    private FormSchemaRepository schemas;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcClient jdbc;

    private UUID haemChem;
    private UUID serology;

    @BeforeEach
    void seededDepartments() {
        haemChem = SeededDepartments.HAEM_CHEM_ID;
        serology = SeededDepartments.SEROLOGY_ID;
    }

    // ---- save and reload ----

    @Test
    void v4SeedsBothDepartmentsWithTheirFixedIds() {
        Department haem =
                departments.findByCode(SeededDepartments.HAEM_CHEM_CODE).orElseThrow();
        Department sero =
                departments.findByCode(SeededDepartments.SEROLOGY_CODE).orElseThrow();

        assertThat(haem.getId()).isEqualTo(haemChem);
        assertThat(haem.getName()).isEqualTo("Haematology/Chemistry");
        assertThat(haem.getSensitivity()).isEqualTo(Sensitivity.STANDARD);
        assertThat(sero.getId()).isEqualTo(serology);
        assertThat(sero.getName()).isEqualTo("Serology");
        assertThat(haem.isRestricted())
                .as("V23: the seeded departments are not restricted")
                .isFalse();
        assertThat(sero.isRestricted()).isFalse();
        Department micro = departments.findByCode(SeededDepartments.MICRO_CODE).orElseThrow();
        assertThat(micro.getId()).as("V26").isEqualTo(SeededDepartments.MICRO_ID);
        assertThat(micro.getName()).isEqualTo("Microbiology");
        assertThat(micro.isRestricted())
                .as("V26: Microbiology is restricted (D54)")
                .isTrue();
        assertThat(departments.count()).isEqualTo(3);
    }

    @Test
    void departmentIsSavedWithAUuidV7AndReloaded() {
        Department saved = departments.saveAndFlush(
                new Department("microbiology", "Microbiology", Sensitivity.SENSITIVE, true, false));
        entityManager.clear();

        Department reloaded = departments.findById(saved.getId()).orElseThrow();
        assertThat(reloaded.getId().version()).isEqualTo(7);
        assertThat(reloaded.getCode()).isEqualTo("microbiology");
        assertThat(reloaded.getSensitivity()).isEqualTo(Sensitivity.SENSITIVE);
        assertThat(reloaded.isRestricted()).isTrue();
        assertThat(reloaded.isSealed()).isFalse();
        assertThat(reloaded.getVersion()).isZero();
    }

    @Test
    void departmentUpdateIncrementsItsOptimisticLockVersion() {
        Department haem = departments.findById(haemChem).orElseThrow();
        long before = haem.getVersion();

        haem.update("Haematology and Chemistry", Sensitivity.STANDARD, false, false, false);
        departments.saveAndFlush(haem);
        entityManager.clear();

        assertThat(departments.findById(haemChem).orElseThrow().getVersion()).isEqualTo(before + 1);
    }

    @Test
    void numericAndQualitativeTestDefinitionsAreSavedAndReloaded() {
        TestDefinition glucose =
                tests.saveAndFlush(TestDefinition.numeric(haemChem, "glucose", "Glucose", "mmol/L", 1));
        TestDefinition ns1 =
                tests.saveAndFlush(TestDefinition.qualitative(serology, "dengue_ns1", "Dengue NS1 antigen"));
        entityManager.clear();

        TestDefinition reloadedGlucose =
                tests.findByDepartmentIdAndCode(haemChem, "glucose").orElseThrow();
        assertThat(reloadedGlucose.getId()).isEqualTo(glucose.getId());
        assertThat(reloadedGlucose.getId().version()).isEqualTo(7);
        assertThat(reloadedGlucose.getResultType()).isEqualTo(ResultType.NUMERIC);
        assertThat(reloadedGlucose.getUnit()).isEqualTo("mmol/L");
        assertThat(reloadedGlucose.getDisplayDecimals()).isEqualTo(1);
        assertThat(reloadedGlucose.getCurrentFormSchemaId()).isNull();

        TestDefinition reloadedNs1 = tests.findById(ns1.getId()).orElseThrow();
        assertThat(reloadedNs1.getDepartmentId()).isEqualTo(serology);
        assertThat(reloadedNs1.getResultType()).isEqualTo(ResultType.QUALITATIVE);
        assertThat(reloadedNs1.getUnit()).isNull();
        assertThat(reloadedNs1.getDisplayDecimals()).isNull();

        // The department's tests only: the serology test is not listed under haem-chem.
        assertThat(tests.findByDepartmentIdOrderByCode(haemChem))
                .extracting(TestDefinition::getCode)
                .containsExactly("glucose");
    }

    @Test
    void formSchemaJsonbRoundTripsThroughTheDatabase() {
        TestDefinition glucose =
                tests.saveAndFlush(TestDefinition.numeric(haemChem, "glucose", "Glucose", "mmol/L", 1));
        FormSchema saved = schemas.saveAndFlush(new FormSchema(glucose, 1, SCHEMA, UI, CHECKSUM, LOADED_AT));
        entityManager.clear();

        FormSchema reloaded =
                schemas.findByTestDefinitionIdAndVersion(glucose.getId(), 1).orElseThrow();
        assertThat(reloaded.getId()).isEqualTo(saved.getId());
        assertThat(reloaded.getId().version()).isEqualTo(7);
        assertThat(reloaded.getDepartmentId()).isEqualTo(haemChem);
        assertThat(reloaded.getSchema()).isEqualTo(SCHEMA);
        assertThat(reloaded.getUi()).isEqualTo(UI);
        assertThat(reloaded.getChecksum()).isEqualTo(CHECKSUM);
        assertThat(reloaded.getCreatedAt()).isEqualTo(LOADED_AT);

        // Stored as real jsonb objects (queryable), not as JSON strings.
        String criticalLow =
                jdbc.sql("""
                        SELECT schema -> 'properties' -> 'value' -> 'x-critical-range' ->> 'low'
                          FROM form_schema WHERE id = :id
                        """).param("id", saved.getId()).query(String.class).single();
        assertThat(criticalLow).isEqualTo("2.5");
        String uiType = jdbc.sql("SELECT jsonb_typeof(ui) FROM form_schema WHERE id = :id")
                .param("id", saved.getId())
                .query(String.class)
                .single();
        assertThat(uiType).isEqualTo("object");
    }

    /** The application's exact-decimal wrapper around Hibernate's Jackson 3 mapper (never Jackson 2, never doubles). */
    @Test
    void hibernateUsesTheExactDecimalJackson3JsonFormatMapper() throws Exception {
        SessionFactoryImplementor sessionFactory =
                entityManager.getEntityManagerFactory().unwrap(SessionFactoryImplementor.class);
        FormatMapper mapper = sessionFactory.getSessionFactoryOptions().getJsonFormatMapper();

        assertThat(mapper).isInstanceOf(ExactDecimalJsonFormatMapper.class);
        java.lang.reflect.Field delegate = ExactDecimalJsonFormatMapper.class.getDeclaredField("delegate");
        delegate.setAccessible(true);
        assertThat(delegate.get(mapper)).isInstanceOf(Jackson3JsonFormatMapper.class);
    }

    /** A decimal with more digits than a double holds survives the jsonb round trip exactly. */
    @Test
    void decimalsInJsonbRoundTripExactly() {
        TestDefinition glucose =
                tests.saveAndFlush(TestDefinition.numeric(haemChem, "glucose", "Glucose", "mmol/L", 1));
        ObjectNode schema = (ObjectNode) SCHEMA.deepCopy();
        schema.put("x-illustrative", "exact decimals");
        ((ObjectNode) schema.at("/properties/value"))
                .put("minimum", new java.math.BigDecimal("0.100000000000000000001"));
        FormSchema saved = schemas.saveAndFlush(new FormSchema(glucose, 1, schema, UI, CHECKSUM, LOADED_AT));
        entityManager.clear();

        JsonNode reloaded = schemas.findById(saved.getId()).orElseThrow().getSchema();

        assertThat(reloaded.at("/properties/value/minimum").decimalValue())
                .isEqualTo(new java.math.BigDecimal("0.100000000000000000001"));
    }

    @Test
    void formSchemaGettersReturnDefensiveCopies() {
        TestDefinition glucose =
                tests.saveAndFlush(TestDefinition.numeric(haemChem, "glucose", "Glucose", "mmol/L", 1));
        FormSchema saved = schemas.saveAndFlush(new FormSchema(glucose, 1, SCHEMA, UI, CHECKSUM, LOADED_AT));

        ((tools.jackson.databind.node.ObjectNode) saved.getSchema()).put("title", "tampered");
        schemas.flush();
        entityManager.clear();

        assertThat(schemas.findById(saved.getId()).orElseThrow().getSchema()).isEqualTo(SCHEMA);
    }

    @Test
    void publishedFormSchemaIsNeverUpdatedEvenIfManagedStateChanges() throws Exception {
        TestDefinition glucose =
                tests.saveAndFlush(TestDefinition.numeric(haemChem, "glucose", "Glucose", "mmol/L", 1));
        FormSchema managed = schemas.saveAndFlush(new FormSchema(glucose, 1, SCHEMA, UI, CHECKSUM, LOADED_AT));

        // Bypass the defensive getters and change the managed entity's mapped state directly. It must never
        // reach the database: FormSchema has two guards (@Immutable and updatable = false on every column).
        // Mutation-checked 17 Nov 2026: removing both makes this test fail; either one alone keeps it green.
        java.lang.reflect.Field schemaField = FormSchema.class.getDeclaredField("schema");
        schemaField.setAccessible(true);
        schemaField.set(managed, JsonMapper.builder().build().readTree("{\"title\":\"tampered\"}"));
        schemas.flush();
        entityManager.clear();

        assertThat(schemas.findById(managed.getId()).orElseThrow().getSchema()).isEqualTo(SCHEMA);
    }

    @Test
    void anUnsavedSchemaCannotBecomeCurrentAndThePointerIsKept() {
        TestDefinition glucose =
                tests.saveAndFlush(TestDefinition.numeric(haemChem, "glucose", "Glucose", "mmol/L", 1));
        FormSchema v1 = schemas.saveAndFlush(new FormSchema(glucose, 1, SCHEMA, UI, CHECKSUM, LOADED_AT));
        glucose.useFormSchema(v1);
        FormSchema unsavedV2 = new FormSchema(glucose, 2, SCHEMA, UI, CHECKSUM, LOADED_AT);

        assertThatThrownBy(() -> glucose.useFormSchema(unsavedV2))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("save the form schema");
        assertThat(glucose.getCurrentFormSchemaId()).isEqualTo(v1.getId());
    }

    @Test
    void currentFormSchemaPointsAtAVersionOfTheSameTest() {
        TestDefinition glucose =
                tests.saveAndFlush(TestDefinition.numeric(haemChem, "glucose", "Glucose", "mmol/L", 1));
        FormSchema v1 = schemas.saveAndFlush(new FormSchema(glucose, 1, SCHEMA, UI, CHECKSUM, LOADED_AT));
        long versionBefore = glucose.getVersion();

        glucose.useFormSchema(v1);
        tests.saveAndFlush(glucose);
        entityManager.clear();

        TestDefinition reloaded = tests.findById(glucose.getId()).orElseThrow();
        assertThat(reloaded.getCurrentFormSchemaId()).isEqualTo(v1.getId());
        assertThat(reloaded.getVersion()).isEqualTo(versionBefore + 1);
    }

    @Test
    void sameSchemaVersionNumberMayExistForTwoDifferentTests() {
        TestDefinition glucose =
                tests.saveAndFlush(TestDefinition.numeric(haemChem, "glucose", "Glucose", "mmol/L", 1));
        TestDefinition wbc =
                tests.saveAndFlush(TestDefinition.numeric(haemChem, "wbc", "White cell count", "10^9/L", 1));

        schemas.saveAndFlush(new FormSchema(glucose, 1, SCHEMA, UI, CHECKSUM, LOADED_AT));
        schemas.saveAndFlush(new FormSchema(wbc, 1, SCHEMA, UI, CHECKSUM, LOADED_AT));

        assertThat(schemas.count()).isEqualTo(2);
    }

    // ---- constraints ----

    @Test
    void duplicateSchemaVersionForTheSameTestIsRejected() {
        TestDefinition glucose =
                tests.saveAndFlush(TestDefinition.numeric(haemChem, "glucose", "Glucose", "mmol/L", 1));
        schemas.saveAndFlush(new FormSchema(glucose, 1, SCHEMA, UI, CHECKSUM, LOADED_AT));

        assertViolates(
                "form_schema_test_version_key",
                () -> schemas.saveAndFlush(new FormSchema(glucose, 1, SCHEMA, UI, "b".repeat(64), LOADED_AT)));
    }

    @Test
    void testDefinitionForANonExistentDepartmentIsRejected() {
        assertViolates(
                "test_definition_department_fk",
                () -> tests.saveAndFlush(TestDefinition.numeric(UUID.randomUUID(), "glucose", "Glucose", "mmol/L", 1)));
    }

    @Test
    void duplicateTestCodeWithinADepartmentIsRejectedButAllowedAcrossDepartments() {
        tests.saveAndFlush(TestDefinition.qualitative(serology, "hiv_screen", "HIV screen"));
        tests.saveAndFlush(TestDefinition.qualitative(haemChem, "hiv_screen", "HIV screen"));

        assertViolates(
                "test_definition_department_code_key",
                () -> tests.saveAndFlush(TestDefinition.qualitative(serology, "hiv_screen", "HIV screen again")));
    }

    @Test
    void formSchemaWithADifferentDepartmentThanItsTestIsRejected() {
        TestDefinition glucose =
                tests.saveAndFlush(TestDefinition.numeric(haemChem, "glucose", "Glucose", "mmol/L", 1));

        assertViolates(
                "form_schema_test_definition_fk",
                () -> insertSchemaSql(UUID.randomUUID(), serology, glucose.getId(), 1, "{}", CHECKSUM));
    }

    @Test
    void currentFormSchemaOfAnotherTestIsRejected() {
        TestDefinition glucose =
                tests.saveAndFlush(TestDefinition.numeric(haemChem, "glucose", "Glucose", "mmol/L", 1));
        TestDefinition wbc =
                tests.saveAndFlush(TestDefinition.numeric(haemChem, "wbc", "White cell count", "10^9/L", 1));
        FormSchema wbcV1 = schemas.saveAndFlush(new FormSchema(wbc, 1, SCHEMA, UI, CHECKSUM, LOADED_AT));

        assertThatThrownBy(() -> glucose.useFormSchema(wbcV1)).isInstanceOf(IllegalArgumentException.class);
        assertViolates(
                "test_definition_current_form_schema_fk",
                () -> jdbc.sql("UPDATE test_definition SET current_form_schema_id = :schema WHERE id = :test")
                        .param("schema", wbcV1.getId())
                        .param("test", glucose.getId())
                        .update());
    }

    @Test
    void schemaVersionMustBePositiveAndChecksumASha256() {
        TestDefinition glucose =
                tests.saveAndFlush(TestDefinition.numeric(haemChem, "glucose", "Glucose", "mmol/L", 1));

        assertViolates(
                "form_schema_version_check",
                () -> insertSchemaSql(UUID.randomUUID(), haemChem, glucose.getId(), 0, "{}", CHECKSUM));
        assertThatThrownBy(() -> new FormSchema(glucose, 1, SCHEMA, UI, "NOT-A-HASH", LOADED_AT))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void checksumMustBeLowercaseHexSha256() {
        TestDefinition glucose =
                tests.saveAndFlush(TestDefinition.numeric(haemChem, "glucose", "Glucose", "mmol/L", 1));

        assertViolates(
                "form_schema_checksum_format_check",
                () -> insertSchemaSql(UUID.randomUUID(), haemChem, glucose.getId(), 1, "{}", "A".repeat(64)));
    }

    @Test
    void schemaMustBeAJsonObject() {
        TestDefinition glucose =
                tests.saveAndFlush(TestDefinition.numeric(haemChem, "glucose", "Glucose", "mmol/L", 1));

        assertViolates(
                "form_schema_schema_object_check",
                () -> insertSchemaSql(UUID.randomUUID(), haemChem, glucose.getId(), 1, "[1, 2]", CHECKSUM));
    }

    @Test
    void qualitativeTestsHaveNoUnitAndNumericTestsNeedDisplayDecimals() {
        assertViolates(
                "test_definition_numeric_fields_check",
                () -> insertTestSql(serology, "dengue_ns1", "QUALITATIVE", "ratio", null));
    }

    @Test
    void numericTestWithoutDisplayDecimalsIsRejected() {
        assertViolates(
                "test_definition_numeric_fields_check",
                () -> insertTestSql(haemChem, "glucose", "NUMERIC", "mmol/L", null));
    }

    @Test
    void unknownResultTypeIsRejected() {
        assertViolates(
                "test_definition_result_type_check", () -> insertTestSql(haemChem, "glucose", "TEXT", null, null));
    }

    @Test
    void testCodeMustBeLowercaseSnakeOrKebab() {
        assertViolates(
                "test_definition_code_format_check", () -> insertTestSql(haemChem, "Glucose Test", "NUMERIC", null, 1));
    }

    @Test
    void departmentCodeAndSensitivityAreChecked() {
        assertViolates(
                "department_code_format_check",
                () -> departments.saveAndFlush(
                        new Department("Haem Chem", "Haem/Chem", Sensitivity.STANDARD, false, false)));
    }

    @Test
    void unknownSensitivityIsRejected() {
        assertViolates(
                "department_sensitivity_check",
                () -> jdbc.sql("INSERT INTO department"
                                + " (id, code, name, sensitivity, restricted, sealed, identified_view)"
                                + " VALUES (:id, 'hla', 'HLA', 'secret', false, false, false)")
                        .param("id", UUID.randomUUID())
                        .update());
    }

    /** V23 drops the default after filling the existing rows: every new department states whether it is restricted. */
    @Test
    void aDepartmentWithoutTheRestrictedFlagIsRejected() {
        // PostgreSQL names the column of a NOT NULL violation: null value in column "restricted".
        assertViolates(
                "restricted",
                () -> jdbc.sql("INSERT INTO department (id, code, name, sensitivity)"
                                + " VALUES (:id, 'hla', 'HLA', 'SENSITIVE')")
                        .param("id", UUID.randomUUID())
                        .update());
    }

    /**
     * Migration add_department_sealed drops the default after filling the existing rows: every new department states
     * whether it is sealed.
     */
    @Test
    void aDepartmentWithoutTheSealedFlagIsRejected() {
        // PostgreSQL names the column of a NOT NULL violation: null value in column "sealed".
        assertViolates(
                "sealed",
                () -> jdbc.sql("INSERT INTO department (id, code, name, sensitivity, restricted)"
                                + " VALUES (:id, 'hla', 'HLA', 'SENSITIVE', true)")
                        .param("id", UUID.randomUUID())
                        .update());
    }

    /**
     * Migration add_department_sealed: a sealed department is also restricted. The entity refuses it first (no
     * database call); the violation comes last, because it aborts this test's transaction.
     */
    @Test
    void aSealedDepartmentMustBeRestricted() {
        assertThatThrownBy(() -> new Department("hla", "HLA", Sensitivity.SENSITIVE, false, true))
                .as("the entity refuses it before the database does")
                .isInstanceOf(IllegalArgumentException.class);
        assertViolates(
                "department_sealed_is_restricted",
                () -> jdbc.sql("INSERT INTO department"
                                + " (id, code, name, sensitivity, restricted, sealed, identified_view)"
                                + " VALUES (:id, 'hla', 'HLA', 'SENSITIVE', false, true, false)")
                        .param("id", UUID.randomUUID())
                        .update());
    }

    /**
     * The identified-view migration (working name M3.8) drops its default after filling the existing rows: every new
     * department states whether the identified view is switched on.
     */
    @Test
    void aDepartmentWithoutTheIdentifiedViewFlagIsRejected() {
        // PostgreSQL names the column of a NOT NULL violation: null value in column "identified_view".
        assertViolates(
                "identified_view",
                () -> jdbc.sql("INSERT INTO department (id, code, name, sensitivity, restricted, sealed)"
                                + " VALUES (:id, 'hla', 'HLA', 'SENSITIVE', false, false)")
                        .param("id", UUID.randomUUID())
                        .update());
    }

    /** M3.8: the flag is saved and reloaded; the seeded departments have it off (the migration's fill). */
    @Test
    void theIdentifiedViewFlagIsSavedAndReloadedAndOffForTheSeededDepartments() {
        Department saved = departments.saveAndFlush(
                new Department("identtest", "Identified fixture", Sensitivity.SENSITIVE, false, false, true));
        entityManager.clear();

        assertThat(departments.findById(saved.getId()).orElseThrow().isIdentifiedView())
                .isTrue();
        assertThat(departments
                        .findByCode(SeededDepartments.HAEM_CHEM_CODE)
                        .orElseThrow()
                        .isIdentifiedView())
                .isFalse();
        assertThat(departments
                        .findByCode(SeededDepartments.SEROLOGY_CODE)
                        .orElseThrow()
                        .isIdentifiedView())
                .isFalse();
        assertThat(departments
                        .findByCode(SeededDepartments.MICRO_CODE)
                        .orElseThrow()
                        .isIdentifiedView())
                .isFalse();
    }

    /** The positive control of the case above, in its own transaction: a sealed, restricted department is saved. */
    @Test
    void aSealedRestrictedDepartmentIsSavedAndReloaded() {
        Department sealed = departments.saveAndFlush(new Department("hla", "HLA", Sensitivity.SENSITIVE, true, true));
        entityManager.clear();

        Department reloaded = departments.findById(sealed.getId()).orElseThrow();
        assertThat(reloaded.isRestricted()).isTrue();
        assertThat(reloaded.isSealed()).isTrue();
    }

    @Test
    void duplicateDepartmentCodeIsRejected() {
        assertViolates(
                "department_code_key",
                () -> departments.saveAndFlush(
                        new Department("serology", "Serology again", Sensitivity.STANDARD, false, false)));
    }

    @Test
    void departmentWithTestsCannotBeDeleted() {
        tests.saveAndFlush(TestDefinition.qualitative(serology, "dengue_ns1", "Dengue NS1 antigen"));

        assertViolates(
                "test_definition_department_fk",
                () -> jdbc.sql("DELETE FROM department WHERE id = :id")
                        .param("id", serology)
                        .update());
    }

    @Test
    void testWithSchemasCannotBeDeleted() {
        TestDefinition glucose =
                tests.saveAndFlush(TestDefinition.numeric(haemChem, "glucose", "Glucose", "mmol/L", 1));
        schemas.saveAndFlush(new FormSchema(glucose, 1, SCHEMA, UI, CHECKSUM, LOADED_AT));

        assertViolates(
                "form_schema_test_definition_fk",
                () -> jdbc.sql("DELETE FROM test_definition WHERE id = :id")
                        .param("id", glucose.getId())
                        .update());
    }

    @Test
    void entityFactoriesRejectInvalidValuesBeforeTheDatabase() {
        assertThatThrownBy(() -> TestDefinition.numeric(haemChem, "glucose", "Glucose", "mmol/L", 7))
                .isInstanceOf(IllegalArgumentException.class);
        TestDefinition unsaved = TestDefinition.numeric(haemChem, "glucose", "Glucose", "mmol/L", 1);
        assertThatThrownBy(() -> new FormSchema(unsaved, 1, SCHEMA, UI, CHECKSUM, LOADED_AT))
                .isInstanceOf(NullPointerException.class);
        TestDefinition saved = tests.saveAndFlush(unsaved);
        assertThatThrownBy(() -> new FormSchema(saved, 0, SCHEMA, UI, CHECKSUM, LOADED_AT))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FormSchema(saved, 1, JSON.readTree("[]"), UI, CHECKSUM, LOADED_AT))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private void insertSchemaSql(
            UUID id, UUID departmentId, UUID testDefinitionId, int version, String schemaJson, String checksum) {
        jdbc.sql("""
                        INSERT INTO form_schema
                            (id, department_id, test_definition_id, version, schema, ui, checksum, created_at)
                        VALUES (:id, :department, :test, :version, CAST(:schema AS jsonb), '{}'::jsonb, :checksum, now())
                        """)
                .param("id", id)
                .param("department", departmentId)
                .param("test", testDefinitionId)
                .param("version", version)
                .param("schema", schemaJson)
                .param("checksum", checksum)
                .update();
    }

    private void insertTestSql(UUID departmentId, String code, String resultType, String unit, Integer decimals) {
        jdbc.sql("""
                        INSERT INTO test_definition (id, department_id, code, name, result_type, unit, display_decimals)
                        VALUES (:id, :department, :code, 'Synthetic test', :resultType, :unit, CAST(:decimals AS smallint))
                        """)
                .param("id", UUID.randomUUID())
                .param("department", departmentId)
                .param("code", code)
                .param("resultType", resultType)
                .param("unit", unit)
                .param("decimals", decimals)
                .update();
    }
}
