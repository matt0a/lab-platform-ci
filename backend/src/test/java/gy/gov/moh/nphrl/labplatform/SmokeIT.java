package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import gy.gov.moh.nphrl.labplatform.identity.internal.NoServletSessionExtension;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.actuate.endpoint.web.PathMappedEndpoints;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Failsafe smoke test: the application starts on a real port against PostgreSQL 17 and answers over HTTP.
 * Only health and info are public; other management endpoints are not exposed and answer 404. Both security
 * chains are stateless: no request, safe or unsafe, gets a session cookie ({@code StatelessSecurityTests}
 * checks the server-side session).
 *
 * <p>What an anonymous caller sees once a background job has failed (plan M2.7, privacy review of M2-U3) is pinned
 * here, on the real security chain: the overall status only. The failed job is planted in this class's own context
 * and database (no other test class has this context configuration) and removed again in the same test, so the other
 * tests here still find {@code UP}; JUnit runs this class's methods one after another. The job and the body checks
 * are {@link RecentlyFailedJobs}'s. The same for a signed-in administrator is {@code ActuatorHealthSignedInIT}'s: the
 * test profile of this context seeds no logins.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
// Main-application plan M3.11: no servlet session in any run of this class.
@ExtendWith(NoServletSessionExtension.class)
class SmokeIT {

    @Autowired
    private RestTestClient client;

    @Autowired
    private PathMappedEndpoints endpoints;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private JsonMapper jsonMapper;

    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void healthIsUpWithoutDetails() {
        client.get()
                .uri("/actuator/health")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.status")
                .isEqualTo("UP")
                .jsonPath("$.components")
                .doesNotExist();
    }

    /**
     * With one {@code FAILED} job younger than 24 hours the overall status is {@code DOWN} (503), and its body holds
     * {@code status} only (besides the health groups' names, if listed): no components, no details, nothing of the job.
     * {@code /actuator/health/jobs} answers 404, and
     * readiness and liveness stay 200 and {@code UP} (the contributor is in neither group), and so does the
     * {@code database} group (plan Amendment 16), while the {@code db} component's own path answers 404. This holds only
     * because no configuration sets {@code show-details} or {@code show-components}; a later setting fails here.
     */
    @Test
    void aRecentlyFailedJobShowsAnAnonymousCallerTheOverallStatusOnly() throws Exception {
        await().atMost(Duration.ofSeconds(60))
                .untilAsserted(() -> assertThat(get("/actuator/health").statusCode())
                        .as("everything is up before the job is planted")
                        .isEqualTo(200));
        UUID job = RecentlyFailedJobs.plant(jdbc);
        try {
            HttpResponse<String> overall = get("/actuator/health");
            assertThat(overall.statusCode()).isEqualTo(503);
            RecentlyFailedJobs.assertOverallStatusOnly(jsonMapper.readTree(overall.body()), "DOWN");
            RecentlyFailedJobs.assertNothingOfTheJob(overall.body(), job);

            HttpResponse<String> component = get("/actuator/health/jobs");
            assertThat(component.statusCode()).isEqualTo(404);
            RecentlyFailedJobs.assertNothingOfTheJob(component.body(), job);

            for (String probe : new String[] {"/actuator/health/readiness", "/actuator/health/liveness"}) {
                HttpResponse<String> response = get(probe);
                assertThat(response.statusCode()).as(probe).isEqualTo(200);
                JsonNode probeBody = jsonMapper.readTree(response.body());
                assertThat(probeBody.propertyNames()).as(probe).containsExactly("status");
                assertThat(probeBody.get("status").asString()).as(probe).isEqualTo("UP");
            }

            // Plan Amendment 16: the database group, beside the probes: 200 UP, status only, nothing of the job.
            HttpResponse<String> database = get("/actuator/health/database");
            assertThat(database.statusCode()).as("/actuator/health/database").isEqualTo(200);
            RecentlyFailedJobs.assertGroupStatusOnly(jsonMapper.readTree(database.body()), "UP");
            RecentlyFailedJobs.assertNothingOfTheJob(database.body(), job);
            assertThat(get("/actuator/health/db").statusCode())
                    .as("the db component itself is not shown (components hidden)")
                    .isEqualTo(404);
        } finally {
            RecentlyFailedJobs.remove(jdbc, job);
        }
        assertThat(get("/actuator/health").statusCode())
                .as("up again once the job is gone")
                .isEqualTo(200);
    }

    @Test
    void infoIsPublic() {
        client.get().uri("/actuator/info").exchange().expectStatus().isOk();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/actuator/env", "/actuator/beans", "/actuator/configprops", "/actuator/modulith"})
    void otherActuatorEndpointsAreNotFound(String path) {
        client.get().uri(path).exchange().expectStatus().isNotFound();
    }

    @Test
    void onlyHealthAndInfoAreExposed() {
        assertThat(endpoints.getAllPaths()).containsExactlyInAnyOrder("/actuator/health", "/actuator/info");
    }

    @Test
    void everythingElseRequiresAuthentication() {
        client.get().uri("/api/v1/samples").exchange().expectStatus().isUnauthorized();
    }

    @ParameterizedTest
    @CsvSource({
        "POST, /api/v1/samples, 401",
        "PUT, /api/v1/samples/1, 401",
        "DELETE, /api/v1/samples/1, 401",
        "POST, /actuator/env, 404",
        "PUT, /actuator/beans, 404",
        "DELETE, /actuator/loggers/root, 404"
    })
    void unsafeRequestsAreDeniedWithoutASessionCookie(String method, String path, int status) {
        client.method(HttpMethod.valueOf(method))
                .uri(path)
                .exchange()
                .expectStatus()
                .isEqualTo(status)
                .expectHeader()
                .doesNotExist(HttpHeaders.SET_COOKIE);
    }

    @Test
    void publicEndpointsSetNoCookie() {
        client.get()
                .uri("/actuator/health")
                .exchange()
                .expectStatus()
                .isOk()
                .expectHeader()
                .doesNotExist(HttpHeaders.SET_COOKIE);
    }

    // ---- helpers ----

    /** A GET without credentials. */
    private HttpResponse<String> get(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
