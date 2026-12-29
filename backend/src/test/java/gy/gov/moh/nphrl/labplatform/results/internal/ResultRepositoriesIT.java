package gy.gov.moh.nphrl.labplatform.results.internal;

import static gy.gov.moh.nphrl.labplatform.ConstraintAssertions.assertViolates;
import static gy.gov.moh.nphrl.labplatform.SqlFixtures.utc;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.WithSystemScope;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.results.ResultFlag;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Repository slice tests for the results module on PostgreSQL 17 (V5): save/reload of results (typed values,
 * {@code text[]} flags, {@code jsonb} attributes) and components, and the composite keys that stop a result from
 * pointing at another department's sample or test, or at another test's form schema. Each test rolls back.
 */
@WithSystemScope
@DataJpaTest
@Import(TestcontainersConfiguration.class)
class ResultRepositoriesIT {

    private static final UUID HAEM_CHEM = SeededDepartments.HAEM_CHEM_ID;
    private static final UUID SEROLOGY = SeededDepartments.SEROLOGY_ID;
    private static final Instant RECEIVED = Instant.parse("2026-11-16T13:30:00Z");
    private static final Instant ENTERED = Instant.parse("2026-11-16T15:10:00Z");

    /** Exact decimals, as the jsonb columns return them (S1.8 review). */
    private static final JsonMapper JSON = gy.gov.moh.nphrl.labplatform.shared.ExactJson.mapper();

    private static final JsonNode GLUCOSE_ATTRIBUTES = JSON.readTree("""
            {"value": 9.8, "fasting": true, "analyser": {"id": "A1", "run": 3}, "comment": "Repeat – ×2 µmol"}
            """);

    @Autowired
    private ResultRepository results;

    @Autowired
    private ResultComponentRepository components;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcClient jdbc;

    private UUID enteredBy;
    private UUID glucose;
    private UUID wbc;
    private UUID ns1;
    private UUID glucoseV1;
    private UUID wbcV1;
    private UUID ns1V1;
    private UUID haemSample;
    private UUID serologySample;

    @BeforeEach
    void fixtures() {
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        enteredBy = fixtures.user("haemchem.entry");
        glucose = fixtures.numericTest(HAEM_CHEM, "glucose", "mmol/L");
        wbc = fixtures.numericTest(HAEM_CHEM, "wbc", "10^9/L");
        ns1 = fixtures.qualitativeTest(SEROLOGY, "dengue_ns1");
        glucoseV1 = fixtures.formSchema(HAEM_CHEM, glucose, 1);
        wbcV1 = fixtures.formSchema(HAEM_CHEM, wbc, 1);
        ns1V1 = fixtures.formSchema(SEROLOGY, ns1, 1);
        UUID patient = fixtures.patient("P-7F3K9Q");
        haemSample = fixtures.sample(HAEM_CHEM, patient, "NPHRL-261116-0001", RECEIVED);
        serologySample = fixtures.sample(SEROLOGY, patient, "NPHRL-261116-0002", RECEIVED);
    }

    // ---- save and reload ----

    @Test
    void numericResultWithFlagsAndAttributesIsSavedAndReloaded() {
        Result saved = results.saveAndFlush(glucoseResult(
                ResultValue.numeric(new BigDecimal("9.80"), Set.of(ResultFlag.HIGH, ResultFlag.CRITICAL_HIGH))));
        entityManager.clear();

        Result reloaded = results.findById(saved.getId()).orElseThrow();
        assertThat(reloaded.getId().version()).isEqualTo(7);
        assertThat(reloaded.getSampleId()).isEqualTo(haemSample);
        assertThat(reloaded.getDepartmentId()).isEqualTo(HAEM_CHEM);
        assertThat(reloaded.getTestDefinitionId()).isEqualTo(glucose);
        assertThat(reloaded.getFormSchemaId()).isEqualTo(glucoseV1);
        assertThat(reloaded.getReceivedAt()).isEqualTo(RECEIVED);
        assertThat(reloaded.getValueNumeric()).isEqualByComparingTo("9.8");
        assertThat(reloaded.getValueText()).isNull();
        assertThat(reloaded.getInterpretation()).isNull();
        assertThat(reloaded.getFlags()).containsExactlyInAnyOrder(ResultFlag.HIGH, ResultFlag.CRITICAL_HIGH);
        assertThat(reloaded.getAttributes()).isEqualTo(GLUCOSE_ATTRIBUTES);
        assertThat(reloaded.getStatus()).isEqualTo(ResultStatus.ENTERED);
        assertThat(reloaded.getEnteredBy()).isEqualTo(enteredBy);
        assertThat(reloaded.getEnteredAt()).isEqualTo(ENTERED);
        assertThat(reloaded.getReleasedAt()).isNull();
        assertThat(reloaded.isSynthetic()).isTrue();
        assertThat(reloaded.getVersion()).isZero();

        // Stored as a real text[] (in enum order) and a real jsonb object, queryable from SQL.
        List<String> flags = jdbc.sql("SELECT unnest(flags) FROM result WHERE id = :id")
                .param("id", saved.getId())
                .query(String.class)
                .list();
        assertThat(flags).containsExactly("HIGH", "CRITICAL_HIGH");
        String analyser = jdbc.sql("SELECT attributes -> 'analyser' ->> 'id' FROM result WHERE id = :id")
                .param("id", saved.getId())
                .query(String.class)
                .single();
        assertThat(analyser).isEqualTo("A1");
        Boolean hasHigh = jdbc.sql("SELECT 'HIGH' = ANY(flags) FROM result WHERE id = :id")
                .param("id", saved.getId())
                .query(Boolean.class)
                .single();
        assertThat(hasHigh).isTrue();
    }

    @Test
    void qualitativeResultWithoutFlagsStoresAnEmptyArray() {
        Result saved = results.saveAndFlush(new Result(
                serologySample,
                SEROLOGY,
                RECEIVED,
                ns1,
                ns1V1,
                ResultValue.qualitative("POS"),
                JSON.readTree("{\"result\": \"POS\", \"kit_lot\": \"NS1-2611\"}"),
                enteredBy,
                ENTERED));
        entityManager.clear();

        Result reloaded = results.findById(saved.getId()).orElseThrow();
        assertThat(reloaded.getInterpretation()).isEqualTo("POS");
        assertThat(reloaded.getValueNumeric()).isNull();
        assertThat(reloaded.getFlags()).isEmpty();
        assertThat(reloaded.getAttributes().get("kit_lot").asString()).isEqualTo("NS1-2611");
        Integer flagCount = jdbc.sql("SELECT cardinality(flags) FROM result WHERE id = :id")
                .param("id", saved.getId())
                .query(Integer.class)
                .single();
        assertThat(flagCount).isZero();
    }

    @Test
    void releasingAResultIncrementsItsOptimisticLockVersion() {
        Result result = results.saveAndFlush(glucoseResult(ResultValue.numeric(new BigDecimal("5.4"), Set.of())));

        result.release(ENTERED);
        results.saveAndFlush(result);
        entityManager.clear();

        Result reloaded = results.findById(result.getId()).orElseThrow();
        assertThat(reloaded.getReleasedAt()).isEqualTo(ENTERED);
        assertThat(reloaded.getVersion()).isEqualTo(1);
        assertThatThrownBy(() -> reloaded.release(RECEIVED.minusSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void attributesGetterReturnsACopy() {
        Result result = results.saveAndFlush(glucoseResult(ResultValue.numeric(new BigDecimal("5.4"), Set.of())));

        ((tools.jackson.databind.node.ObjectNode) result.getAttributes()).put("comment", "tampered");
        results.flush();
        entityManager.clear();

        assertThat(results.findById(result.getId()).orElseThrow().getAttributes())
                .isEqualTo(GLUCOSE_ATTRIBUTES);
    }

    @Test
    void resultComponentsAreSavedAndReloadedInOrder() {
        Result result = results.saveAndFlush(glucoseResult(ResultValue.numeric(new BigDecimal("5.4"), Set.of())));
        components.save(new ResultComponent(
                result, "fasting_glucose", 1, ResultValue.numeric(new BigDecimal("5.4"), Set.of()), "mmol/L"));
        components.save(new ResultComponent(
                result,
                "glucose_2h",
                2,
                ResultValue.numeric(new BigDecimal("11.9"), Set.of(ResultFlag.HIGH)),
                "mmol/L"));
        components.flush();
        entityManager.clear();

        List<ResultComponent> reloaded = components.findByResultIdOrderByDisplayOrder(result.getId());
        assertThat(reloaded).extracting(ResultComponent::getCode).containsExactly("fasting_glucose", "glucose_2h");
        assertThat(reloaded.get(1).getDepartmentId()).isEqualTo(HAEM_CHEM);
        assertThat(reloaded.get(1).getFlags()).containsExactly(ResultFlag.HIGH);
        assertThat(reloaded.get(1).getValue().numeric()).isEqualByComparingTo("11.9");
        assertThat(reloaded.get(1).getUnit()).isEqualTo("mmol/L");
        assertThat(reloaded.get(1).isSynthetic()).isTrue();
        assertThat(reloaded.get(1).getId().version()).isEqualTo(7);
    }

    @Test
    void listQueryReturnsOnlyTheRequestedDepartmentsResultsInTheRange() {
        Result haem = results.save(glucoseResult(ResultValue.numeric(new BigDecimal("5.4"), Set.of())));
        results.save(new Result(
                serologySample,
                SEROLOGY,
                RECEIVED,
                ns1,
                ns1V1,
                ResultValue.qualitative("NEG"),
                JSON.readTree("{}"),
                enteredBy,
                ENTERED));
        results.flush();
        entityManager.clear();

        Page<Result> page = results.findByDepartmentReceivedBetween(
                HAEM_CHEM,
                RECEIVED.minusSeconds(3600),
                RECEIVED.plusSeconds(1),
                PageRequest.of(0, 50, Sort.by(Sort.Direction.DESC, "receivedAt")));
        assertThat(page.getContent()).extracting(Result::getId).containsExactly(haem.getId());

        // The range is half-open: a result received exactly at "to" is not included.
        assertThat(results.findByDepartmentReceivedBetween(
                                HAEM_CHEM, RECEIVED.minusSeconds(3600), RECEIVED, PageRequest.of(0, 50))
                        .getTotalElements())
                .isZero();
    }

    @Test
    void sampleReceivedAtCorrectionCascadesToItsResults() {
        Result result = results.saveAndFlush(glucoseResult(ResultValue.numeric(new BigDecimal("5.4"), Set.of())));
        Instant corrected = RECEIVED.minusSeconds(600);

        jdbc.sql("UPDATE sample SET received_at = :at WHERE id = :id")
                .param("at", utc(corrected))
                .param("id", haemSample)
                .update();
        entityManager.clear();

        assertThat(results.findById(result.getId()).orElseThrow().getReceivedAt())
                .isEqualTo(corrected);
    }

    @Test
    void valueRulesAreCheckedBeforeTheDatabase() {
        assertThatThrownBy(() -> new ResultValue(null, null, null, Set.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ResultValue.qualitative("pos")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ResultValue(null, "x".repeat(501), null, Set.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Result(
                        haemSample,
                        HAEM_CHEM,
                        RECEIVED,
                        glucose,
                        glucoseV1,
                        ResultValue.qualitative("POS"),
                        JSON.readTree("[]"),
                        enteredBy,
                        ENTERED))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---- ownership consistency (direct SQL) ----

    @Test
    void resultPointingAtAnotherDepartmentsSampleIsRejected() {
        // A Haem/Chem result (Haem/Chem test and schema) on a Serology sample.
        assertViolates("result_sample_fk", () -> insertResult(Map.of("sample", serologySample)));
    }

    @Test
    void resultWhoseReceivedAtDiffersFromItsSampleIsRejected() {
        assertViolates("result_sample_fk", () -> insertResult(Map.of("receivedAt", utc(RECEIVED.plusSeconds(1)))));
    }

    @Test
    void resultWithATestOfAnotherDepartmentIsRejected() {
        // A Haem/Chem result whose test (and its schema) belong to Serology.
        assertViolates("result_test_definition_fk", () -> insertResult(Map.of("test", ns1, "schema", ns1V1)));
    }

    @Test
    void resultWithTheFormSchemaOfAnotherTestIsRejected() {
        // A glucose result entered on the WBC form (same department, same version number).
        assertViolates("result_form_schema_fk", () -> insertResult(Map.of("schema", wbcV1)));
    }

    @Test
    void secondResultForTheSameTestOnTheSameSampleIsRejected() {
        insertResult(Map.of());
        assertViolates("result_sample_test_key", () -> insertResult(Map.of()));
    }

    @Test
    void resultOfAnUnknownUserIsRejected() {
        assertViolates("result_entered_by_fk", () -> insertResult(Map.of("enteredBy", UUID.randomUUID())));
    }

    @Test
    void sampleWithResultsCannotBeDeleted() {
        insertResult(Map.of());
        assertViolates(
                "result_sample_fk",
                () -> jdbc.sql("DELETE FROM sample WHERE id = :id")
                        .param("id", haemSample)
                        .update());
    }

    // ---- value checks (direct SQL) ----

    @ParameterizedTest
    @ValueSource(strings = {"{ABNORMAL}", "{HIGH,H}", "{high}", "{NULL}", "{LOW,NULL}"})
    void unknownOrNullFlagIsRejected(String flags) {
        assertViolates("result_flags_check", () -> insertResult(Map.of("flags", flags)));
    }

    @Test
    void allFourFlagsAreAccepted() {
        insertResult(Map.of("flags", "{LOW,HIGH,CRITICAL_LOW,CRITICAL_HIGH}"));
        assertThat(results.count()).isEqualTo(1);
    }

    @Test
    void resultWithoutAnyValueIsRejected() {
        Map<String, Object> noValue = new HashMap<>();
        noValue.put("value", null);
        assertViolates("result_has_value_check", () -> insertResult(noValue));
    }

    @Test
    void unknownStatusIsRejected() {
        assertViolates("result_status_check", () -> insertResult(Map.of("status", "RELEASED")));
    }

    @Test
    void releaseBeforeReceiptIsRejected() {
        assertViolates(
                "result_released_after_received_check",
                () -> insertResult(Map.of("releasedAt", utc(RECEIVED.minusSeconds(1)))));
    }

    @Test
    void attributesMustBeAJsonObject() {
        assertViolates("result_attributes_object_check", () -> insertResult(Map.of("attributes", "[1, 2]")));
    }

    @Test
    void interpretationMustBeAnUpperCaseCode() {
        assertViolates(
                "result_interpretation_format_check",
                () -> insertResult(Map.of(
                        "test",
                        ns1,
                        "schema",
                        ns1V1,
                        "department",
                        SEROLOGY,
                        "sample",
                        serologySample,
                        "value",
                        "",
                        "interpretation",
                        "positive")));
    }

    @Test
    void componentOfAResultInAnotherDepartmentIsRejected() {
        UUID result = insertResult(Map.of());
        assertViolates(
                "result_component_result_fk",
                () -> jdbc.sql("""
                                INSERT INTO result_component (id, result_id, department_id, code, display_order,
                                                              value_numeric)
                                VALUES (:id, :result, :department, 'part_a', 0, 1.0)
                                """)
                        .param("id", UUID.randomUUID())
                        .param("result", result)
                        .param("department", SEROLOGY)
                        .update());
    }

    @Test
    void componentWithAnUnknownFlagIsRejected() {
        UUID result = insertResult(Map.of());
        assertViolates(
                "result_component_flags_check",
                () -> jdbc.sql("""
                                INSERT INTO result_component (id, result_id, department_id, code, display_order,
                                                              value_numeric, flags)
                                VALUES (:id, :result, :department, 'part_a', 0, 1.0, '{ABNORMAL}')
                                """)
                        .param("id", UUID.randomUUID())
                        .param("result", result)
                        .param("department", HAEM_CHEM)
                        .update());
    }

    private Result glucoseResult(ResultValue value) {
        return new Result(
                haemSample, HAEM_CHEM, RECEIVED, glucose, glucoseV1, value, GLUCOSE_ATTRIBUTES, enteredBy, ENTERED);
    }

    /**
     * Inserts a result by SQL: a valid Haem/Chem glucose result on the Haem/Chem sample unless overridden. Keys:
     * sample, department, test, schema, receivedAt, value (numeric, "" for none), interpretation, flags (array
     * literal), attributes (JSON text), status, enteredBy, releasedAt.
     */
    private UUID insertResult(Map<String, Object> overrides) {
        Map<String, Object> row = new HashMap<>();
        row.put("sample", haemSample);
        row.put("department", HAEM_CHEM);
        row.put("test", glucose);
        row.put("schema", glucoseV1);
        row.put("receivedAt", utc(RECEIVED));
        row.put("value", "5.4");
        row.put("interpretation", null);
        row.put("flags", "{}");
        row.put("attributes", "{}");
        row.put("status", "ENTERED");
        row.put("enteredBy", enteredBy);
        row.put("releasedAt", null);
        row.putAll(overrides);
        if ("".equals(row.get("value"))) {
            row.put("value", null);
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                            received_at, value_numeric, interpretation, flags, attributes, status,
                                            entered_by, entered_at, released_at)
                        VALUES (:id, :sample, :department, :test, :schema, :receivedAt, CAST(:value AS numeric),
                                :interpretation, CAST(:flags AS text[]), CAST(:attributes AS jsonb), :status,
                                :enteredBy, now(), :releasedAt)
                        """).param("id", id).params(row).update();
        return id;
    }
}
