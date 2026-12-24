package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import gy.gov.moh.nphrl.labplatform.RecentlyFailedJobs;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

/**
 * What a signed-in administrator sees on the health endpoints once a background job has failed (plan M2.7, privacy
 * review of M2-U3, note N5), in the shared context of {@link SeededUsersIntegrationTest} (the {@code ci} profile, so
 * the seeded role login {@code admin} exists; no new context), through the real security chains.
 *
 * <p>The actuator chain has no resource server, so a bearer token is not read there and every caller is anonymous to
 * the health endpoint; and no {@code show-details} or {@code show-components} is set. The administrator's token
 * therefore gets exactly the anonymous caller's body: {@code DOWN} (503) and the status only, and 404 for
 * {@code /actuator/health/jobs}; and, for the {@code database} group of plan Amendment 16, 200 {@code UP} with the
 * status only, as for an anonymous caller. A later change that shows details to authorised callers, together with a
 * resource
 * server on the actuator chain, fails here; {@code show-details: always} fails here and in {@code SmokeIT}.
 *
 * <p>The failed job is planted by plain SQL in the shared database and removed again in the same test (the other
 * classes of this context neither read {@code job} nor call the health endpoints).
 */
class ActuatorHealthSignedInIT extends SeededUsersIntegrationTest {

    @Autowired
    private JdbcClient jdbc;

    @Test
    void aSignedInAdministratorSeesTheSameStatusOnlyBodyAsAnAnonymousCaller() throws Exception {
        String admin = tokenFor("admin");
        UUID job = RecentlyFailedJobs.plant(jdbc);
        try {
            MockHttpServletResponse anonymous = health("/actuator/health", null);
            MockHttpServletResponse signedIn = health("/actuator/health", admin);

            assertThat(anonymous.getStatus()).isEqualTo(503);
            assertThat(signedIn.getStatus()).as("signed in").isEqualTo(503);
            JsonNode signedInBody = jsonMapper.readTree(signedIn.getContentAsString());
            JsonNode anonymousBody = jsonMapper.readTree(anonymous.getContentAsString());
            RecentlyFailedJobs.assertOverallStatusOnly(signedInBody, "DOWN");
            RecentlyFailedJobs.assertNothingOfTheJob(signedIn.getContentAsString(), job);
            // Compared as trees; a boolean, so that a failure never repeats either body.
            assertThat(signedInBody.equals(anonymousBody))
                    .as("the same body as the anonymous caller")
                    .isTrue();

            MockHttpServletResponse component = health("/actuator/health/jobs", admin);
            assertThat(component.getStatus()).as("signed in").isEqualTo(404);
            RecentlyFailedJobs.assertNothingOfTheJob(component.getContentAsString(), job);
            assertThat(health("/actuator/health/jobs", null).getStatus()).isEqualTo(404);

            // Plan Amendment 16: the database group, for the administrator's token as for an anonymous caller.
            MockHttpServletResponse databaseSignedIn = health("/actuator/health/database", admin);
            MockHttpServletResponse databaseAnonymous = health("/actuator/health/database", null);
            assertThat(databaseSignedIn.getStatus()).as("signed in").isEqualTo(200);
            assertThat(databaseAnonymous.getStatus()).isEqualTo(200);
            JsonNode databaseSignedInBody = jsonMapper.readTree(databaseSignedIn.getContentAsString());
            RecentlyFailedJobs.assertGroupStatusOnly(databaseSignedInBody, "UP");
            RecentlyFailedJobs.assertNothingOfTheJob(databaseSignedIn.getContentAsString(), job);
            assertThat(databaseSignedInBody.equals(jsonMapper.readTree(databaseAnonymous.getContentAsString())))
                    .as("the same database body as the anonymous caller")
                    .isTrue();
        } finally {
            RecentlyFailedJobs.remove(jdbc, job);
        }
    }

    /** A GET, with the bearer token when one is given. */
    private MockHttpServletResponse health(String path, String token) throws Exception {
        MockHttpServletRequestBuilder request = get(path);
        if (token != null) {
            request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return mockMvc.perform(request).andReturn().getResponse();
    }
}
