package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcLot;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcLotRepository;
import gy.gov.moh.nphrl.labplatform.results.ImportBatchContext;
import gy.gov.moh.nphrl.labplatform.results.ImportedResults;
import gy.gov.moh.nphrl.labplatform.results.ImportedResults.Reversal;
import gy.gov.moh.nphrl.labplatform.results.ImportedResults.Row;
import gy.gov.moh.nphrl.labplatform.shared.InstallationData;
import gy.gov.moh.nphrl.labplatform.shared.Provenance;
import gy.gov.moh.nphrl.labplatform.shared.Provenances;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Records typed into an installation that says it is real are flagged real (main-application plan, section 5d, steps
 * M4.32 to M4.33c; register item 185). A context and a database of its own: the {@code test} profile alone, not the {@code ci} of
 * the class it extends (which makes an installation synthetic, whatever it states), with the setting {@code real}, the
 * opposite of the columns' default. The rows themselves are synthetic, as in every test: {@code real} is what this
 * installation states, not what it holds. No role login is seeded in this profile, so each case makes its own.
 */
@ActiveProfiles(profiles = "test", inheritProfiles = false)
@TestPropertySource(properties = "labplatform.data.installation=real")
class InstallationProvenanceIT extends SamplesAndResultsApiSupport {

    private static final String QC_RUNS = "/api/v1/qc/runs";

    /** The synthetic flag's column; the name a request is most likely to try. */
    private static final String COLUMN = "is_synthetic";

    private static final Instant RUN_AT = Instant.parse("2026-10-01T12:00:00Z");

    @Autowired
    private ListableBeanFactory beans;

    @Autowired
    private ImportedResults imported;

    @Autowired
    private QcLotRepository lots;

    @Autowired
    private PlatformTransactionManager transactions;

    @Test
    void aRegisteredSampleIsReal() throws Exception {
        Map<String, InstallationData> statements = beans.getBeansOfType(InstallationData.class);
        assertThat(statements).as("the context's one statement").hasSize(1);
        assertThat(statements.values().iterator().next().provenance()).isSameAs(Provenances.REAL);
        String entry = entryUser();

        UUID sample = UUID.fromString(
                registerSample(entry, sampleBody("haem-chem")).get("id").asString());

        assertThat(syntheticFlag("sample", sample)).isFalse();
    }

    // ---- a new patient, and an existing one (M4.32b) ----

    @Test
    void aNewPatientIsReal() throws Exception {
        Map<String, Object> body = sampleBody("haem-chem");

        registerSample(entryUser(), body);

        assertThat(patientRow((String) body.get("patientCode")).get(COLUMN)).isEqualTo(false);
    }

    /** The existing patient carries the opposite flag, so a registration that rewrote it would show. */
    @Test
    void aSampleOfAnExistingPatientLeavesThePatientAsItIs() throws Exception {
        String code = randomPatientCode();
        new SqlFixtures(jdbc).patient(code);
        Map<String, Object> before = patientRow(code);
        assertThat(before.get(COLUMN)).as("planted with the column's default").isEqualTo(true);
        Map<String, Object> body = sampleBody("haem-chem");
        body.put("patientCode", code);
        body.put("sex", "U");

        UUID sample =
                UUID.fromString(registerSample(entryUser(), body).get("id").asString());

        assertThat(patientRow(code)).isEqualTo(before);
        assertThat(syntheticFlag("sample", sample)).isFalse();
    }

    // ---- results: typed, and from a load (M4.33) ----

    @Test
    void aTypedResultIsReal() throws Exception {
        String entry = entryUser();
        Map<String, Object> body =
                resultBody("haem-chem", newAccession(entry, "haem-chem"), "glucose", 1, Map.of("value", 5.4));

        UUID result = UUID.fromString(enterResult(entry, body).get("id").asString());

        assertThat(syntheticFlag("result", result)).isFalse();
    }

    /** The whole of {@code ImportedResultsWriteIT}'s flag case, for the load that a synthetic installation refuses. */
    @Test
    void aRealLoadsFlagReachesItsResultsAndEveryManifestRow() throws Exception {
        String entry = entryUser();
        UUID sample = sampleOf(entry);

        inLoadsTransaction(Provenances.REAL, entry, context -> {
            List<UUID> results = imported.insertNew(context, List.of(loadedGlucose(sample)));

            assertThat(results).hasSize(1);
            assertThat(syntheticFlag("result", results.getFirst())).isFalse();
            Reversal reversal = imported.deleteInserted(context);
            assertThat(reversal).as("the result is recognised as the load's").isEqualTo(new Reversal(1, 0, 0, 0));
            assertThat(jdbc.sql("SELECT is_synthetic FROM import_write WHERE batch_id = :batch")
                            .param("batch", context.batchId())
                            .query(Boolean.class)
                            .list())
                    .as("the INSERTED and the DELETED row")
                    .containsExactly(false, false);
        });
    }

    @Test
    void aSyntheticLoadIsRefusedAndWritesNothing() throws Exception {
        String entry = entryUser();
        UUID sample = sampleOf(entry);

        inLoadsTransaction(Provenances.SYNTHETIC, entry, context -> {
            assertThatThrownBy(() -> imported.insertNew(context, List.of(loadedGlucose(sample))))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("The load's synthetic flag is not this installation's; no result is written.");

            assertThat(jdbc.sql("""
                            SELECT (SELECT count(*) FROM result WHERE sample_id = :sample)
                                 + (SELECT count(*) FROM import_write WHERE batch_id = :batch)
                            """)
                            .param("sample", sample)
                            .param("batch", context.batchId())
                            .query(Long.class)
                            .single())
                    .as("results and manifest rows")
                    .isZero();
        });
    }

    // ---- a culture's rows (M4.33b) ----

    /**
     * The four tables a typed culture writes beside its result; the letters test and its results copy their isolate's and
     * letters' flag ({@code ast_test} and {@code ast_result} have no default: a forgotten flag is refused, not true).
     */
    @Test
    void aTypedCulturesIsolatesLettersAndTheirTestAreReal() throws Exception {
        String user = testUser("provenance.micro.", Map.of(SeededDepartments.MICRO_ID, List.of("DATA_ENTRY")));
        Map<String, Object> isolate = isolate("ESCHERICHIA_COLI", true, List.of("ESBL"));
        isolate.put("susceptibility", Map.of("AMP", "R", "CIP", "S"));

        UUID result = UUID.fromString(enterResult(user, cultureBody(microAccession(user), culture("URINE", isolate)))
                .get("id")
                .asString());

        assertThat(syntheticFlag("result", result)).isFalse();
        assertThat(jdbc.sql("""
                        WITH isolate AS (SELECT id, is_synthetic FROM result_isolate WHERE result_id = :result),
                             test AS (SELECT t.id, t.is_synthetic FROM ast_test t JOIN isolate i ON i.id = t.isolate_id)
                        SELECT 'isolate ' || is_synthetic FROM isolate
                        UNION ALL
                        SELECT 'letter ' || l.is_synthetic
                          FROM result_isolate_susceptibility l JOIN isolate i ON i.id = l.isolate_id
                        UNION ALL
                        SELECT 'test ' || is_synthetic FROM test
                        UNION ALL
                        SELECT 'test result ' || r.is_synthetic FROM ast_result r JOIN test t ON t.id = r.ast_test_id
                        """).param("result", result).query(String.class).list())
                .containsExactlyInAnyOrder(
                        "isolate false",
                        "letter false",
                        "letter false",
                        "test false",
                        "test result false",
                        "test result false");
    }

    /**
     * The flag inside a result's own fields never reaches the column: today the form refuses the unknown member, so no
     * result exists. Were a form ever to take it, the second assertion still holds the column to the installation's word.
     */
    @Test
    void aFlagAmongAResultsFieldsNeverReachesTheColumn() throws Exception {
        String entry = entryUser();
        JsonNode sample = registerSample(entry, sampleBody("haem-chem"));
        RowCounts before = counts();

        MvcResult answer = postAs(
                entry,
                RESULTS,
                resultBody(
                        "haem-chem",
                        sample.get("accessionNo").asString(),
                        "glucose",
                        1,
                        Map.of("value", 5.4, COLUMN, true)));

        assertThat(jdbc.sql("SELECT is_synthetic FROM result WHERE sample_id = :sample")
                        .param("sample", UUID.fromString(sample.get("id").asString()))
                        .query(Boolean.class)
                        .list())
                .doesNotContain(true);
        assertThat(answer.getResponse().getStatus())
                .as(answer.getResponse().getContentAsString())
                .isEqualTo(400);
        assertThat(counts()).isEqualTo(before);
    }

    // ---- quality control and its alerts (M4.33c) ----

    /**
     * The typed sequence: a rejected run, its corrective action, and the alert and notifications the rejection raises,
     * which copy the run's flag. The control lot is not asserted: this fixture writes it by SQL, with the column's default.
     */
    @Test
    void aRejectedQcRunItsActionItsAlertAndTheNotificationsAreReal() throws Exception {
        String head = testUser("provenance.head.", Map.of(HAEM_CHEM, List.of("LAB_HEAD")));

        MvcResult entered = postQcAs(head, "qc_run", QC_RUNS, runBody(qcControl(), 5.6));
        assertThat(entered.getResponse().getStatus())
                .as(entered.getResponse().getContentAsString())
                .isEqualTo(201);
        assertThat(json(entered).get("status").asString()).isEqualTo("REJECTED");
        UUID run = UUID.fromString(json(entered).get("id").asString());
        MvcResult action = postQcAs(
                head,
                "qc_corrective_action",
                QC_RUNS + "/" + run + "/corrective-actions",
                Map.of("action", "Recalibrated the analyser and re-ran the controls; within limits."));
        assertThat(action.getResponse().getStatus())
                .as(action.getResponse().getContentAsString())
                .isEqualTo(201);

        assertThat(syntheticFlag("qc_run", run)).isFalse();
        assertThat(flags("SELECT is_synthetic FROM qc_measurement WHERE qc_run_id = :id", run))
                .containsExactly(false);
        assertThat(flags("SELECT is_synthetic FROM qc_corrective_action WHERE qc_run_id = :id", run))
                .containsExactly(false);
        String notifications = """
                SELECT n.is_synthetic FROM notification n JOIN alert_event a ON a.id = n.alert_event_id
                 WHERE a.qc_run_id = :id
                """;
        await().atMost(Duration.ofSeconds(60))
                .until(() -> !flags(notifications, run).isEmpty());
        assertThat(flags("SELECT is_synthetic FROM alert_event WHERE qc_run_id = :id", run))
                .containsExactly(false);
        assertThat(flags(notifications, run)).containsOnly(false);
    }

    /** No typed path creates a lot, so its repository shows the stamp. */
    @Test
    void aQcLotSavedThroughItsRepositoryIsReal() {
        String code = "provlot" + Long.toString(System.nanoTime(), 36);
        UUID test = new SqlFixtures(jdbc).numericTest(HAEM_CHEM, code, "mmol/L");

        QcLot lot = AccessContextHolder.callInDepartmentTask(
                HAEM_CHEM,
                "installation-provenance-test",
                Set.of(Permission.QC_ENTER),
                () -> lots.save(QcLot.numeric(
                        HAEM_CHEM, test, 1, "PROV-" + code, new BigDecimal("5.0"), new BigDecimal("0.15"), RUN_AT)));

        assertThat(syntheticFlag("qc_lot", lot.getId())).isFalse();
    }

    // ---- what a request may not state (M4.32b) ----

    @Test
    void aRegistrationThatStatesTheFlagIsRefusedAndWritesNothing() throws Exception {
        String entry = entryUser();
        for (String member : List.of("synthetic", "isSynthetic", COLUMN)) {
            Map<String, Object> body = sampleBody("haem-chem");
            body.put(member, true);
            RowCounts before = counts();

            assertNotAKnownField(postAs(entry, SAMPLES, body), member);

            assertThat(counts()).as(member).isEqualTo(before);
        }
    }

    @Test
    void aResultEntryThatStatesTheFlagIsRefusedAndWritesNothing() throws Exception {
        String entry = entryUser();
        Map<String, Object> body =
                resultBody("haem-chem", newAccession(entry, "haem-chem"), "glucose", 1, Map.of("value", 5.4));
        body.put(COLUMN, true);
        RowCounts before = counts();

        assertNotAKnownField(postAs(entry, RESULTS, body), COLUMN);

        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void aQcRunThatStatesTheFlagIsRefusedAndWritesNothing() throws Exception {
        String entry = entryUser();
        QcControl control = qcControl();
        Map<String, Object> body = runBody(control, 5.0);
        body.put(COLUMN, true);
        RowCounts before = counts();

        assertNotAKnownField(postQcAs(entry, "qc_run", QC_RUNS, body), COLUMN);

        assertThat(counts()).isEqualTo(before);
        assertThat(jdbc.sql("""
                        SELECT (SELECT count(*) FROM qc_run WHERE test_definition_id = :test)
                             + (SELECT count(*) FROM qc_measurement WHERE test_definition_id = :test)
                        """)
                        .param("test", control.testId())
                        .query(Long.class)
                        .single())
                .as("runs and readings of the test")
                .isZero();
    }

    // ---- helpers ----

    /** A data entry login of Haematology/Chemistry, already signed in (so a later sign-in writes no audit row). */
    private String entryUser() throws Exception {
        String user = testUser("provenance.entry.", Map.of(HAEM_CHEM, List.of("DATA_ENTRY")));
        tokenFor(user);
        return user;
    }

    /** 400 with one field error: this member, as one that no request has. */
    private void assertNotAKnownField(MvcResult result, String member) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(400);
        JsonNode errors = json(result).get("errors");
        assertThat(errors.size()).as("field errors").isEqualTo(1);
        assertThat(errors.get(0).get("field").asString()).isEqualTo(member);
        assertThat(errors.get(0).get("message").asString()).isEqualTo("is not a known field");
    }

    /** A registered sample of Haematology/Chemistry. */
    private UUID sampleOf(String entry) throws Exception {
        return UUID.fromString(
                registerSample(entry, sampleBody("haem-chem")).get("id").asString());
    }

    private Row loadedGlucose(UUID sample) {
        return new Row(2, sample, jsonMapper.readTree("{\"value\": 5.4}"), Instant.now());
    }

    /**
     * {@code work} as the accept of a glucose load whose flag is {@code provenance}, in the department's task scope and a
     * transaction that is rolled back. The load's own row is written by plain SQL.
     */
    private void inLoadsTransaction(Provenance provenance, String loader, Consumer<ImportBatchContext> work) {
        UUID loadedBy = userId(loader);
        UUID test = jdbc.sql("SELECT id FROM test_definition WHERE department_id = :department AND code = 'glucose'")
                .param("department", HAEM_CHEM)
                .query(UUID.class)
                .single();
        ImportBatchContext context =
                new ImportBatchContext(UUID.randomUUID(), HAEM_CHEM, test, 1, loadedBy, loadedBy, provenance);
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openDepartmentTaskScope(
                HAEM_CHEM, "installation-provenance-test", Set.of(Permission.RESULT_ENTER, Permission.RESULT_READ))) {
            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                status.setRollbackOnly();
                jdbc.sql("""
                                INSERT INTO import_batch (id, department_id, batch_no, test_code, profile_version, status,
                                    file_sha256, file_bytes, new_rows, same_rows, different_rows, invalid_rows,
                                    classification_version, operation_generation, created_by, created_at, version,
                                    is_synthetic)
                                VALUES (:id, :department, 1, 'glucose', 1, 'STAGED', :sha, 1, 1, 0, 0, 0, 1, 0, :user,
                                        now(), 0, :synthetic)
                                """)
                        .param("id", context.batchId())
                        .param("department", HAEM_CHEM)
                        .param("sha", "ef".repeat(32))
                        .param("user", loadedBy)
                        .param("synthetic", provenance.synthetic())
                        .update();
                work.accept(context);
            });
        }
    }

    private boolean syntheticFlag(String table, UUID id) {
        return jdbc.sql("SELECT is_synthetic FROM " + table + " WHERE id = :id")
                .param("id", id)
                .query(Boolean.class)
                .single();
    }

    private List<Boolean> flags(String sql, UUID id) {
        return jdbc.sql(sql).param("id", id).query(Boolean.class).list();
    }

    private Map<String, Object> patientRow(String code) {
        return jdbc.sql("SELECT * FROM patient WHERE patient_code = :code")
                .param("code", code)
                .query()
                .singleRow();
    }

    /** A numeric test of Haematology/Chemistry with one control lot: target mean 5.0, SD 0.15. */
    private record QcControl(UUID testId, String testCode, UUID lotId) {}

    private QcControl qcControl() {
        String code = "provqc" + Long.toString(System.nanoTime(), 36);
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        UUID test = fixtures.numericTest(HAEM_CHEM, code, "mmol/L");
        UUID lot = fixtures.numericQcLot(HAEM_CHEM, test, "PROV-" + code, RUN_AT.minus(30, ChronoUnit.DAYS));
        return new QcControl(test, code, lot);
    }

    private static Map<String, Object> runBody(QcControl control, double value) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("department", "haem-chem");
        body.put("testCode", control.testCode());
        body.put("runAt", RUN_AT.toString());
        body.put("readings", List.of(Map.of("lotId", control.lotId().toString(), "value", value)));
        return body;
    }

    /** A QC save as the frontend sends it: a key of {@code kind} issued, the request, the key settled. */
    private MvcResult postQcAs(String username, String kind, String path, Object body) throws Exception {
        String token = tokenFor(username);
        String key = issueKeyWithToken(token, kind, "haem-chem");
        try {
            return postWithTokenAndKey(token, path, body, key);
        } finally {
            settle(token, key);
        }
    }
}
