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
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The {@code database} health group (main-application plan, Amendment 16, D209): {@code /actuator/health/database}
 * answers 200 {@code UP} while the application's database connection is valid, and 503 {@code DOWN} when it is not,
 * always with the status only; a failed background job does not touch it, though it makes the overall status DOWN.
 *
 * <p><b>Its own context and its own database.</b> The property {@code labplatform.test.fixture} below gives this class
 * a context no other test class has, so its PostgreSQL container (the context's own bean of
 * {@link TestcontainersConfiguration}) is shared with nothing else in the JVM; the context is closed after the class
 * ({@link DirtiesContext}). The second test stops the database through THAT container object, which the context hands
 * to this class, never by name or by a {@code docker} command.
 *
 * <p><b>The 5 s connection time-out is this test's own</b> (the property below, in this context only), so that the DOWN
 * answer comes within the bounded wait. The application sets none, so HikariCP's default of 30 s holds: with the
 * application's default, the DOWN answer can take up to 30 s, and a check that gives up sooner (the demo drill's
 * {@code curl --max-time 10}) sees no answer at all (Amendment 16, correction 1). The application's time-out is not
 * changed.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {
            "labplatform.test.fixture=database-health-group",
            "spring.datasource.hikari.connection-timeout=5000"
        })
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
// Main-application plan M3.11: no servlet session in any run of this class.
@ExtendWith(NoServletSessionExtension.class)
class DatabaseHealthGroupIT {

    @Autowired
    private PostgreSQLContainer database;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private JsonMapper jsonMapper;

    @LocalServerPort
    private int port;

    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @Test
    @Order(1)
    void aFailedJobMakesTheOverallStatusDownButNotTheDatabaseGroup() throws Exception {
        await().atMost(Duration.ofSeconds(60))
                .untilAsserted(() -> assertThat(get("/actuator/health").statusCode())
                        .as("everything is up before the job is planted")
                        .isEqualTo(200));
        UUID job = RecentlyFailedJobs.plant(jdbc);
        try {
            HttpResponse<String> overall = get("/actuator/health");
            assertThat(overall.statusCode()).as("the overall status").isEqualTo(503);
            RecentlyFailedJobs.assertOverallStatusOnly(jsonMapper.readTree(overall.body()), "DOWN");

            HttpResponse<String> group = get("/actuator/health/database");
            assertThat(group.statusCode()).as("the database group").isEqualTo(200);
            RecentlyFailedJobs.assertGroupStatusOnly(jsonMapper.readTree(group.body()), "UP");
            RecentlyFailedJobs.assertNothingOfTheJob(group.body(), job);
        } finally {
            RecentlyFailedJobs.remove(jdbc, job);
        }
    }

    /**
     * The database stopped: the group answers 503 {@code DOWN}, status only, within a bounded wait. Readiness stays 200
     * {@code UP} (fact 3 of Amendment 16: readiness says nothing about the database); asserted, and recorded in the
     * output.
     */
    @Test
    @Order(2)
    void aStoppedDatabaseMakesTheDatabaseGroupDownWhileReadinessStaysUp() throws Exception {
        assertThat(database.isRunning()).as("this class's own database, before").isTrue();
        String containerId = database.getContainerId();

        database.stop();

        assertThat(database.isRunning()).as("this class's own database, after").isFalse();
        System.out.println("[database-health-group] stopped this context's own container " + containerId);
        await().atMost(Duration.ofSeconds(90))
                .pollInterval(Duration.ofSeconds(2))
                .untilAsserted(() -> assertThat(get("/actuator/health/database").statusCode())
                        .as("the database group once the database has stopped")
                        .isEqualTo(503));
        HttpResponse<String> group = get("/actuator/health/database");
        assertThat(group.statusCode()).isEqualTo(503);
        JsonNode body = jsonMapper.readTree(group.body());
        RecentlyFailedJobs.assertGroupStatusOnly(body, "DOWN");
        assertThat(group.body().contains("components")).as("components").isFalse();
        assertThat(group.body().contains("details")).as("details").isFalse();

        HttpResponse<String> readiness = get("/actuator/health/readiness");
        System.out.println("[database-health-group] readiness with the database stopped: " + readiness.statusCode());
        assertThat(readiness.statusCode())
                .as("readiness can stay up while the database is down")
                .isEqualTo(200);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                        .timeout(Duration.ofSeconds(45))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
