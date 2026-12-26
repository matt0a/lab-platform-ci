package gy.gov.moh.nphrl.labplatform.qc.internal;

import static gy.gov.moh.nphrl.labplatform.SqlFixtures.utc;
import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.SamplesAndResultsApiSupport;
import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * Helpers for the QC endpoint tests of plan S2.6a: a fresh test definition per test (so QC histories never meet), lots
 * with chosen targets and periods of use, request bodies, and requests sent the way the frontend sends a save (a key of
 * kind {@code qc_run} issued first, then settled). Shares the {@code DepartmentIsolationIT} context and database.
 *
 * <p>Numeric lots have SD 1 and a mean of 100 times the level, so a value reads as its z-score plus the mean.
 */
abstract class QcApiSupport extends SamplesAndResultsApiSupport {

    static final String QC_RUNS = "/api/v1/qc/runs";
    static final String QC_LOTS = "/api/v1/qc/lots";
    static final String QC_KIND = "qc_run";

    /** A day well inside every lot's period of use (lots start 30 days earlier). */
    static final Instant T = Instant.parse("2026-10-01T12:00:00Z");

    /** Microbiology's seeded logins (S3b.2): QC_READ in Microbiology only, which has no QC. */
    static final String MICRO_HEAD = "micro.head";

    static final String MICRO_ENTRY = "micro.entry";

    /** A test of the department with a unique code. */
    record QcTest(UUID departmentId, String department, UUID id, String code) {}

    QcTest numericTest(UUID departmentId) {
        String code = "qcapi" + Long.toString(System.nanoTime(), 36);
        UUID id = new SqlFixtures(jdbc).numericTest(departmentId, code, "mmol/L");
        return new QcTest(departmentId, departmentCode(departmentId), id, code);
    }

    QcTest kitTest(UUID departmentId) {
        String code = "qckit" + Long.toString(System.nanoTime(), 36);
        UUID id = new SqlFixtures(jdbc).qualitativeTest(departmentId, code);
        return new QcTest(departmentId, departmentCode(departmentId), id, code);
    }

    /** A numeric lot of {@code level} (mean 100 x level, SD 1), in use from 30 days before {@link #T}. */
    UUID numericLot(QcTest test, int level) {
        return numericLot(test, level, T.minusSeconds(30L * 86_400), null);
    }

    UUID numericLot(QcTest test, int level, Instant validFrom, Instant validTo) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, level, lot_no,
                                            target_mean, target_sd, valid_from, valid_to)
                        VALUES (:id, :department, :test, 'NUMERIC', :level, :lotNo, :mean, 1, :validFrom, :validTo)
                        """)
                .param("id", id)
                .param("department", test.departmentId())
                .param("test", test.id())
                .param("level", level)
                .param("lotNo", "QC-L" + level + "-" + id.toString().substring(0, 8))
                .param("mean", new BigDecimal(100 * level))
                .param("validFrom", utc(validFrom))
                .param("validTo", validTo == null ? null : utc(validTo), java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .update();
        return id;
    }

    /** A kit control lot ({@code name}, expected {@code expected}), in use from 30 days before {@link #T}. */
    UUID kitLot(QcTest test, String name, String expected) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, control_name, lot_no,
                                            expected_value, valid_from)
                        VALUES (:id, :department, :test, 'CATEGORICAL', :name, :lotNo, :expected, :validFrom)
                        """)
                .param("id", id)
                .param("department", test.departmentId())
                .param("test", test.id())
                .param("name", name)
                .param("lotNo", "KIT-" + id.toString().substring(0, 8))
                .param("expected", expected)
                .param("validFrom", utc(T.minusSeconds(30L * 86_400)))
                .update();
        return id;
    }

    /**
     * A limit control lot (S3.13 U4a, D107) of {@code level} named {@code name}, valid strictly {@code side} ({@code
     * BELOW} or {@code ABOVE}) {@code limit}, in use from 30 days before {@link #T}.
     */
    UUID limitLot(QcTest test, int level, String name, String side, String limit) {
        return limitLot(test, level, name, side, limit, T.minusSeconds(30L * 86_400), null);
    }

    UUID limitLot(QcTest test, int level, String name, String side, String limit, Instant validFrom, Instant validTo) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, level, control_name,
                                            lot_no, limit_side, limit_value, valid_from, valid_to)
                        VALUES (:id, :department, :test, 'LIMIT', :level, :name, :lotNo, :side, :limit, :validFrom,
                                :validTo)
                        """)
                .param("id", id)
                .param("department", test.departmentId())
                .param("test", test.id())
                .param("level", level)
                .param("name", name)
                .param("lotNo", "API-HIVE-" + id.toString().substring(0, 8))
                .param("side", side)
                .param("limit", new BigDecimal(limit))
                .param("validFrom", utc(validFrom))
                .param("validTo", validTo == null ? null : utc(validTo), java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .update();
        return id;
    }

    /** The four limit lots of the HIV Ag/Ab ELISA's controls (D107), levels 1 to 4, on {@code test}. */
    List<UUID> elisaLots(QcTest test) {
        return List.of(
                limitLot(test, 1, "Negative control mean", "BELOW", "0.150"),
                limitLot(test, 2, "Highest negative control", "BELOW", "0.170"),
                limitLot(test, 3, "Antibody positive control", "ABOVE", "0.900"),
                limitLot(test, 4, "Antigen positive control", "ABOVE", "0.900"));
    }

    /** One reading of a request body. */
    static Map<String, Object> reading(UUID lotId, Object value) {
        Map<String, Object> reading = new LinkedHashMap<>();
        reading.put("lotId", lotId == null ? null : lotId.toString());
        reading.put("value", value);
        return reading;
    }

    /** A {@code POST /api/v1/qc/runs} body. */
    static Map<String, Object> runBody(QcTest test, Instant runAt, List<Map<String, Object>> readings) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("department", test.department());
        body.put("testCode", test.code());
        body.put("runAt", runAt.toString());
        body.put("readings", readings);
        return body;
    }

    static String readingsPath(UUID runId) {
        return QC_RUNS + "/" + runId + "/readings";
    }

    /**
     * {@code POST path} as {@code username} like the frontend: a {@code qc_run} key issued for {@code department},
     * the request, then the key settled whatever happened. When no key can be issued, a random key is sent.
     */
    MvcResult postQcAs(String username, String path, String department, Object body) throws Exception {
        String token = tokenFor(username);
        MvcResult issued = issueWithToken(token, QC_KIND, department);
        if (issued.getResponse().getStatus() != 201) {
            return postWithTokenAndKey(token, path, body, UUID.randomUUID().toString());
        }
        String key = json(issued).get("key").asString();
        try {
            return postWithTokenAndKey(token, path, body, key);
        } finally {
            settle(token, key);
        }
    }

    /** Enters a run as {@code username} (asserting 201) and returns the response. */
    JsonNode enterRun(String username, QcTest test, Instant runAt, List<Map<String, Object>> readings)
            throws Exception {
        MvcResult result = postQcAs(username, QC_RUNS, test.department(), runBody(test, runAt, readings));
        assertThat(result.getResponse().getStatus())
                .as("QC run entry: %s", result.getResponse().getContentAsString())
                .isEqualTo(201);
        return json(result);
    }

    /** Adds a reading to a run as {@code username} (asserting 201) and returns the run. */
    JsonNode addReading(String username, QcTest test, UUID runId, Map<String, Object> reading) throws Exception {
        MvcResult result = postQcAs(username, readingsPath(runId), test.department(), reading);
        assertThat(result.getResponse().getStatus())
                .as("QC reading: %s", result.getResponse().getContentAsString())
                .isEqualTo(201);
        return json(result);
    }

    /** The field names of a 400 Problem's {@code errors}, in order. */
    List<String> fieldErrors(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(400);
        List<String> fields = new ArrayList<>();
        json(result)
                .get("errors")
                .forEach(error -> fields.add(error.get("field").asString()));
        return fields;
    }

    /**
     * Rows of every table a QC entry writes: the test's runs and readings, its QC audit rows (a reading's row names the
     * test, a run finding's row names the run), and the stored responses overall. The QC audit rows are counted per
     * test because the startup backfill may audit findings of other tests at any time.
     */
    record QcCounts(long runs, long readings, long qcAuditRows, long idempotencyRecords) {}

    QcCounts qcCounts(QcTest test) {
        return new QcCounts(
                count("SELECT count(*) FROM qc_run WHERE test_definition_id = :test", test.id()),
                count("SELECT count(*) FROM qc_measurement WHERE test_definition_id = :test", test.id()),
                count("""
                        SELECT count(*) FROM audit_event
                         WHERE action LIKE 'QC%'
                           AND (diff ->> 'testDefinitionId' = CAST(:test AS text)
                                OR entity_id IN (SELECT id FROM qc_run WHERE test_definition_id = :test))
                        """, test.id()),
                jdbc.sql("SELECT count(*) FROM idempotency_record")
                        .query(Long.class)
                        .single());
    }

    private long count(String sql, UUID test) {
        return jdbc.sql(sql).param("test", test).query(Long.class).single();
    }

    /** The QC audit rows of one run's readings and of the run, by action. */
    List<String> auditActionsOfRun(UUID runId) {
        return jdbc.sql("""
                        SELECT action FROM audit_event
                         WHERE entity_id = :run
                            OR (entity_type = 'QC_MEASUREMENT'
                                AND entity_id IN (SELECT id FROM qc_measurement WHERE qc_run_id = :run))
                         ORDER BY occurred_at, action
                        """).param("run", runId).query(String.class).list();
    }

    /**
     * A test-only role (created once per database) holding exactly {@code permissions}, for tests that need the
     * permissions apart (e.g. QC_ENTER with QC_READ but no RESULT_READ). Returns its code.
     */
    String testRole(String code, String... permissions) {
        jdbc.sql("""
                        INSERT INTO role (id, code, name, all_departments)
                        VALUES (:id, :code, 'Test role (test only)', false)
                        ON CONFLICT (code) DO NOTHING
                        """).param("id", UUID.randomUUID()).param("code", code).update();
        for (String permission : permissions) {
            jdbc.sql("""
                            INSERT INTO role_permission (role_id, permission_id)
                            SELECT r.id, p.id FROM role r, permission p WHERE r.code = :code AND p.code = :permission
                            ON CONFLICT DO NOTHING
                            """).param("code", code).param("permission", permission).update();
        }
        return code;
    }

    /**
     * Evaluates every stored reading of the department that is not evaluated yet, as the backfill would. Other tests
     * of this shared database write raw readings with plain SQL (e.g. {@code departmentRows}) without a data load,
     * and a QC read of the whole department refuses a snapshot holding any of them (S2.6a review, round 2).
     */
    void evaluateStoredReadings(UUID departmentId) {
        QcEvaluationService service = evaluationService;
        List<UUID> tests = jdbc.sql("""
                        SELECT DISTINCT test_definition_id FROM qc_measurement
                         WHERE department_id = :department AND evaluated_at IS NULL
                        """)
                .param("department", departmentId)
                .query(UUID.class)
                .list();
        tests.forEach(test -> gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder.callInDepartmentTask(
                departmentId,
                "qc-api-test",
                java.util.Set.of(gy.gov.moh.nphrl.labplatform.identity.Permission.QC_ENTER),
                () -> service.reevaluate(departmentId, test)));
    }

    @org.springframework.beans.factory.annotation.Autowired
    private QcEvaluationService evaluationService;

    String departmentCode(UUID departmentId) {
        return jdbc.sql("SELECT code FROM department WHERE id = :id")
                .param("id", departmentId)
                .query(String.class)
                .single();
    }

    static UUID id(JsonNode node) {
        return UUID.fromString(node.get("id").asString());
    }
}
