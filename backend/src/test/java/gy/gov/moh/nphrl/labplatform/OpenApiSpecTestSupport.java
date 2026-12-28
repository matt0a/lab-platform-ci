package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import gy.gov.moh.nphrl.labplatform.identity.internal.NoServletSessionExtension;
import gy.gov.moh.nphrl.labplatform.identity.internal.NoServletSessionMockMvc;
import java.util.UUID;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Shared fixture for the OpenAPI tests (S1.11): the whole application in the {@code test} profile, where the
 * description is enabled but, as everywhere outside dev, needs an authenticated request. Same context
 * configuration as the other {@code @SpringBootTest}s, so the context is reused.
 */
@Import({TestcontainersConfiguration.class, NoServletSessionMockMvc.class})
@SpringBootTest
@AutoConfigureMockMvc
// Main-application plan M3.11: no servlet session in any run of this class.
@ExtendWith(NoServletSessionExtension.class)
abstract class OpenApiSpecTestSupport {

    static final String API_DOCS = "/v3/api-docs";

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected JsonMapper jsonMapper;

    @Autowired
    protected JdbcClient jdbc;

    /** Login of the synthetic user the mock tokens name (no grants: reading the description needs none). */
    static final String READER = "openapi.reader";

    /**
     * A signed-in request: a mock JWT whose subject is an existing, enabled user, because the access context
     * filter (S1.6) loads the subject's grants from the database and refuses unknown subjects with 401.
     */
    protected RequestPostProcessor signedIn() {
        UUID id = jdbc.sql("SELECT id FROM app_user WHERE username = :u")
                .param("u", READER)
                .query(UUID.class)
                .optional()
                .orElseGet(() -> new SqlFixtures(jdbc).user(READER));
        return jwt().jwt(token -> token.subject(id.toString()));
    }

    /** The description as served, fetched with an authenticated (mock JWT) request. */
    protected JsonNode apiDocs() throws Exception {
        return jsonMapper.readTree(apiDocsText());
    }

    protected String apiDocsText() throws Exception {
        MvcResult result = mockMvc.perform(get(API_DOCS).with(signedIn())).andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        return result.getResponse().getContentAsString();
    }
}
