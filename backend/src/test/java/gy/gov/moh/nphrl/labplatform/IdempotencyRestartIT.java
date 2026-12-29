package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Map;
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
 * An acknowledged save survives a restart (plan step S1.8b): a sample registered through the real HTTP API is still
 * there after the application context is closed and started again against the same PostgreSQL 17 database, and a
 * retry with the original key after the restart gets the original response without a new row. With server-issued
 * keys (S1.13b) the save is also recovered from the server after the restart: the operation is listed as COMPLETED
 * with a link to the sample, which is read by id (the accession number comes back without being kept anywhere in
 * the client). Its own throwaway database; all secrets are fake, test-only values.
 */
@Testcontainers
class IdempotencyRestartIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");

    private static final String JWT_SECRET = "fake-test-only-idempotency-restart-jwt-secret-000000";
    private static final String SEED_PASSWORD = "fake-test-only-restart-password";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void anAcknowledgedSaveIsStillThereAfterARestartAndItsKeyStillReplays() throws Exception {
        String body = JSON.writeValueAsString(Map.of(
                "department", "serology",
                "patientCode", "P-RST7K2",
                "sex", "M",
                "ageBand", "45-54",
                "region", 6,
                "receivedAt", "2026-11-16T14:00:00Z"));
        JsonNode acknowledged;
        String key;
        try (ConfigurableApplicationContext context = start()) {
            String token = token(context);
            HttpResponse<String> issued = post(
                    context,
                    token,
                    "/api/v1/operations",
                    JSON.writeValueAsString(Map.of("kind", "sample", "department", "serology")),
                    null);
            assertThat(issued.statusCode()).as(issued.body()).isEqualTo(201);
            key = JSON.readTree(issued.body()).get("key").asString();
            HttpResponse<String> created = post(context, token, "/api/v1/samples", body, key);
            assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
            acknowledged = JSON.readTree(created.body());
        }
        long samplesBefore = count("sample");
        long registeredBefore = auditRows("SAMPLE_REGISTERED");

        try (ConfigurableApplicationContext context = start()) {
            String token = token(context);
            HttpResponse<String> unresolved = get(context, token, "/api/v1/operations?department=serology");
            assertThat(unresolved.statusCode()).isEqualTo(200);
            JsonNode operations = JSON.readTree(unresolved.body());
            assertThat(operations).hasSize(1);
            JsonNode operation = operations.get(0);
            assertThat(operation.get("key").asString()).isEqualTo(key);
            assertThat(operation.get("status").asString()).isEqualTo("COMPLETED");
            assertThat(operation.get("statusCode").asInt()).isEqualTo(201);
            HttpResponse<String> recovered =
                    get(context, token, operation.at("/resource/href").asString());
            HttpResponse<String> found = post(
                    context,
                    token,
                    "/api/v1/samples/lookup",
                    JSON.writeValueAsString(Map.of(
                            "accessionNo", acknowledged.get("accessionNo").asString())),
                    null);
            HttpResponse<String> replay = post(context, token, "/api/v1/samples", body, key);

            assertThat(recovered.statusCode()).isEqualTo(200);
            assertThat(JSON.readTree(recovered.body())).isEqualTo(acknowledged);
            assertThat(found.statusCode()).isEqualTo(200);
            assertThat(JSON.readTree(found.body())).isEqualTo(acknowledged);
            assertThat(replay.statusCode()).isEqualTo(201);
            assertThat(JSON.readTree(replay.body())).isEqualTo(acknowledged);
        }
        assertThat(count("sample")).isEqualTo(samplesBefore).isEqualTo(1);
        // Counted by action (plan M4.6): the replay registers nothing more, while the two reads after the restart are
        // each audited once (SAMPLE_VIEWED for the href read, SAMPLE_LOOKED_UP for the lookup).
        assertThat(auditRows("SAMPLE_REGISTERED")).isEqualTo(registeredBefore).isEqualTo(1);
        assertThat(auditRows("SAMPLE_VIEWED")).isEqualTo(1);
        assertThat(auditRows("SAMPLE_LOOKED_UP")).isEqualTo(1);
        // Stage 6 (M6.2): every start that stores a reference release writes its own audit row, and only then; the
        // restart stored no new release, so it wrote no second row for any.
        assertThat(auditRows("REFERENCE_RELEASE_LOADED"))
                .as("one audit row per stored reference release")
                .isEqualTo(count("reference_release"));
        assertThat(count("idempotency_record")).isEqualTo(1);
    }

    private static long auditRows(String action) throws Exception {
        try (Connection connection = DriverManager.getConnection(
                        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
                PreparedStatement statement =
                        connection.prepareStatement("SELECT count(*) FROM audit_event WHERE action = ?")) {
            statement.setString(1, action);
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return rows.getLong(1);
            }
        }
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

    private String token(ConfigurableApplicationContext context) throws Exception {
        HttpResponse<String> login = http.send(
                HttpRequest.newBuilder(uri(context, "/api/v1/auth/login"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(
                                Map.of("username", "serology.entry", "password", SEED_PASSWORD))))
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

    private static long count(String table) throws Exception {
        try (Connection connection = DriverManager.getConnection(
                        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT count(*) FROM " + table)) {
            rows.next();
            return rows.getLong(1);
        }
    }
}
