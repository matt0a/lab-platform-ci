package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * An acknowledged corrective action survives a restart (plan S2.6b with the S1.8b set; Codex review of S2.6b, round 1):
 * an action recorded through the real HTTP API is still there after the application context is closed and started
 * again against the same PostgreSQL 17 database. The startup backfill re-walks the test and keeps the review CLOSED;
 * the save is recovered from the server (the operation is COMPLETED and links the action, which reads back exactly as
 * answered); and a retry with the original key gets the original response without a second action, audit row or stored
 * response. Its own throwaway database; all secrets are fake, test-only values.
 */
@Testcontainers
class QcCorrectiveActionRestartIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");

    private static final String JWT_SECRET = "fake-test-only-qc-action-restart-jwt-secret-00000000";
    private static final String SEED_PASSWORD = "fake-test-only-qc-action-restart-password";
    private static final String ACTION = "Re-ran the controls with a fresh vial; within limits (test only).";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void anAcknowledgedCorrectiveActionIsStillThereAfterARestartAndItsKeyStillReplays() throws Exception {
        Instant runAt = Instant.now().minus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        JsonNode acknowledged;
        String runId;
        String key;
        String path;
        String body = JSON.writeValueAsString(Map.of("action", ACTION));
        try (ConfigurableApplicationContext context = start()) {
            UUID lot = insertGlucoseLevel1Lot(runAt.minus(30, ChronoUnit.DAYS));
            String entry = token(context, "haemchem.entry");
            String entryKey = issue(context, entry, "qc_run");
            HttpResponse<String> run = post(
                    context,
                    entry,
                    "/api/v1/qc/runs",
                    JSON.writeValueAsString(Map.of(
                            "department",
                            "haem-chem",
                            "testCode",
                            "glucose",
                            "runAt",
                            runAt.toString(),
                            "readings",
                            List.of(Map.of("lotId", lot.toString(), "value", 5.525)))),
                    entryKey);
            assertThat(run.statusCode()).as(run.body()).isEqualTo(201);
            assertThat(JSON.readTree(run.body()).get("reviewState").asString()).isEqualTo("OPEN");
            runId = JSON.readTree(run.body()).get("id").asString();

            String head = token(context, "haemchem.head");
            key = issue(context, head, "qc_corrective_action");
            path = "/api/v1/qc/runs/" + runId + "/corrective-actions";
            HttpResponse<String> recorded = post(context, head, path, body, key);
            assertThat(recorded.statusCode()).as(recorded.body()).isEqualTo(201);
            acknowledged = JSON.readTree(recorded.body());
            assertThat(acknowledged.get("action").asString()).isEqualTo(ACTION);
        }
        long actionsBefore = count("SELECT count(*) FROM qc_corrective_action");
        long auditBefore = count("SELECT count(*) FROM audit_event WHERE action = 'QC_CORRECTIVE_ACTION_RECORDED'");
        long allAuditBefore = count("SELECT count(*) FROM audit_event");
        long storedBefore = count("SELECT count(*) FROM idempotency_record");

        try (ConfigurableApplicationContext context = start()) {
            String head = token(context, "haemchem.head");
            HttpResponse<String> unresolved = get(context, head, "/api/v1/operations?department=haem-chem");
            assertThat(unresolved.statusCode()).isEqualTo(200);
            JsonNode operation = null;
            for (JsonNode candidate : JSON.readTree(unresolved.body())) {
                if (candidate.get("key").asString().equals(key)) {
                    operation = candidate;
                }
            }
            assertThat(operation).as("the save is recovered from the server").isNotNull();
            assertThat(operation.get("kind").asString()).isEqualTo("qc_corrective_action");
            assertThat(operation.get("status").asString()).isEqualTo("COMPLETED");
            assertThat(operation.get("statusCode").asInt()).isEqualTo(201);
            String href = operation.at("/resource/href").asString();
            assertThat(href)
                    .isEqualTo("/api/v1/qc/corrective-actions/"
                            + acknowledged.get("id").asString());
            // QC reads answer 503 until the startup backfill has walked the stored readings.
            await().atMost(Duration.ofSeconds(60))
                    .pollInterval(Duration.ofMillis(250))
                    .until(() -> get(context, head, href).statusCode() == 200);

            HttpResponse<String> recovered = get(context, head, href);
            HttpResponse<String> replay = post(context, head, path, body, key);
            HttpResponse<String> runAfter = get(context, head, "/api/v1/qc/runs/" + runId);

            assertThat(JSON.readTree(recovered.body())).isEqualTo(acknowledged);
            assertThat(replay.statusCode()).isEqualTo(201);
            assertThat(JSON.readTree(replay.body())).isEqualTo(acknowledged);
            assertThat(runAfter.statusCode()).isEqualTo(200);
            assertThat(JSON.readTree(runAfter.body()).get("reviewState").asString())
                    .as("the startup backfill keeps the review closed")
                    .isEqualTo("CLOSED");
            assertThat(JSON.readTree(runAfter.body()).get("status").asString()).isEqualTo("REJECTED");
        }
        assertThat(count("SELECT count(*) FROM qc_corrective_action"))
                .isEqualTo(actionsBefore)
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM audit_event WHERE action = 'QC_CORRECTIVE_ACTION_RECORDED'"))
                .isEqualTo(auditBefore)
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM audit_event")).isEqualTo(allAuditBefore);
        assertThat(count("SELECT count(*) FROM idempotency_record"))
                .as("the run's and the action's stored responses")
                .isEqualTo(storedBefore)
                .isEqualTo(2);
        assertThat(count("SELECT count(*) FROM qc_run WHERE review_state = 'CLOSED'"))
                .isEqualTo(1);
    }

    private static ConfigurableApplicationContext start() {
        SpringApplication application = new SpringApplication(LabPlatformApplication.class);
        application.setRegisterShutdownHook(false);
        return application.run(
                "--spring.profiles.active=ci",
                "--labplatform.identity.mode=local",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.docker.compose.enabled=false",
                "--server.port=0",
                "--labplatform.jobs.worker.enabled=false",
                "--labplatform.security.jwt-secret=" + JWT_SECRET,
                "--labplatform.seed.user-password=" + SEED_PASSWORD);
    }

    /**
     * A synthetic glucose level-1 control lot with the configured targets (mean 5.0, SD 0.15), written with plain SQL.
     * 5.525 is +3.5 SD (a 1-3s reject) and inside the plausible range of 0.5-60.0 mmol/L (S2.16).
     */
    private static UUID insertGlucoseLevel1Lot(Instant validFrom) throws Exception {
        UUID id = UUID.randomUUID();
        try (Connection connection = connection();
                PreparedStatement insert = connection.prepareStatement("""
                        INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, level, lot_no,
                                            target_mean, target_sd, valid_from)
                        SELECT ?, t.department_id, t.id, 'NUMERIC', 1, 'GLU-L1-ACTION', 5.0, 0.15, ?
                          FROM test_definition t JOIN department d ON d.id = t.department_id
                         WHERE d.code = 'haem-chem' AND t.code = 'glucose'
                        """)) {
            insert.setObject(1, id);
            insert.setObject(2, OffsetDateTime.ofInstant(validFrom, ZoneOffset.UTC));
            assertThat(insert.executeUpdate()).isEqualTo(1);
        }
        return id;
    }

    private String issue(ConfigurableApplicationContext context, String token, String kind) throws Exception {
        HttpResponse<String> issued = post(
                context,
                token,
                "/api/v1/operations",
                JSON.writeValueAsString(Map.of("kind", kind, "department", "haem-chem")),
                null);
        assertThat(issued.statusCode()).as(issued.body()).isEqualTo(201);
        return JSON.readTree(issued.body()).get("key").asString();
    }

    private String token(ConfigurableApplicationContext context, String username) throws Exception {
        HttpResponse<String> login = http.send(
                HttpRequest.newBuilder(uri(context, "/api/v1/auth/login"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(
                                JSON.writeValueAsString(Map.of("username", username, "password", SEED_PASSWORD))))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(login.statusCode()).isEqualTo(200);
        return JSON.readTree(login.body()).get("accessToken").asString();
    }

    /** {@code POST path} with a JSON body, and the {@code Idempotency-Key} header unless {@code key} is null. */
    private HttpResponse<String> post(
            ConfigurableApplicationContext context, String token, String path, String body, String key)
            throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(context, path))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(ConfigurableApplicationContext context, String token, String path)
            throws Exception {
        return http.send(
                HttpRequest.newBuilder(uri(context, path))
                        .header("Authorization", "Bearer " + token)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static URI uri(ConfigurableApplicationContext context, String path) {
        String port = context.getEnvironment().getProperty("local.server.port");
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private static Connection connection() throws Exception {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static long count(String sql) throws Exception {
        try (Connection connection = connection();
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery(sql)) {
            rows.next();
            return rows.getLong(1);
        }
    }
}
