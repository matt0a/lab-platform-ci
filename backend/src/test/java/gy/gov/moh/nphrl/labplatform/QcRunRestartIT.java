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
 * An acknowledged QC entry survives a restart (plan S2.6a, the S1.8b set on the QC creates): a run entered through the
 * real HTTP API is still there, evaluated, after the application context is closed and started again against the same
 * PostgreSQL 17 database; the save is recovered from the server (the operation is COMPLETED with a link to the run,
 * which reads back exactly as answered), and a retry with the original key gets the original response without a new
 * run, reading or audit row. The startup backfill re-walks the test unchanged and adds nothing either. Its own
 * throwaway database; all secrets are fake, test-only values.
 */
@Testcontainers
class QcRunRestartIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");

    private static final String JWT_SECRET = "fake-test-only-qc-run-restart-jwt-secret-0000000000";
    private static final String SEED_PASSWORD = "fake-test-only-qc-restart-password";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void anAcknowledgedQcRunIsStillThereAfterARestartAndItsKeyStillReplays() throws Exception {
        Instant runAt = Instant.now().minus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        JsonNode acknowledged;
        String key;
        String body;
        try (ConfigurableApplicationContext context = start()) {
            UUID lot = insertGlucoseLevel1Lot(runAt.minus(30, ChronoUnit.DAYS));
            body = JSON.writeValueAsString(Map.of(
                    "department",
                    "haem-chem",
                    "testCode",
                    "glucose",
                    "runAt",
                    runAt.toString(),
                    "readings",
                    List.of(Map.of("lotId", lot.toString(), "value", 5.525))));
            String token = token(context);
            HttpResponse<String> issued = post(
                    context,
                    token,
                    "/api/v1/operations",
                    JSON.writeValueAsString(Map.of("kind", "qc_run", "department", "haem-chem")),
                    null);
            assertThat(issued.statusCode()).as(issued.body()).isEqualTo(201);
            key = JSON.readTree(issued.body()).get("key").asString();
            HttpResponse<String> created = post(context, token, "/api/v1/qc/runs", body, key);
            assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
            acknowledged = JSON.readTree(created.body());
            assertThat(acknowledged.get("status").asString()).isEqualTo("REJECTED");
        }
        long runsBefore = count("qc_run");
        long readingsBefore = count("qc_measurement");
        long auditBefore = count(AUDIT_WITHOUT_RELEASES);

        try (ConfigurableApplicationContext context = start()) {
            String token = token(context);
            HttpResponse<String> unresolved = get(context, token, "/api/v1/operations?department=haem-chem");
            assertThat(unresolved.statusCode()).isEqualTo(200);
            JsonNode operations = JSON.readTree(unresolved.body());
            assertThat(operations).hasSize(1);
            JsonNode operation = operations.get(0);
            assertThat(operation.get("key").asString()).isEqualTo(key);
            assertThat(operation.get("kind").asString()).isEqualTo("qc_run");
            assertThat(operation.get("status").asString()).isEqualTo("COMPLETED");
            assertThat(operation.get("statusCode").asInt()).isEqualTo(201);
            String href = operation.at("/resource/href").asString();
            assertThat(href)
                    .isEqualTo("/api/v1/qc/runs/" + acknowledged.get("id").asString());
            // QC reads answer 503 until the startup backfill has walked the stored readings.
            await().atMost(Duration.ofSeconds(60))
                    .pollInterval(Duration.ofMillis(250))
                    .until(() -> get(context, token, href).statusCode() == 200);
            HttpResponse<String> recovered = get(context, token, href);
            HttpResponse<String> replay = post(context, token, "/api/v1/qc/runs", body, key);

            assertThat(JSON.readTree(recovered.body())).isEqualTo(acknowledged);
            assertThat(replay.statusCode()).isEqualTo(201);
            assertThat(JSON.readTree(replay.body())).isEqualTo(acknowledged);
        }
        assertThat(count("qc_run")).isEqualTo(runsBefore).isEqualTo(1);
        assertThat(count("qc_measurement")).isEqualTo(readingsBefore).isEqualTo(1);
        assertThat(count(AUDIT_WITHOUT_RELEASES))
                .as("the reading and the run's finding, once each")
                .isEqualTo(auditBefore)
                .isEqualTo(2);
        // Stage 6 (M6.2): the reference releases' audit rows, checked apart (one per stored release).
        assertThat(count("audit_event WHERE action = 'REFERENCE_RELEASE_LOADED'"))
                .as("one audit row per stored reference release")
                .isEqualTo(count("reference_release"));
        assertThat(count("idempotency_record")).isEqualTo(1);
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
                        SELECT ?, t.department_id, t.id, 'NUMERIC', 1, 'GLU-L1-RESTART', 5.0, 0.15, ?
                          FROM test_definition t JOIN department d ON d.id = t.department_id
                         WHERE d.code = 'haem-chem' AND t.code = 'glucose'
                        """)) {
            insert.setObject(1, id);
            insert.setObject(2, OffsetDateTime.ofInstant(validFrom, ZoneOffset.UTC));
            assertThat(insert.executeUpdate()).isEqualTo(1);
        }
        return id;
    }

    private String token(ConfigurableApplicationContext context) throws Exception {
        HttpResponse<String> login = http.send(
                HttpRequest.newBuilder(uri(context, "/api/v1/auth/login"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(
                                Map.of("username", "haemchem.entry", "password", SEED_PASSWORD))))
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

    /**
     * The audit rows other than the reference releases' (stage 6, M6.2: a fresh start writes one
     * {@code REFERENCE_RELEASE_LOADED} row per shipped release, checked apart).
     */
    private static final String AUDIT_WITHOUT_RELEASES = "audit_event WHERE action <> 'REFERENCE_RELEASE_LOADED'";

    private static long count(String table) throws Exception {
        try (Connection connection = connection();
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT count(*) FROM " + table)) {
            rows.next();
            return rows.getLong(1);
        }
    }
}
