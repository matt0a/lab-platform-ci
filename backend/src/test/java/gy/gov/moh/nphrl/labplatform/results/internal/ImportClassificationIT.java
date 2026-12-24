package gy.gov.moh.nphrl.labplatform.results.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.config.ResultForms;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.ResultForm;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.results.ImportedResults;
import gy.gov.moh.nphrl.labplatform.results.ImportedResults.Classified;
import gy.gov.moh.nphrl.labplatform.results.ImportedResults.Row;
import gy.gov.moh.nphrl.labplatform.results.ImportedResults.RowClass;
import gy.gov.moh.nphrl.labplatform.shared.ExactJson;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.ErrorResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The results side of a file's load (main-application plan S5.8, {@link ImportedResults#classify}) against PostgreSQL
 * 17: each class; equal values with a different release time and equal values whose flags differ are {@code SAME}; a
 * changed value is {@code DIFFERENT} naming that field only, never {@code released_at}; a field absent on both sides is
 * equal and the comment (outside the projection) is not compared; the matched result's id and {@code @Version}; the
 * test rule shared with typed entry; and another department's task scope sees nothing. Every test writes its samples
 * and typed results (by SQL, as a typed entry would have left them) in one transaction that is rolled back.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ImportClassificationIT {

    static final Instant RECEIVED = Instant.parse("2031-08-01T12:00:00Z");

    static final Instant TYPED_RELEASE = RECEIVED.plus(3, ChronoUnit.HOURS);

    static final Instant FILE_RELEASE = RECEIVED.plus(7, ChronoUnit.HOURS);

    private static final JsonMapper JSON = ExactJson.mapper();

    @Autowired
    private ImportedResults imported;

    @Autowired
    private ResultForms forms;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private PlatformTransactionManager transactions;

    private UUID haemChem;
    private UUID serology;
    private final Map<String, ResultForm> formsByTest = new HashMap<>();

    @BeforeEach
    void departmentsAndForms() {
        haemChem = department("haem-chem");
        serology = department("serology");
        try (AccessContextHolder.OpenScope scope = system().get()) {
            formsByTest.put("glucose", forms.currentForm(haemChem, "glucose").orElseThrow());
            formsByTest.put(
                    "syphilis_rpr", forms.currentForm(serology, "syphilis_rpr").orElseThrow());
        }
    }

    @Test
    void eachClassAndTheMatchedResultsIdAndVersion() {
        inRolledBack(system(), () -> {
            Fixture f = new Fixture(haemChem, "glucose");
            UUID newSample = f.sample(1);
            UUID sameSample = f.sample(2);
            UUID differentSample = f.sample(3);
            UUID twiceSample = f.sample(4);
            UUID same = f.result(sameSample, "{\"value\": 5.4}", "{}");
            UUID different = f.result(differentSample, "{\"value\": 5.4}", "{}");
            f.result(twiceSample, "{\"value\": 5.4}", "{}");
            jdbc.sql("UPDATE result SET version = 3 WHERE id = :id")
                    .param("id", different)
                    .update();

            // Rows numbered as a spreadsheet shows them (D292, E74): the header is row 1, the first data row is 2.
            List<Classified> classified = imported.classify(
                    haemChem,
                    "glucose",
                    List.of(
                            row(2, newSample, "{\"value\": 5.4}"),
                            row(3, sameSample, "{\"value\": 5.40}"),
                            row(4, differentSample, "{\"value\": 6.8}"),
                            row(5, twiceSample, "{\"value\": 5.4}"),
                            row(6, twiceSample, "{\"value\": 5.4}")));

            assertThat(classified)
                    .containsExactly(
                            new Classified(2, RowClass.NEW, null, null, List.of()),
                            new Classified(3, RowClass.SAME, same, 0L, List.of()),
                            new Classified(4, RowClass.DIFFERENT, different, 3L, List.of("value")),
                            new Classified(5, RowClass.DUPLICATE_IN_FILE, null, null, List.of()),
                            new Classified(6, RowClass.DUPLICATE_IN_FILE, null, null, List.of()));
            return null;
        });
    }

    @Test
    void equalValuesWithADifferentReleaseTimeAreSame() {
        inRolledBack(system(), () -> {
            Fixture f = new Fixture(haemChem, "glucose");
            UUID sample = f.sample(1);
            UUID recorded = f.result(sample, "{\"value\": 5.4}", "{}");

            Classified classified = imported.classify(
                            haemChem, "glucose", List.of(new Row(2, sample, json("{\"value\": 5.4}"), FILE_RELEASE)))
                    .getFirst();

            Instant recordedRelease = jdbc.sql("SELECT released_at FROM result WHERE id = :id")
                    .param("id", recorded)
                    .query(OffsetDateTime.class)
                    .single()
                    .toInstant();
            assertThat(recordedRelease).isEqualTo(TYPED_RELEASE).isNotEqualTo(FILE_RELEASE);
            assertThat(classified.rowClass()).isEqualTo(RowClass.SAME);
            assertThat(classified.differentFields()).isEmpty();
            return null;
        });
    }

    @Test
    void equalValuesWhoseFlagsDifferAreSame() {
        inRolledBack(system(), () -> {
            Fixture f = new Fixture(haemChem, "glucose");
            UUID sample = f.sample(1);
            // Recorded with flags today's ranges would not give 5.4 (as if the ranges changed since).
            f.result(sample, "{\"value\": 5.4}", "{HIGH,CRITICAL_HIGH}");

            Classified classified = imported.classify(haemChem, "glucose", List.of(row(2, sample, "{\"value\": 5.4}")))
                    .getFirst();

            assertThat(classified.rowClass()).isEqualTo(RowClass.SAME);
            return null;
        });
    }

    @Test
    void aChangedValueIsDifferentNamingThatFieldOnlyNeverTheReleaseTime() {
        inRolledBack(system(), () -> {
            Fixture f = new Fixture(serology, "syphilis_rpr");
            UUID sample = f.sample(1);
            f.result(sample, "{\"result\": \"REACTIVE\", \"titre\": 8, \"kit_lot\": \"RPR-2611\"}", "{}");

            Classified classified = imported.classify(
                            serology,
                            "syphilis_rpr",
                            List.of(new Row(
                                    1,
                                    sample,
                                    json("{\"result\": \"REACTIVE\", \"titre\": 16, \"kit_lot\": \"RPR-2611\"}"),
                                    FILE_RELEASE)))
                    .getFirst();

            assertThat(classified.rowClass()).isEqualTo(RowClass.DIFFERENT);
            assertThat(classified.differentFields()).containsExactly("titre");
            return null;
        });
    }

    @Test
    void aFieldAbsentOnBothSidesIsEqualAndAbsentOnOneSideIsNot() {
        inRolledBack(system(), () -> {
            Fixture f = new Fixture(serology, "syphilis_rpr");
            UUID both = f.sample(1);
            UUID one = f.sample(2);
            f.result(both, "{\"result\": \"NON_REACTIVE\", \"kit_lot\": \"RPR-2611\"}", "{}");
            f.result(one, "{\"result\": \"REACTIVE\", \"titre\": 8, \"kit_lot\": \"RPR-2611\"}", "{}");

            List<Classified> classified = imported.classify(
                    serology,
                    "syphilis_rpr",
                    List.of(
                            row(2, both, "{\"result\": \"NON_REACTIVE\", \"kit_lot\": \"RPR-2611\"}"),
                            row(3, one, "{\"result\": \"REACTIVE\", \"kit_lot\": \"RPR-2611\"}")));

            assertThat(classified.get(0).rowClass()).isEqualTo(RowClass.SAME);
            assertThat(classified.get(1).rowClass()).isEqualTo(RowClass.DIFFERENT);
            assertThat(classified.get(1).differentFields()).containsExactly("titre");
            return null;
        });
    }

    @Test
    void theCommentOutsideTheProjectionIsNotCompared() {
        inRolledBack(system(), () -> {
            Fixture f = new Fixture(haemChem, "glucose");
            UUID sample = f.sample(1);
            f.result(sample, "{\"value\": 5.4, \"comment\": \"Re-run after recalibration.\"}", "{}");

            Classified classified = imported.classify(haemChem, "glucose", List.of(row(2, sample, "{\"value\": 5.4}")))
                    .getFirst();

            assertThat(classified.rowClass()).isEqualTo(RowClass.SAME);
            return null;
        });
    }

    @Test
    void anotherDepartmentsTaskScopeSeesNothing() {
        inRolledBack(task(serology), () -> {
            Fixture f = new Fixture(haemChem, "glucose");
            UUID sample = f.sample(1);
            f.result(sample, "{\"value\": 5.4}", "{}");

            assertThatThrownBy(
                            () -> imported.classify(haemChem, "glucose", List.of(row(2, sample, "{\"value\": 5.4}"))))
                    .isInstanceOf(AccessDeniedException.class);
            return null;
        });
        inRolledBack(task(haemChem), () -> {
            Fixture f = new Fixture(haemChem, "glucose");
            UUID own = f.sample(2);
            f.result(own, "{\"value\": 5.4}", "{}");

            assertThat(imported.classify(haemChem, "glucose", List.of(row(2, own, "{\"value\": 5.4}")))
                            .getFirst()
                            .rowClass())
                    .as("the department's own task scope sees its result")
                    .isEqualTo(RowClass.SAME);
            return null;
        });
    }

    @Test
    void theTestIsResolvedByTypedEntrysRule() {
        inRolledBack(system(), () -> {
            assertThatThrownBy(() -> imported.classify(haemChem, "syphilis_rpr", List.of()))
                    .isInstanceOfSatisfying(
                            ErrorResponseException.class,
                            e -> assertThat(e.getStatusCode().value()).isEqualTo(404));
            assertThatThrownBy(() -> imported.classify(serology, "dengue_ns1", List.of()))
                    .isInstanceOfSatisfying(
                            ErrorResponseException.class,
                            e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
            assertThat(imported.classify(haemChem, "glucose", List.of())).isEmpty();
            return null;
        });
    }

    @Test
    void classificationNeedsTheCallersTransaction() {
        try (AccessContextHolder.OpenScope scope = system().get()) {
            assertThatThrownBy(() -> imported.classify(haemChem, "glucose", List.of()))
                    .isInstanceOf(IllegalTransactionStateException.class);
        }
    }

    @Test
    void aRowPrintsNoValueAndKeepsACopy() {
        JsonNode attributes = json("{\"value\": 5.4}");
        Row row = new Row(2, UUID.randomUUID(), attributes, FILE_RELEASE);

        assertThat(row.toString()).doesNotContain("5.4");
        assertThat(row.attributes()).isEqualTo(attributes).isNotSameAs(row.attributes());
        assertThatThrownBy(() -> new Row(2, UUID.randomUUID(), json("[1]"), null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * Privacy rules over S5.8: a live result prints no value, no sample and no release time; the classification's
     * answer holds field names, ids and a version only (its record's components, pinned).
     */
    @Test
    void aLiveResultPrintsNoValueAndTheAnswerHoldsNoValue() {
        UUID sample = UUID.randomUUID();
        LiveResult live = new LiveResult(UUID.randomUUID(), sample, 3, json("{\"value\": 5.4}"), FILE_RELEASE);

        assertThat(live.toString())
                .doesNotContain("5.4")
                .doesNotContain(sample.toString())
                .doesNotContain(FILE_RELEASE.toString())
                .contains("version=3");
        assertThat(java.util.Arrays.stream(Classified.class.getRecordComponents())
                        .map(component ->
                                component.getName() + ":" + component.getType().getSimpleName()))
                .containsExactly(
                        "rowNo:int",
                        "rowClass:RowClass",
                        "matchedResultId:UUID",
                        "matchedResultVersion:Long",
                        "differentFields:List");
    }

    // ==== helpers ====

    private Row row(int rowNo, UUID sample, String attributes) {
        return new Row(rowNo, sample, json(attributes), FILE_RELEASE);
    }

    private static JsonNode json(String text) {
        return JSON.readTree(text);
    }

    private static Supplier<AccessContextHolder.OpenScope> system() {
        return () -> AccessContextHolder.openSystemScope("s5-8-test");
    }

    private static Supplier<AccessContextHolder.OpenScope> task(UUID department) {
        return () -> AccessContextHolder.openDepartmentTaskScope(
                department, "s5-8-test", Set.of(Permission.RESULT_READ, Permission.RESULT_ENTER));
    }

    private void inRolledBack(Supplier<AccessContextHolder.OpenScope> scope, Supplier<Void> work) {
        try (AccessContextHolder.OpenScope open = scope.get()) {
            new TransactionTemplate(transactions).execute(status -> {
                status.setRollbackOnly();
                return work.get();
            });
        }
    }

    private UUID department(String code) {
        return jdbc.sql("SELECT id FROM department WHERE code = :code")
                .param("code", code)
                .query(UUID.class)
                .single();
    }

    /**
     * Samples and typed results of one test of one department, written by SQL inside the current (rolled-back)
     * transaction: the shape a typed entry leaves (value columns, flags, attributes, released at entry).
     */
    private final class Fixture {

        private final UUID department;
        private final ResultForm form;
        private final SqlFixtures sql = new SqlFixtures(jdbc);
        private final UUID enteredBy;
        private final String day;

        Fixture(UUID department, String test) {
            this.department = department;
            this.form = formsByTest.get(test);
            this.enteredBy = sql.user("s58.typed." + Long.toHexString(System.nanoTime()));
            this.day = department.equals(haemChem) ? "310801" : "310802";
        }

        UUID sample(int sequence) {
            UUID patient = sql.patient(patientCode(sequence));
            return sql.sample(department, patient, "NPHRL-" + day + "-" + "%04d".formatted(sequence), RECEIVED);
        }

        /** A released typed result with these attributes and this flag array literal; returns its id. */
        UUID result(UUID sample, String attributes, String flags) {
            JsonNode node = json(attributes);
            String value =
                    form.valueField() != null && node.path(form.valueField()).isNumber()
                            ? node.path(form.valueField()).decimalValue().toPlainString()
                            : null;
            String interpretation = form.interpretationField() != null
                            && node.path(form.interpretationField()).isString()
                    ? node.path(form.interpretationField()).asString()
                    : null;
            UUID id = UUID.randomUUID();
            jdbc.sql("""
                            INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                                received_at, value_numeric, interpretation, flags, attributes, status,
                                                entered_by, entered_at, released_at)
                            VALUES (:id, :sample, :department, :test, :schema, :receivedAt, CAST(:value AS numeric),
                                    :interpretation, CAST(:flags AS text[]), CAST(:attributes AS jsonb), 'ENTERED',
                                    :enteredBy, :releasedAt, :releasedAt)
                            """)
                    .param("id", id)
                    .param("sample", sample)
                    .param("department", department)
                    .param("test", form.testDefinitionId())
                    .param("schema", form.formSchemaId())
                    .param("receivedAt", SqlFixtures.utc(RECEIVED))
                    .param("value", value)
                    .param("interpretation", interpretation)
                    .param("flags", flags)
                    .param("attributes", attributes)
                    .param("enteredBy", enteredBy)
                    .param("releasedAt", SqlFixtures.utc(TYPED_RELEASE))
                    .update();
            return id;
        }

        private String patientCode(int sequence) {
            String alphabet = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";
            return "P-ZY" + (department.equals(haemChem) ? "H" : "S") + "Q"
                    + alphabet.charAt(sequence % alphabet.length())
                    + alphabet.charAt((sequence / alphabet.length()) % alphabet.length());
        }
    }
}
