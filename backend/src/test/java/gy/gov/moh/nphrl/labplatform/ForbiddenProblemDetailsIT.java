package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.internal.NoServletSessionExtension;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Refusals answer 403 as RFC 9457 Problem Details with one fixed message, on a real server (so the servlet
 * container's error handling and error dispatch would run if the security chain left the response to them):
 * both a {@code @PreAuthorize} refusal (the coarse authority gate) and an {@code AccessContext.requireDepartment}
 * refusal in a service. The body names no department and no user.
 */
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {
            "labplatform.security.jwt-secret=" + ForbiddenProblemDetailsIT.JWT_SECRET,
            "labplatform.seed.user-password=" + ForbiddenProblemDetailsIT.SEED_PASSWORD,
            "labplatform.jobs.worker.enabled=false"
        })
@ActiveProfiles("ci")
@Import({TestcontainersConfiguration.class, ScopingTestConfiguration.class})
// Main-application plan M3.11: no servlet session in any run of this class.
@ExtendWith(NoServletSessionExtension.class)
class ForbiddenProblemDetailsIT {

    static final String JWT_SECRET = "fake-test-only-forbidden-jwt-secret-000000000000000000";
    static final String SEED_PASSWORD = "fake-test-only-forbidden-seed-password";

    private static final String FIXED_DETAIL = "You do not have permission to do this.";

    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void preAuthorizeRefusalIsAFixedProblem() throws Exception {
        String token = login("serology.entry");

        HttpResponse<String> refused = get("/api/v1/test-only/scoping/audit-probe", token);

        assertForbiddenProblem(refused, "serology.entry");
    }

    @Test
    void requireDepartmentRefusalIsTheSameFixedProblem() throws Exception {
        String token = login("serology.entry");

        HttpResponse<String> refused =
                get("/api/v1/test-only/scoping/departments/" + SeededDepartments.HAEM_CHEM_ID + "/results", token);
        HttpResponse<String> allowed =
                get("/api/v1/test-only/scoping/departments/" + SeededDepartments.SEROLOGY_ID + "/results", token);

        assertForbiddenProblem(refused, "serology.entry");
        assertThat(refused.body()).doesNotContain(SeededDepartments.HAEM_CHEM_ID.toString());
        assertThat(allowed.statusCode()).isEqualTo(200);
    }

    private void assertForbiddenProblem(HttpResponse<String> response, String username) {
        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.headers().firstValue("Content-Type"))
                .hasValueSatisfying(type -> assertThat(type).startsWith("application/problem+json"));
        JsonNode problem = jsonMapper.readTree(response.body());
        assertThat(problem.get("type").asString()).isEqualTo("about:blank");
        assertThat(problem.get("title").asString()).isEqualTo("Forbidden");
        assertThat(problem.get("status").asInt()).isEqualTo(403);
        assertThat(problem.get("detail").asString()).isEqualTo(FIXED_DETAIL);
        assertThat(response.body())
                .doesNotContain(username)
                .doesNotContain(userId(username).toString())
                .doesNotContain(SeededDepartments.SEROLOGY_ID.toString());
    }

    private String login(String username) throws Exception {
        String body = jsonMapper.writeValueAsString(Map.of("username", username, "password", SEED_PASSWORD));
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(uri("/api/v1/auth/login"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        return jsonMapper.readTree(response.body()).get("accessToken").asString();
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        return http.send(
                HttpRequest.newBuilder(uri(path))
                        .header("Authorization", "Bearer " + token)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private UUID userId(String username) {
        return jdbc.sql("SELECT id FROM app_user WHERE username = :u")
                .param("u", username)
                .query(UUID.class)
                .single();
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}
