package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static gy.gov.moh.nphrl.labplatform.analytics.internal.MetricsApiSupport.NewResult.qualitative;
import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcEvaluationService.NewReading;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcWriteResult;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * Retired tests (plan S2.15, D60, D61): Dengue NS1 and HIV screen stay in the Serology file with {@code retired: true},
 * so their rows, published forms and positivity rules are kept for the results stored before they were retired.
 *
 * <ul>
 *   <li><b>Active lookups leave them out:</b> the department's test list (entry and filters), result entry (409 "This
 *       test is no longer offered."), QC entry and adding a reading to one of their stored runs (409), and the
 *       department's lots for the QC run form.
 *   <li><b>Historical lookups keep them:</b> the results list (also filtered by a retired code, as from an old link),
 *       one result, the metrics with their labels, the department's export (rows with their test name and their own
 *       positivity line), their stored QC runs and lots named explicitly, and the audit log.
 * </ul>
 *
 * Stored results and runs are written as they were before the retirement (plain SQL, or the QC service below the entry
 * checks), in a window of their own ({@link #nextWindow()}).
 */
class RetiredTestsIT extends MetricsApiSupport {

    private static final String RESULTS = "/api/v1/results";

    private static final String RETIRED_DETAIL = "This test is no longer offered.";

    // ---- active lookups ----

    @Test
    void theTestListOffersOnlyTheCurrentTestsAndEntryRefusesARetiredOneWritingNothing() throws Exception {
        assertThat(codes(json(getAs(SEROLOGY_ENTRY, "/api/v1/departments/serology/tests"))))
                .containsExactly("dengue_igm", "hiv_elisa", "hiv_rapid", "syphilis_rpr");
        String accession = newAccession(SEROLOGY_ENTRY, "serology");
        long results = count("result");
        long audits = count("audit_event");

        MvcResult hiv = postAs(
                SEROLOGY_ENTRY,
                RESULTS,
                resultBody(
                        "serology",
                        accession,
                        "hiv_screen",
                        1,
                        Map.of("result", "NON_REACTIVE", "method", "RDT", "kit_lot", "HIV-2611-B")));
        MvcResult dengue = postAs(
                SEROLOGY_HEAD,
                RESULTS,
                resultBody(
                        "serology",
                        accession,
                        "dengue_ns1",
                        2,
                        Map.of("result", "NEG", "method", "RDT", "kit_lot", "RDT-0425")));

        for (MvcResult refused : List.of(hiv, dengue)) {
            assertThat(refused.getResponse().getStatus()).isEqualTo(409);
            assertThat(refused.getResponse().getContentType()).startsWith("application/problem+json");
            assertThat(json(refused).get("title").asString()).isEqualTo("Test no longer offered");
            assertThat(json(refused).get("detail").asString()).isEqualTo(RETIRED_DETAIL);
            assertThat(refused.getResponse().getContentAsString()).doesNotContain(accession);
        }
        assertThat(count("result")).isEqualTo(results);
        assertThat(count("audit_event")).isEqualTo(audits);
        // The same sample takes a result of a current test.
        assertThat(enterResult(
                                SEROLOGY_ENTRY,
                                resultBody(
                                        "serology",
                                        accession,
                                        "hiv_rapid",
                                        1,
                                        Map.of("result", "NEGATIVE", "kit_lot", "HIVR-2611")))
                        .get("test")
                        .asString())
                .isEqualTo("hiv_rapid");
    }

    /**
     * Another department's user gets 403 for a result on a retired test (the permission check on the department in the
     * body comes first), never 409, so the answer says nothing about the test.
     */
    @Test
    void anotherDepartmentsUserIsRefusedBeforeTheRetiredCheck() throws Exception {
        MvcResult foreign = postAs(
                HAEM_CHEM_ENTRY,
                RESULTS,
                resultBody(
                        "serology",
                        newAccession(SEROLOGY_ENTRY, "serology"),
                        "dengue_ns1",
                        2,
                        Map.of("result", "NEG", "method", "RDT", "kit_lot", "RDT-0425")));

        assertThat(foreign.getResponse().getStatus()).isEqualTo(403);
        assertThat(foreign.getResponse().getContentAsString()).doesNotContain(RETIRED_DETAIL);
    }

    /**
     * Privacy review round 1: the retired check never runs before the access checks. A Haem/Chem user adding a reading
     * to a stored Serology run of a retired test gets 404 (the run is not theirs to see); the Admin, read-only for
     * laboratory data (D36), gets 403 for a result and a QC run on a retired test. Nothing is written.
     */
    @Test
    void accessIsCheckedBeforeTheRetiredTest() throws Exception {
        LocalDate d0 = pastQcWindow();
        UUID lot = kitLot(d0, "dengue_ns1", "Positive control", "POS");
        Instant stored = at(d0, 8);
        QcWriteResult run =
                run(SEROLOGY_ENTRY, SEROLOGY, "dengue_ns1", stored, NewReading.categorical(lot, "POS", stored));
        long results = count("result");
        long runs = count("qc_run");
        long readings = count("qc_measurement");

        MvcResult foreignReading = postWithKey(
                HAEM_CHEM_ENTRY,
                "/api/v1/qc/runs/" + run.runId() + "/readings",
                Map.of("lotId", lot.toString(), "value", "NEG"),
                issueKey(HAEM_CHEM_ENTRY, "qc_run", "haem-chem"));
        MvcResult adminResult = postAs(
                ADMIN,
                RESULTS,
                resultBody(
                        "serology",
                        newAccession(SEROLOGY_ENTRY, "serology"),
                        "hiv_screen",
                        1,
                        Map.of("result", "NON_REACTIVE", "method", "RDT", "kit_lot", "HIV-2611-B")));
        MvcResult adminRun = postWithKey(
                ADMIN,
                "/api/v1/qc/runs",
                Map.of(
                        "department",
                        "serology",
                        "testCode",
                        "dengue_ns1",
                        "runAt",
                        at(d0, 9).toString(),
                        "readings",
                        List.of(Map.of("lotId", lot.toString(), "value", "POS"))),
                UUID.randomUUID().toString());

        assertThat(foreignReading.getResponse().getStatus())
                .as(foreignReading.getResponse().getContentAsString())
                .isEqualTo(404);
        assertThat(adminResult.getResponse().getStatus())
                .as(adminResult.getResponse().getContentAsString())
                .isEqualTo(403);
        assertThat(adminRun.getResponse().getStatus())
                .as(adminRun.getResponse().getContentAsString())
                .isEqualTo(403);
        for (MvcResult refused : List.of(foreignReading, adminResult, adminRun)) {
            assertThat(refused.getResponse().getContentAsString()).doesNotContain(RETIRED_DETAIL);
        }
        assertThat(count("result")).isEqualTo(results);
        assertThat(count("qc_run")).isEqualTo(runs);
        assertThat(count("qc_measurement")).isEqualTo(readings);
    }

    /**
     * Codex review round 1: a stored run of a retired kit keeps its lot's original expectation (POS), so a reading of
     * NEG stays rejected after the retirement, and its open review can still be closed with a corrective action, which
     * is audited like any other.
     */
    @Test
    void aRejectedRunOfARetiredKitKeepsItsVerdictAndCanStillBeClosed() throws Exception {
        LocalDate d0 = pastQcWindow();
        UUID lot = kitLot(d0, "dengue_ns1", "Positive control", "POS");
        Instant stored = at(d0, 8);
        QcWriteResult run =
                run(SEROLOGY_ENTRY, SEROLOGY, "dengue_ns1", stored, NewReading.categorical(lot, "NEG", stored));

        JsonNode before = json(getAs(SEROLOGY_HEAD, "/api/v1/qc/runs/" + run.runId()));
        assertThat(before.get("test").asString()).isEqualTo("dengue_ns1");
        assertThat(before.get("status").asString()).isEqualTo("REJECTED");
        assertThat(before.get("reviewState").asString()).isEqualTo("OPEN");
        assertThat(before.at("/readings/0/expectedValue").asString()).isEqualTo("POS");
        assertThat(before.at("/readings/0/violations/0").asString()).isEqualTo("KIT_CONTROL_MISMATCH");
        long audits = auditRows(run.runId());

        MvcResult closed = postWithKey(
                SEROLOGY_HEAD,
                "/api/v1/qc/runs/" + run.runId() + "/corrective-actions",
                Map.of("action", "Opened a new positive control vial and re-ran the kit controls; both as expected."),
                issueKey(SEROLOGY_HEAD, "qc_corrective_action", "serology"));

        assertThat(closed.getResponse().getStatus())
                .as(closed.getResponse().getContentAsString())
                .isEqualTo(201);
        JsonNode after = json(getAs(SEROLOGY_HEAD, "/api/v1/qc/runs/" + run.runId()));
        assertThat(after.get("status").asString()).as("the verdict stays").isEqualTo("REJECTED");
        assertThat(after.get("reviewState").asString()).isEqualTo("CLOSED");
        assertThat(auditRows(run.runId())).isEqualTo(audits + 1);
    }

    // ---- historical lookups: results, metrics, export, audit ----

    @Test
    void storedResultsOfRetiredTestsAreListedReadMeasuredExportedAndAudited() throws Exception {
        LocalDate d0 = nextWindow();
        List<StoredResult> stored = store(
                qualitative(SEROLOGY, "dengue_ns1", at(d0, 9), "POS", 4),
                qualitative(SEROLOGY, "dengue_ns1", at(d0, 10), "EQV", 4),
                qualitative(SEROLOGY, "hiv_screen", at(d0, 11), "INDETERMINATE", 2),
                qualitative(SEROLOGY, "dengue_igm", at(d0, 12), "POSITIVE", 4),
                qualitative(SEROLOGY, "dengue_igm", at(d0, 13), "NEGATIVE", 4));
        String window = "&from=" + at(d0, 0) + "&to=" + at(d0.plusDays(1), 0);

        // A filter by a retired code (an old link) lists its results with their test name.
        JsonNode filtered = json(getAs(SEROLOGY_ENTRY, RESULTS + "?department=serology&test=dengue_ns1" + window));
        assertThat(filtered.get("items")).hasSize(2).allSatisfy(item -> {
            assertThat(item.get("test").asString()).isEqualTo("dengue_ns1");
            assertThat(item.get("testName").asString()).isEqualTo("Dengue NS1 antigen");
        });
        JsonNode all = json(getAs(SEROLOGY_HEAD, RESULTS + "?department=serology" + window));
        Set<String> listed = new HashSet<>();
        all.get("items").forEach(item -> listed.add(item.get("test").asString()));
        assertThat(all.get("items")).hasSize(5);
        assertThat(listed).containsExactlyInAnyOrder("dengue_ns1", "hiv_screen", "dengue_igm");
        JsonNode one = json(getAs(DIRECTOR, RESULTS + "/" + stored.get(2).resultId()));
        assertThat(one.get("test").asString()).isEqualTo("hiv_screen");
        assertThat(one.get("testName").asString()).isEqualTo("HIV screen");
        assertThat(one.get("interpretation").asString()).isEqualTo("INDETERMINATE");

        // Metrics keep the retired test's label and its own positivity rule (EQV and INDETERMINATE left out).
        String period = period(d0, 1);
        JsonNode byTest =
                metricOk(SEROLOGY_HEAD, "results.positivity_rate", "department=serology&groupBy=test&" + period);
        Map<String, JsonNode> points = points(byTest);
        assertThat(points.get("dengue_ns1").get("label").asString()).isEqualTo("Dengue NS1 antigen");
        assertThat(points.get("dengue_ns1").at("/value/rate/numerator").asLong())
                .isEqualTo(1);
        assertThat(points.get("dengue_ns1").at("/value/rate/denominator").asLong())
                .isEqualTo(1);
        assertThat(points.get("hiv_screen").get("label").asString()).isEqualTo("HIV screen");
        assertThat(points.get("hiv_screen").at("/value/rate/denominator").asLong())
                .isZero();
        assertThat(points.get("dengue_igm").at("/value/rate/denominator").asLong())
                .isEqualTo(2);
        assertThat(metricOk(SEROLOGY_HEAD, "results.volume", "department=serology&test=hiv_screen&" + period)
                        .at("/value/count")
                        .asLong())
                .isEqualTo(1);
        assertThat(metricOk(SEROLOGY_HEAD, "results.volume", "department=serology&" + period)
                        .at("/value/count")
                        .asLong())
                .as("the department's volume counts every stored result")
                .isEqualTo(5);

        // The export holds the rows with their test names, and a positivity line per test with rows here.
        MvcResult csv = getAs(SEROLOGY_HEAD, "/api/v1/exports/csv?department=serology&from=" + d0 + "&to=" + d0);
        assertThat(csv.getResponse().getStatus()).isEqualTo(200);
        String text = new String(csv.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        assertThat(text).contains("dengue_ns1", "Dengue NS1 antigen", "hiv_screen", "HIV screen", "Dengue IgM ELISA");
        for (StoredResult result : stored) {
            assertThat(text).doesNotContain(result.patientCode()).doesNotContain(result.accessionNo());
        }

        // The audit log lists an event of a retired test's result like any other (metadata only).
        UUID event = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO audit_event (id, event_id, occurred_at, actor_id, action, entity_type, entity_id,
                                                 department_id, diff)
                        VALUES (:id, :event, :at, :actor, 'RESULT_RECORDED', 'RESULT', :result, :department,
                                CAST(:diff AS jsonb))
                        """)
                .param("id", UUID.randomUUID())
                .param("event", event)
                .param("at", SqlFixtures.utc(at(d0, 9).plusSeconds(60)))
                .param("actor", userId(SEROLOGY_ENTRY))
                .param("result", stored.getFirst().resultId())
                .param("department", SEROLOGY)
                .param(
                        "diff",
                        "{\"testDefinitionId\": \"" + testId(SEROLOGY, "dengue_ns1") + "\", \"formSchemaVersion\": 2}")
                .update();
        JsonNode audit = json(getAs(
                DIRECTOR, "/api/v1/audit-events?department=serology&action=RESULT_RECORDED&from=" + d0 + "&to=" + d0));
        assertThat(audit.get("items")).hasSize(1);
        assertThat(audit.at("/items/0/actor").asString()).isEqualTo(SEROLOGY_ENTRY);
        assertThat(audit.at("/items/0/department/code").asString()).isEqualTo("serology");
    }

    // ---- QC ----

    @Test
    void qcRefusesNewRunsAndReadingsOnARetiredTestButKeepsItsHistory() throws Exception {
        LocalDate d0 = pastQcWindow();
        UUID lot = kitLot(d0, "dengue_ns1", "Positive control", "POS");
        Instant stored = at(d0, 8);
        QcWriteResult run =
                run(SEROLOGY_ENTRY, SEROLOGY, "dengue_ns1", stored, NewReading.categorical(lot, "POS", stored));
        long runs = count("qc_run");
        long readings = count("qc_measurement");

        MvcResult newRun = postWithKey(
                SEROLOGY_ENTRY,
                "/api/v1/qc/runs",
                Map.of(
                        "department",
                        "serology",
                        "testCode",
                        "dengue_ns1",
                        "runAt",
                        at(d0, 9).toString(),
                        "readings",
                        List.of(Map.of("lotId", lot.toString(), "value", "POS"))),
                issueKey(SEROLOGY_ENTRY, "qc_run", "serology"));
        MvcResult addedReading = postWithKey(
                SEROLOGY_HEAD,
                "/api/v1/qc/runs/" + run.runId() + "/readings",
                Map.of("lotId", lot.toString(), "value", "NEG"),
                issueKey(SEROLOGY_HEAD, "qc_run", "serology"));

        for (MvcResult refused : List.of(newRun, addedReading)) {
            assertThat(refused.getResponse().getStatus())
                    .as(refused.getResponse().getContentAsString())
                    .isEqualTo(409);
            assertThat(json(refused).get("detail").asString()).isEqualTo(RETIRED_DETAIL);
        }
        assertThat(count("qc_run")).isEqualTo(runs);
        assertThat(count("qc_measurement")).isEqualTo(readings);

        // The QC run form's lots (no test named) leave the retired test out; naming it lists its lots.
        JsonNode formLots = json(getAs(SEROLOGY_ENTRY, "/api/v1/qc/lots?department=serology"));
        formLots.forEach(item -> assertThat(item.get("test").asString()).isNotIn("dengue_ns1", "hiv_screen"));
        List<String> named = new ArrayList<>();
        json(getAs(SEROLOGY_ENTRY, "/api/v1/qc/lots?department=serology&test=dengue_ns1"))
                .forEach(item -> named.add(item.get("id").asString()));
        assertThat(named).contains(lot.toString());
        // Its stored runs stay readable, by list and by id.
        List<String> listedRuns = new ArrayList<>();
        json(getAs(SEROLOGY_HEAD, "/api/v1/qc/runs?department=serology&test=dengue_ns1&size=200"))
                .get("items")
                .forEach(item -> listedRuns.add(item.get("id").asString()));
        assertThat(listedRuns).contains(run.runId().toString());
        JsonNode one = json(getAs(DIRECTOR, "/api/v1/qc/runs/" + run.runId()));
        assertThat(one.get("test").asString()).isEqualTo("dengue_ns1");
        assertThat(one.get("status").asString()).isEqualTo("ACCEPTED");
    }

    /**
     * The kit controls moved to the new tests (S2.15): a dengue IgM positive control that reads NEGATIVE fails the run
     * (the planted demo problem), and an HIV rapid run whose controls read their codes passes.
     */
    @Test
    void theNewKitsExpectTheirPositiveAndNegativeCodes() throws Exception {
        LocalDate d0 = pastQcWindow();
        UUID dengueLot = kitLot(d0, "dengue_igm", "Positive control", "POSITIVE");
        UUID hivPositive = kitLot(d0, "hiv_rapid", "Positive control", "POSITIVE");
        UUID hivNegative = kitLot(d0, "hiv_rapid", "Negative control", "NEGATIVE");

        String token = tokenFor(SEROLOGY_ENTRY);
        String first = issueKey(SEROLOGY_ENTRY, "qc_run", "serology");
        MvcResult failed = postWithKey(
                SEROLOGY_ENTRY,
                "/api/v1/qc/runs",
                Map.of(
                        "department",
                        "serology",
                        "testCode",
                        "dengue_igm",
                        "runAt",
                        at(d0, 9).toString(),
                        "readings",
                        List.of(Map.of("lotId", dengueLot.toString(), "value", "NEGATIVE"))),
                first);
        // One open save per user: the first is settled before the next key is issued.
        settle(token, first);
        String second = issueKey(SEROLOGY_ENTRY, "qc_run", "serology");
        MvcResult passed = postWithKey(
                SEROLOGY_ENTRY,
                "/api/v1/qc/runs",
                Map.of(
                        "department",
                        "serology",
                        "testCode",
                        "hiv_rapid",
                        "runAt",
                        at(d0, 10).toString(),
                        "readings",
                        List.of(
                                Map.of("lotId", hivPositive.toString(), "value", "POSITIVE"),
                                Map.of("lotId", hivNegative.toString(), "value", "NEGATIVE"))),
                second);

        assertThat(failed.getResponse().getStatus())
                .as(failed.getResponse().getContentAsString())
                .isEqualTo(201);
        assertThat(json(failed).get("status").asString()).isEqualTo("REJECTED");
        assertThat(json(failed).at("/readings/0/expectedValue").asString()).isEqualTo("POSITIVE");
        assertThat(json(failed).at("/readings/0/violations/0").asString()).isEqualTo("KIT_CONTROL_MISMATCH");
        assertThat(passed.getResponse().getStatus())
                .as(passed.getResponse().getContentAsString())
                .isEqualTo(201);
        assertThat(json(passed).get("status").asString()).isEqualTo("ACCEPTED");
        assertThat(json(passed).get("readings")).hasSize(2);
    }

    // ---- helpers ----

    /** A kit control lot of the Serology test, in use from 10 days before {@code d0} to 10 days after. */
    private UUID kitLot(LocalDate d0, String test, String control, String expected) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, control_name, lot_no,
                                            expected_value, valid_from, valid_to)
                        VALUES (:id, :department, :test, 'CATEGORICAL', :control, :lotNo, :expected, :from, :to)
                        """)
                .param("id", id)
                .param("department", SEROLOGY)
                .param("test", testId(SEROLOGY, test))
                .param("control", control)
                .param("lotNo", "RET-" + Long.toString(System.nanoTime(), 36).toUpperCase(Locale.ROOT))
                .param("expected", expected)
                .param("from", SqlFixtures.utc(at(d0.minusDays(10), 0)))
                .param("to", SqlFixtures.utc(at(d0.plusDays(10), 0)))
                .update();
        return id;
    }

    private static final AtomicInteger NEXT_PAST_QC_WINDOW = new AtomicInteger();

    /**
     * A day in 2000 for the QC tests of this class, four weeks apart: QC entry refuses a run in the future, and
     * {@link #nextWindow()} (from 2001, 20 weeks per call across every metric test class) passes today once enough
     * classes ran before this one. Before 2001 (and its previous periods) no other test's window sees these runs.
     */
    private static LocalDate pastQcWindow() {
        return LocalDate.of(2000, 2, 7).plusWeeks(4L * NEXT_PAST_QC_WINDOW.getAndIncrement());
    }

    /** Audit rows of corrective actions on the run, in Serology. */
    private long auditRows(UUID runId) {
        return jdbc.sql("""
                        SELECT count(*) FROM audit_event
                         WHERE action = 'QC_CORRECTIVE_ACTION_RECORDED' AND entity_type = 'QC_RUN'
                           AND entity_id = :run AND department_id = :department
                        """)
                .param("run", runId)
                .param("department", SEROLOGY)
                .query(Long.class)
                .single();
    }

    private long count(String table) {
        return jdbc.sql("SELECT count(*) FROM " + table).query(Long.class).single();
    }

    private static List<String> codes(JsonNode tests) {
        List<String> codes = new ArrayList<>();
        tests.forEach(test -> codes.add(test.get("code").asString()));
        return codes;
    }

    private static Map<String, JsonNode> points(JsonNode metric) {
        Map<String, JsonNode> points = new java.util.LinkedHashMap<>();
        metric.get("series").forEach(point -> points.put(point.get("key").asString(), point));
        return points;
    }
}
