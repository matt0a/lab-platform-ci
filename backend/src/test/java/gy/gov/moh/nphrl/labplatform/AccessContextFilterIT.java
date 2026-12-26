package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.internal.SecurityChainViolationFixtures;
import gy.gov.moh.nphrl.labplatform.identity.internal.SeededRoles;
import jakarta.servlet.Filter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationContext;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * HTTP bootstrap of the {@code UserScope} (plan §2.2, step S1.6): the {@code AccessContextFilter} builds the
 * access context from the database grants after JWT authentication, maps permissions to authorities for
 * {@code @PreAuthorize}, and always clears the holder when the request ends, also after an exception. Uses the
 * test-only endpoint {@code /api/v1/test-only/scoping} from {@link ScopingTestConfiguration}.
 */
class AccessContextFilterIT extends DepartmentIsolationIT {

    private static final String RESULTS = "/api/v1/test-only/scoping/results";
    private static final String PROBE_PASSWORD = "fake-test-only-probe-password";

    private static final String ACCESS_CONTEXT_FILTER =
            "gy.gov.moh.nphrl.labplatform.identity.internal.AccessContextFilter";

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    @Qualifier("defaultSecurityFilterChain")
    private SecurityFilterChain defaultSecurityFilterChain;

    @Autowired
    @Qualifier("springSecurityFilterChain")
    private Filter springSecurityFilterChain;

    @Autowired
    private ApplicationContext applicationContext;

    @AfterEach
    void holderIsEmptyAfterEveryRequest() {
        assertThat(AccessContextHolder.current()).isEmpty();
    }

    static List<String> seededUsers() {
        return SEEDED_USERS;
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("seededUsers")
    void meWorksForEachSeededRole(String username) throws Exception {
        MvcResult me = getAs(username, "/api/v1/me");

        assertThat(me.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(me).get("username").asString()).isEqualTo(username);
        assertThat(AccessContextHolder.current()).isEmpty();
    }

    @Test
    void scopedEndpointReturnsOnlyTheUsersDepartmentRows() throws Exception {
        DepartmentRows haem = departmentRows(HAEM_CHEM);
        DepartmentRows serology = departmentRows(SEROLOGY);

        JsonNode body = json(getAs(SEROLOGY_ENTRY, RESULTS));

        assertThat(body.get("scope").asString()).isEqualTo("UserScope");
        List<String> ids = new ArrayList<>();
        body.get("results").forEach(row -> {
            ids.add(row.get("id").asString());
            assertThat(row.get("departmentId").asString()).isEqualTo(SEROLOGY.toString());
        });
        assertThat(ids)
                .contains(serology.resultId().toString())
                .doesNotContain(haem.resultId().toString());

        List<String> directorIds = new ArrayList<>();
        json(getAs(DIRECTOR, RESULTS))
                .get("results")
                .forEach(row -> directorIds.add(row.get("id").asString()));
        assertThat(directorIds)
                .contains(serology.resultId().toString(), haem.resultId().toString());
    }

    @Test
    void foreignRowByIdIsNotFoundAndOwnRowIsReturned() throws Exception {
        DepartmentRows haem = departmentRows(HAEM_CHEM);
        DepartmentRows serology = departmentRows(SEROLOGY);

        MvcResult foreign = getAs(SEROLOGY_HEAD, RESULTS + "/" + haem.resultId());
        MvcResult own = getAs(SEROLOGY_HEAD, RESULTS + "/" + serology.resultId());
        MvcResult haemOwn = getAs(HAEM_CHEM_ENTRY, RESULTS + "/" + haem.resultId());

        assertThat(foreign.getResponse().getStatus()).isEqualTo(404);
        assertThat(foreign.getResponse().getContentType()).startsWith("application/problem+json");
        // Same answer as for an id that does not exist: nothing about the row (its department) is revealed.
        assertThat(foreign.getResponse().getContentAsString()).doesNotContain(HAEM_CHEM.toString());
        MvcResult missing = getAs(SEROLOGY_HEAD, RESULTS + "/" + UUID.randomUUID());
        assertThat(missing.getResponse().getStatus()).isEqualTo(404);
        assertThat(missing.getResponse().getContentType())
                .isEqualTo(foreign.getResponse().getContentType());
        // The whole Problem body is identical ("instance" is fixed and path-free; compared without it anyway).
        assertThat(withoutInstance(json(foreign))).isEqualTo(withoutInstance(json(missing)));
        assertThat(own.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(own).get("departmentId").asString()).isEqualTo(SEROLOGY.toString());
        assertThat(haemOwn.getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void disabledUsersValidTokenIsRejected() throws Exception {
        String username = uniqueUsername("probe.disabled");
        UUID probe = probeUser(username);
        grantSerologyDataEntry(probe);
        String token = login(username, PROBE_PASSWORD);
        assertThat(getWithToken(token, RESULTS).getResponse().getStatus()).isEqualTo(200);

        jdbc.sql("UPDATE app_user SET enabled = false WHERE id = :id")
                .param("id", probe)
                .update();
        identityLookup.evict(probe);
        MvcResult rejected = getWithToken(token, RESULTS);

        assertThat(rejected.getResponse().getStatus()).isEqualTo(401);
        assertThat(rejected.getResponse().getHeader(HttpHeaders.WWW_AUTHENTICATE))
                .isEqualTo("Bearer error=\"invalid_token\"");
        assertThat(rejected.getResponse().getContentAsString())
                .contains("\"status\":401")
                .doesNotContain("disabled");
        assertThat(getWithToken(token, "/api/v1/me").getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void permissionsBecomeAuthoritiesForPreAuthorize() throws Exception {
        String username = uniqueUsername("probe.nogrants");
        UUID probe = probeUser(username);
        String token = login(username, PROBE_PASSWORD);

        assertThat(getWithToken(token, "/api/v1/me").getResponse().getStatus()).isEqualTo(200);
        assertThat(getWithToken(token, RESULTS).getResponse().getStatus()).isEqualTo(403);

        grantSerologyDataEntry(probe);
        identityLookup.evict(probe);
        assertThat(getWithToken(token, RESULTS).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void anonymousRequestsGetNoScopeAndA401() throws Exception {
        MvcResult anonymous = mockMvc.perform(get(RESULTS)).andReturn();

        assertThat(anonymous.getResponse().getStatus()).isEqualTo(401);
        assertThat(AccessContextHolder.current()).isEmpty();
    }

    @Test
    void holderIsClearedAfterAnExceptionInsideTheScope() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);

        Throwable failure = catchThrowable(() -> getWithToken(token, "/api/v1/test-only/scoping/failure"));

        // The endpoint ran inside the scope (it found one) and then failed with its own exception ...
        assertThat(failure).isNotNull();
        assertThat(NestedExceptionUtils.getMostSpecificCause(failure))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("simulated failure inside a scoped request");
        // ... and the scope is gone afterwards; the next request on this thread starts clean.
        assertThat(AccessContextHolder.current()).isEmpty();
        assertThat(getWithToken(token, RESULTS).getResponse().getStatus()).isEqualTo(200);
        assertThat(AccessContextHolder.current()).isEmpty();
    }

    @Test
    void aScopeLeftOnTheThreadMakesEveryRequestFailWithA500() throws Exception {
        String token = tokenFor(SEROLOGY_ENTRY);
        String login = jsonMapper.writeValueAsString(
                java.util.Map.of("username", SEROLOGY_ENTRY, "password", "irrelevant-for-this-test"));

        MvcResult authenticated;
        MvcResult anonymous;
        MvcResult loginAttempt;
        // Simulates a leaked scope (a bug elsewhere): the request must not run under someone else's context.
        try (AccessContextHolder.OpenScope leaked = AccessContextHolder.openSystemScope("leak-test")) {
            authenticated = getWithToken(token, RESULTS);
            anonymous = mockMvc.perform(get(RESULTS)).andReturn();
            loginAttempt = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                                    "/api/v1/auth/login")
                            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                            .content(login))
                    .andReturn();
            // The filter refuses; it does not clear or replace the leaked scope.
            assertThat(AccessContextHolder.current()).containsSame(leaked.context());
        }

        for (MvcResult refused : java.util.List.of(authenticated, anonymous, loginAttempt)) {
            assertThat(refused.getResponse().getStatus()).isEqualTo(500);
            assertThat(refused.getResponse().getContentType()).startsWith("application/problem+json");
            JsonNode problem = json(refused);
            assertThat(problem.get("status").asInt()).isEqualTo(500);
            assertThat(problem.get("title").asString()).isEqualTo("Internal Server Error");
            assertThat(problem.get("detail").asString()).isEqualTo("The request could not be processed.");
        }
        assertThat(getWithToken(token, RESULTS).getResponse().getStatus()).isEqualTo(200);
    }

    /**
     * Code review of A27-U0, round 4: the route {@code ScopingArchitectureTest}'s {@code DISCOVERS_FILTERS} and
     * {@code CHANGES_THE_SECURITY_CONTEXT} close is real. The request filter taken from its chain as a plain
     * {@code Filter}, with a made-up authentication in the holder, runs its callback under another user's real
     * context. So the rules guard something. Also pins that the filter is no bean, so no injection by a supertype can
     * reach it.
     */
    @Test
    void theRequestFilterTakenFromItsChainWouldBuildAnotherUsersContextFromAMadeUpAuthentication() throws Exception {
        Filter accessFilter = defaultSecurityFilterChain.getFilters().stream()
                .filter(filter -> filter.getClass().getName().equals(ACCESS_CONTEXT_FILTER))
                .findFirst()
                .orElseThrow();
        assertThat(applicationContext.getBeansOfType(Filter.class).values())
                .as("the request filter is no bean")
                .noneMatch(filter -> filter.getClass().getName().equals(ACCESS_CONTEXT_FILTER));
        UUID director = userId(DIRECTOR);
        AtomicReference<AccessContext> seen = new AtomicReference<>();

        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(madeUpToken(director)));
        try {
            accessFilter.doFilter(
                    new MockHttpServletRequest("GET", RESULTS),
                    new MockHttpServletResponse(),
                    (request, response) ->
                            seen.set(AccessContextHolder.current().orElseThrow()));
        } finally {
            SecurityContextHolder.clearContext();
        }

        assertThat(seen.get().userId()).contains(director);
        // The Director's real context: his grants cover every unsealed department (main-application plan M3.6: through
        // the explicit list; no user context bypasses scoping, so allDepartments() is false).
        assertThat(seen.get().coversEveryKnownDepartment()).isTrue();
        assertThat(seen.get().allDepartments()).isFalse();
    }

    /**
     * The whole security chain run as a plain {@code Filter} with a made-up authentication put only into the holder
     * builds no context: Spring's {@code SecurityContextHolderFilter} replaces the holder's context with the stored one
     * before the request filter reads it, and this request carries none, so the request is refused (code review of
     * A27-U0, round 4). It is NOT the whole chain that is safe: a request that carries a saved context gets through
     * (round 5, the next test).
     */
    @Test
    void theWholeSecurityChainRunAsAFilterIgnoresAMadeUpAuthentication() throws Exception {
        AtomicReference<Boolean> reached = new AtomicReference<>(false);
        MockHttpServletResponse response = new MockHttpServletResponse();

        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(madeUpToken(userId(DIRECTOR))));
        try {
            springSecurityFilterChain.doFilter(
                    new MockHttpServletRequest("GET", RESULTS), response, (request, ignored) -> reached.set(true));
        } finally {
            SecurityContextHolder.clearContext();
        }

        assertThat(reached.get()).as("the downstream chain").isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
    }

    /**
     * Code review of A27-U0, round 5 (Codex's route), run for real: Spring's {@code SecurityContextHolderAwareRequestFilter}
     * with a request-attribute repository and an authentication manager that returns Spring's own
     * {@code JwtAuthenticationConverter.convert} of a made-up token; {@code login} on the wrapped request saves that
     * authentication on the request; the whole security chain, run as a plain {@code Filter}, loads the saved context
     * before the request filter, which built the other user's real context. Until main-application plan M3.11 Spring did
     * not close this route, because the API chain's repository was Spring's request-attribute one; what closed it was
     * {@code ScopingArchitectureTest.USES_SPRING_SECURITY}: no unreviewed production class may use those pieces.
     *
     * <p><b>Since M3.11 the chain's only repository is {@code AppSecurityContextRepository}</b> (section 5a (c),
     * Amendment 23 (s)), which loads a context from an admitted session cookie and nothing else, so a context saved on
     * the request by another repository is never loaded: the made-up authentication does not reach the request filter,
     * no user scope is opened and the request is refused 401. The architecture rule stays the first line; this is now a
     * second one. (Until M3.11 this test asserted the route open, a fact of Spring's then repository; the change is
     * stricter and named in the step's evidence.)
     */
    @Test
    void aSavedContextOnTheRequestNoLongerReachesTheWholeChain() throws Exception {
        UUID director = userId(DIRECTOR);
        AtomicReference<Boolean> reached = new AtomicReference<>(false);
        AtomicReference<AccessContext> seen = new AtomicReference<>();
        MockHttpServletResponse response = new MockHttpServletResponse();

        try {
            new SecurityChainViolationFixtures.RogueSavedContextLogin()
                    .run(
                            springSecurityFilterChain,
                            new MockHttpServletRequest("GET", RESULTS),
                            response,
                            (request, ignored) -> {
                                reached.set(true);
                                seen.set(AccessContextHolder.current().orElse(null));
                            },
                            madeUpToken(director));
        } finally {
            SecurityContextHolder.clearContext();
        }

        assertThat(reached.get()).as("the downstream chain").isFalse();
        assertThat(seen.get()).as("no user scope was opened").isNull();
        assertThat(response.getStatus()).isEqualTo(401);
    }

    private static Jwt madeUpToken(UUID subject) {
        return Jwt.withTokenValue("synthetic-made-up")
                .header("alg", "none")
                .subject(subject.toString())
                .build();
    }

    private static JsonNode withoutInstance(JsonNode problem) {
        tools.jackson.databind.node.ObjectNode copy = (tools.jackson.databind.node.ObjectNode) problem.deepCopy();
        copy.remove("instance");
        return copy;
    }

    private static String uniqueUsername(String prefix) {
        return prefix + "." + Long.toString(System.nanoTime(), 36);
    }

    /** A new enabled user without grants whose password is {@link #PROBE_PASSWORD}. */
    private UUID probeUser(String username) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO app_user (id, username, password_hash, display_name, enabled, created_at)
                        VALUES (:id, :username, :hash, 'Probe user', true, now())
                        """)
                .param("id", id)
                .param("username", username)
                .param("hash", passwordEncoder.encode(PROBE_PASSWORD))
                .update();
        return id;
    }

    private void grantSerologyDataEntry(UUID userId) {
        jdbc.sql("""
                        INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                        VALUES (:id, :user, :department, :role, false)
                        """)
                .param("id", UUID.randomUUID())
                .param("user", userId)
                .param("department", SEROLOGY)
                .param("role", SeededRoles.DATA_ENTRY_ID)
                .update();
    }
}
