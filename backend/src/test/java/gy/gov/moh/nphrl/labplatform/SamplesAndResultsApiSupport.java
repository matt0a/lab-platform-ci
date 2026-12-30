package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Helpers for the sample and result endpoint tests of step S1.8 (and S1.8b, S1.13b): request bodies with synthetic
 * codes, authenticated POSTs, server-issued operation keys, and row counts to prove that a refused request wrote
 * nothing. Shares the {@link DepartmentIsolationIT} context and database, so rows accumulate: tests compare counts
 * before and after one request, or look at the rows they created.
 *
 * <p>Creates need a key issued by {@code POST /api/v1/operations}, and a user gets no new key of a department and
 * kind while an earlier one is unresolved. {@link #postAs} therefore does what the frontend does: issue, send, then
 * settle the key (abandon, which leaves a completed one completed, and acknowledge). Tests that send their own keys
 * use {@link #issueKey} and {@link #postWithKey}; every test starts with all operations settled
 * ({@link #settleAllOperations}).
 *
 * <p>No helper here describes an assertion with an answer's body: a created record holds a patient code and an accession
 * number, and the test log is public (privacy review of unit M4-C3b).
 */
public abstract class SamplesAndResultsApiSupport extends DepartmentIsolationIT {

    public static final String SAMPLES = "/api/v1/samples";
    public static final String RESULTS = "/api/v1/results";
    public static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    public static final String OPERATIONS = "/api/v1/operations";

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String PATIENT_CODE_ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";

    /**
     * Every operation of every user is resolved and acknowledged before each test (plain SQL), so a key left open by
     * an earlier test never blocks the next one's {@code issueOperation}.
     */
    @BeforeEach
    void settleAllOperations() {
        jdbc.sql("""
                UPDATE operation SET status = 'ABANDONED', resolved_at = greatest(clock_timestamp(), issued_at)
                 WHERE status = 'ISSUED'
                """).update();
        jdbc.sql("""
                UPDATE operation SET acknowledged_at = greatest(clock_timestamp(), resolved_at)
                 WHERE acknowledged_at IS NULL
                """).update();
    }

    /**
     * {@code POST path} as {@code username} the way the frontend sends a save: a key issued for the body's
     * department and the path's kind, then the request, then the key settled (abandoned if nothing committed, and
     * acknowledged) whatever happened. When no key can be issued (no permission there, or a body without a
     * department), a random key is sent, which the endpoint refuses (403 for a department the user cannot create
     * in, 400 otherwise).
     */
    protected MvcResult postAs(String username, String path, Object body) throws Exception {
        String token = tokenFor(username);
        String key = tryIssue(token, kindOf(path), departmentOf(body));
        if (key == null) {
            return postWithTokenAndKey(token, path, body, UUID.randomUUID().toString());
        }
        try {
            return postWithTokenAndKey(token, path, body, key);
        } finally {
            settle(token, key);
        }
    }

    /** A key issued to {@code username} for {@code kind} ({@code sample}/{@code result}) in {@code department}. */
    protected String issueKey(String username, String kind, String department) throws Exception {
        return issueKeyWithToken(tokenFor(username), kind, department);
    }

    protected String issueKeyWithToken(String token, String kind, String department) throws Exception {
        MvcResult issued = issueWithToken(token, kind, department);
        assertThat(issued.getResponse().getStatus())
                .as("operation key: the answer's status")
                .isEqualTo(201);
        return json(issued).get("key").asString();
    }

    /** {@code POST /api/v1/operations} as is. */
    protected MvcResult issueWithToken(String token, String kind, String department) throws Exception {
        return mockMvc.perform(post(OPERATIONS)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("kind", kind, "department", department))))
                .andReturn();
    }

    /** {@code POST /api/v1/operations/{key}/<action>} ({@code abandon} or {@code ack}). */
    protected MvcResult operationAction(String token, String key, String action) throws Exception {
        return mockMvc.perform(post(OPERATIONS + "/" + key + "/" + action)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andReturn();
    }

    /** Abandons (a no-op once completed) and acknowledges {@code key}; quietly does nothing for an unavailable key. */
    protected void settle(String token, String key) throws Exception {
        if (operationAction(token, key, "abandon").getResponse().getStatus() == 200) {
            assertThat(operationAction(token, key, "ack").getResponse().getStatus())
                    .isEqualTo(200);
        }
    }

    private String tryIssue(String token, String kind, String department) throws Exception {
        if (kind == null || department == null) {
            return null;
        }
        MvcResult issued = issueWithToken(token, kind, department);
        return issued.getResponse().getStatus() == 201 ? json(issued).get("key").asString() : null;
    }

    private static String kindOf(String path) {
        return switch (path) {
            case SAMPLES -> "sample";
            case RESULTS -> "result";
            default -> null;
        };
    }

    private static String departmentOf(Object body) {
        return body instanceof Map<?, ?> map && map.get("department") instanceof String department ? department : null;
    }

    /** {@code POST path} as {@code username} with the given idempotency key (null: no header). */
    protected MvcResult postWithKey(String username, String path, Object body, String key) throws Exception {
        return postWithTokenAndKey(tokenFor(username), path, body, key);
    }

    protected MvcResult postWithTokenAndKey(String token, String path, Object body, String key) throws Exception {
        var request = post(path)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body instanceof String text ? text : jsonMapper.writeValueAsString(body));
        if (key != null) {
            request.header(IDEMPOTENCY_KEY, key);
        }
        return mockMvc.perform(request).andReturn();
    }

    /** {@code POST /api/v1/samples/lookup} with the accession number in the body (D37). */
    protected MvcResult lookupAs(String username, String accessionNo) throws Exception {
        return lookupWithToken(tokenFor(username), accessionNo);
    }

    protected MvcResult lookupWithToken(String token, String accessionNo) throws Exception {
        return mockMvc.perform(post(SAMPLES + "/lookup")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("accessionNo", accessionNo))))
                .andReturn();
    }

    // ---- synthetic test users with chosen grants ----

    /** A role with only QC_READ (created once per database): makes a department visible without any write. */
    protected static final String QC_READER_ROLE = "TEST_QC_READER";

    /**
     * A fresh enabled user (role-style login {@code <prefix><unique>}) with the given per-department roles, e.g.
     * {@code DATA_ENTRY} in Serology and {@link #QC_READER_ROLE} in Haem/Chem; returns the username.
     */
    protected String testUser(String prefix, Map<UUID, List<String>> roles) {
        ensureQcReaderRole();
        String username = prefix + Long.toString(System.nanoTime(), 36).toLowerCase(java.util.Locale.ROOT);
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO app_user (id, username, password_hash, display_name, enabled, created_at)
                        VALUES (:id, :username, :hash, 'Synthetic test user (test only)', true, now())
                        """)
                .param("id", id)
                .param("username", username)
                .param("hash", new BCryptPasswordEncoder().encode(SEED_PASSWORD))
                .update();
        roles.forEach((department, codes) -> codes.forEach(code -> grant(username, department, code)));
        return username;
    }

    /** Grants {@code roleCode} in {@code department} and clears the authorisation cache. */
    protected void grant(String username, UUID department, String roleCode) {
        jdbc.sql("""
                        INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                        SELECT :id, :user, :department, r.id, r.all_departments FROM role r WHERE r.code = :role
                        ON CONFLICT DO NOTHING
                        """)
                .param("id", UUID.randomUUID())
                .param("user", userId(username))
                .param("department", department)
                .param("role", roleCode)
                .update();
        identityLookup.evictAll();
    }

    /** Removes the user's grant of {@code roleCode} in {@code department} and clears the authorisation cache. */
    protected void revoke(String username, UUID department, String roleCode) {
        jdbc.sql("""
                        DELETE FROM user_department_role
                         WHERE user_id = :user AND department_id = :department
                           AND role_id = (SELECT id FROM role WHERE code = :role)
                        """)
                .param("user", userId(username))
                .param("department", department)
                .param("role", roleCode)
                .update();
        identityLookup.evictAll();
    }

    private void ensureQcReaderRole() {
        jdbc.sql("""
                        INSERT INTO role (id, code, name, all_departments)
                        VALUES (:id, 'TEST_QC_READER', 'QC reader (test only)', false)
                        ON CONFLICT (code) DO NOTHING
                        """).param("id", UUID.randomUUID()).update();
        jdbc.sql("""
                        INSERT INTO role_permission (role_id, permission_id)
                        SELECT r.id, p.id FROM role r, permission p
                         WHERE r.code = 'TEST_QC_READER' AND p.code = 'QC_READ'
                        ON CONFLICT DO NOTHING
                        """).update();
    }

    /** Waits until a session is blocked on a lock while running a statement that matches {@code pattern}. */
    protected void awaitBlockedOn(String pattern) throws InterruptedException {
        java.time.Instant deadline = java.time.Instant.now().plus(java.time.Duration.ofSeconds(30));
        while (java.time.Instant.now().isBefore(deadline)) {
            long waiting =
                    jdbc.sql("""
                            SELECT count(*) FROM pg_stat_activity
                             WHERE wait_event_type = 'Lock' AND query ILIKE :pattern
                            """).param("pattern", pattern).query(Long.class).single();
            if (waiting > 0) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("no session blocked on " + pattern);
    }

    /** The statement a create, an abandon or an acknowledgement waits on while another holds the operation row. */
    protected static final String OPERATION_ROW_LOCK = "%FROM operation%FOR UPDATE%";

    // ---- lock holders (S2.6a, S2.13) ----

    @org.springframework.beans.factory.annotation.Autowired
    private javax.sql.DataSource pool;

    /**
     * A connection of its own, in an open transaction, after running {@code sql} with {@code params}: a
     * {@code SELECT ... FOR UPDATE} that must lock a row, or an insert or update of exactly one row, or a session-level
     * advisory lock. The locks are held until the connection rolls back or is closed (closing rolls back).
     */
    protected java.sql.Connection holdLock(String sql, Object... params) throws java.sql.SQLException {
        java.sql.Connection connection = pool.getConnection();
        try {
            connection.setAutoCommit(false);
            try (java.sql.PreparedStatement statement = connection.prepareStatement(sql)) {
                for (int i = 0; i < params.length; i++) {
                    statement.setObject(i + 1, params[i]);
                }
                if (statement.execute()) {
                    try (java.sql.ResultSet rows = statement.getResultSet()) {
                        assertThat(rows.next())
                                .as("the holder locked a row: %s", sql)
                                .isTrue();
                    }
                } else {
                    assertThat(statement.getUpdateCount())
                            .as("the holder wrote a row: %s", sql)
                            .isEqualTo(1);
                }
            }
            return connection;
        } catch (java.sql.SQLException | RuntimeException | AssertionError failure) {
            connection.rollback();
            connection.close();
            throw failure;
        }
    }

    /** Every idle connection of the pool (taken all at once) is back at the server default: no lock timeout. */
    protected void assertLockTimeoutNotKeptOnPooledConnections() throws java.sql.SQLException {
        com.zaxxer.hikari.HikariDataSource hikari = pool.unwrap(com.zaxxer.hikari.HikariDataSource.class);
        int idle = hikari.getHikariPoolMXBean().getIdleConnections();
        List<java.sql.Connection> taken = new java.util.ArrayList<>();
        try {
            for (int i = 0; i < idle; i++) {
                taken.add(pool.getConnection());
            }
            for (java.sql.Connection connection : taken) {
                try (java.sql.PreparedStatement show = connection.prepareStatement("SHOW lock_timeout");
                        java.sql.ResultSet value = show.executeQuery()) {
                    value.next();
                    assertThat(value.getString(1)).isEqualTo("0");
                }
            }
        } finally {
            for (java.sql.Connection connection : taken) {
                connection.close();
            }
        }
        assertThat(taken).isNotEmpty();
    }

    /** The status of an operation (by plain SQL). */
    protected String operationStatus(String key) {
        return jdbc.sql("SELECT status FROM operation WHERE id = :key")
                .param("key", UUID.fromString(key))
                .query(String.class)
                .single();
    }

    /** A complete, valid sample registration body for {@code department} (server-generated accession number). */
    protected Map<String, Object> sampleBody(String department) {
        Instant received = Instant.now().minus(2, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("department", department);
        body.put("patientCode", randomPatientCode());
        body.put("sex", "F");
        body.put("ageBand", "25-34");
        body.put("region", 4);
        body.put("collectedAt", received.minus(1, ChronoUnit.HOURS).toString());
        body.put("receivedAt", received.toString());
        body.put("priority", "ROUTINE");
        return body;
    }

    /** Registers a sample as {@code username} (asserting 201) and returns the response body. */
    protected JsonNode registerSample(String username, Map<String, Object> body) throws Exception {
        MvcResult result = postAs(username, SAMPLES, body);
        assertThat(result.getResponse().getStatus())
                .as("sample registration: the answer's status")
                .isEqualTo(201);
        return json(result);
    }

    /** Registers a sample of {@code department} as {@code username} and returns its accession number. */
    protected String newAccession(String username, String department) throws Exception {
        return registerSample(username, sampleBody(department))
                .get("accessionNo")
                .asString();
    }

    /** A result entry body. */
    protected Map<String, Object> resultBody(
            String department, String accessionNo, String test, int version, Map<String, Object> attributes) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("department", department);
        body.put("accessionNo", accessionNo);
        body.put("test", test);
        body.put("formSchemaVersion", version);
        body.put("attributes", attributes);
        return body;
    }

    /** Enters a result as {@code username} (asserting 201) and returns the response body. */
    protected JsonNode enterResult(String username, Map<String, Object> body) throws Exception {
        MvcResult result = postAs(username, RESULTS, body);
        assertThat(result.getResponse().getStatus())
                .as("result entry: the answer's status")
                .isEqualTo(201);
        return json(result);
    }

    // ---- Microbiology cultures (S3b.4; shared with the CRE alert tests of S3b.11) ----

    /** Registers a Microbiology sample from an illustrative facility and returns its accession number. */
    protected String microAccession(String user) throws Exception {
        Map<String, Object> body = sampleBody("micro");
        body.put("facilityCode", "NARH");
        return registerSample(user, body).get("accessionNo").asString();
    }

    /**
     * The culture's current form version: 3 since S3b.13 U1c (per-antibiotic susceptibility results; it was 2 from
     * S3.13 U2, the bench worksheets' wording). v1 and v2 are frozen (D31), and entry on them is refused as out of date.
     * {@code CultureEntryIT} checks both.
     */
    protected static final int CULTURE_FORM_VERSION = 3;

    /** A culture entry body (Microbiology, test {@code culture}, the current form version). */
    protected Map<String, Object> cultureBody(String accession, Object attributes) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("department", "micro");
        body.put("accessionNo", accession);
        body.put("test", "culture");
        body.put("formSchemaVersion", CULTURE_FORM_VERSION);
        body.put("attributes", attributes);
        return body;
    }

    /** Culture attributes with an organism isolated from {@code specimen} and the given isolates. */
    @SafeVarargs
    protected static Map<String, Object> culture(String specimen, Map<String, Object>... entries) {
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put("specimen", specimen);
        attributes.put("category", "ORGANISM_ISOLATED");
        attributes.put("isolates", List.of(entries));
        return attributes;
    }

    /** One isolate; {@code phenotypes} null leaves the field out. */
    protected static Map<String, Object> isolate(String organism, boolean screenComplete, List<String> phenotypes) {
        Map<String, Object> isolate = new LinkedHashMap<>();
        isolate.put("organism", organism);
        isolate.put("screen_complete", screenComplete);
        if (phenotypes != null) {
            isolate.put("phenotypes", phenotypes);
        }
        return isolate;
    }

    /** The accession number of a sample (by plain SQL). */
    protected String accessionOf(UUID sampleId) {
        return jdbc.sql("SELECT accession_no FROM sample WHERE id = :id")
                .param("id", sampleId)
                .query(String.class)
                .single();
    }

    /** Row counts of every table a sample or result create writes. */
    protected RowCounts counts() {
        return new RowCounts(
                count("patient"),
                count("sample"),
                count("result"),
                count("audit_event"),
                tableExists("idempotency_record") ? count("idempotency_record") : 0);
    }

    private long count(String table) {
        return jdbc.sql("SELECT count(*) FROM " + table).query(Long.class).single();
    }

    private boolean tableExists(String table) {
        return jdbc.sql("SELECT to_regclass(:table) IS NOT NULL")
                .param("table", "public." + table)
                .query(Boolean.class)
                .single();
    }

    /** The response body without {@code instance} (the request path), for comparing two refusals. */
    protected JsonNode withoutInstance(MvcResult result) throws Exception {
        ObjectNode body = (ObjectNode) json(result);
        body.remove("instance");
        return body;
    }

    protected static String randomPatientCode() {
        StringBuilder code = new StringBuilder("P-");
        for (int i = 0; i < 6; i++) {
            code.append(PATIENT_CODE_ALPHABET.charAt(RANDOM.nextInt(PATIENT_CODE_ALPHABET.length())));
        }
        return code.toString();
    }

    /** A random, well-formed accession number (sequence 0001-9999) on a real calendar day in 2025. */
    protected static String randomAccession() {
        int dayOfYear = 1 + RANDOM.nextInt(365);
        java.time.LocalDate day = java.time.LocalDate.ofYearDay(2025, dayOfYear);
        return "NPHRL-%02d%02d%02d-%04d"
                .formatted(day.getYear() % 100, day.getMonthValue(), day.getDayOfMonth(), 1 + RANDOM.nextInt(9_999));
    }

    /** Counts of the tables a create writes; compare before and after one request. */
    public record RowCounts(long patients, long samples, long results, long auditEvents, long idempotencyRecords) {}
}
