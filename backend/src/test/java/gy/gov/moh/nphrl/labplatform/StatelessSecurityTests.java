package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import gy.gov.moh.nphrl.labplatform.identity.internal.NoServletSessionExtension;
import gy.gov.moh.nphrl.labplatform.identity.internal.NoServletSessionMockMvc;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Both security chains are stateless (plan D19): requests are denied (401 for the API, 404 for non-public
 * actuator paths) without creating an HTTP session or issuing a session cookie. Unsafe methods matter here
 * because session-backed CSRF protection would generate and store a token in a new session.
 */
@Import({TestcontainersConfiguration.class, NoServletSessionMockMvc.class})
@SpringBootTest
@AutoConfigureMockMvc
// Main-application plan M3.11: no servlet session in any run of this class.
@ExtendWith(NoServletSessionExtension.class)
class StatelessSecurityTests {

    @Autowired
    private MockMvc mockMvc;

    @ParameterizedTest
    @CsvSource({
        "GET, /api/v1/samples, 401",
        "POST, /api/v1/samples, 401",
        "PUT, /api/v1/samples/1, 401",
        "PATCH, /api/v1/samples/1, 401",
        "DELETE, /api/v1/samples/1, 401",
        "POST, /actuator/env, 404",
        "PUT, /actuator/beans, 404",
        "DELETE, /actuator/loggers/root, 404",
        "GET, /actuator/health, 200"
    })
    void requestsCreateNoSessionAndNoCookie(String method, String path, int status) throws Exception {
        MvcResult result =
                mockMvc.perform(request(HttpMethod.valueOf(method), path)).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(status);
        assertThat(result.getRequest().getSession(false)).as("HTTP session").isNull();
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        assertThat(result.getResponse().getCookies()).isEmpty();
    }

    /** The public login endpoint (S1.5) is stateless too, on failure and on validation errors. */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "{\"username\":\"nobody.here\",\"password\":\"synthetic-wrong\"} | 401",
                "{\"username\":\"\",\"password\":\"\"} | 400"
            })
    void loginCreatesNoSessionAndNoCookie(String body, int status) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(status);
        assertThat(result.getRequest().getSession(false)).as("HTTP session").isNull();
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
    }

    /** Only POST is public: other methods on the login path need a token. */
    @Test
    void loginPathAcceptsNoOtherMethodWithoutAToken() throws Exception {
        assertThat(mockMvc.perform(request(HttpMethod.GET, "/api/v1/auth/login"))
                        .andReturn()
                        .getResponse()
                        .getStatus())
                .isEqualTo(401);
    }
}
