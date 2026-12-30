package gy.gov.moh.nphrl.labplatform.identity.internal;

import static gy.gov.moh.nphrl.labplatform.identity.internal.SessionTestSupport.as;
import static gy.gov.moh.nphrl.labplatform.identity.internal.SessionTestSupport.browserAfter;
import static gy.gov.moh.nphrl.labplatform.identity.internal.SessionTestSupport.signIn;
import static gy.gov.moh.nphrl.labplatform.identity.internal.SessionTestSupport.signedIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionTestSupport.Browser;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * The local session over HTTP (main-application plan M3.11, M3.11b in Amendment 23's split): the sign-in sets the
 * session cookie with the attributes of section 5a (h)'s table and starts one row; no servlet session exists on any
 * authenticated request (also checked on every answer by the base's {@code alwaysExpect}); a fresh request with the
 * cookie alone rebuilds the context from the database; sign-out ends the row and its answer sets and deletes no cookie;
 * the replayed cookie then gets 401 {@code session-ended}, also without {@code Set-Cookie}; the mode; and an isolation
 * case per scoped endpoint family through the session (the session's answer is the token's, and a refusal).
 *
 * <p>Planted fault (M3.11b): {@code HttpOnly} off on the session cookie turns
 * {@link #signInSetsTheSessionCookieWithItsAttributesAndOneRow} red.
 */
class SessionIT extends DepartmentIsolationIT {

    @Test
    void signInSetsTheSessionCookieWithItsAttributesAndOneRow() throws Exception {
        int liveBefore = liveSessions(HAEM_CHEM_ENTRY);

        MvcResult result = signIn(mockMvc, HAEM_CHEM_ENTRY, SEED_PASSWORD, SessionTestSupport.TEST_CSRF_TOKEN, null);

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        List<String> sessionCookies = result.getResponse().getHeaders(HttpHeaders.SET_COOKIE).stream()
                .filter(header -> header.startsWith(SessionCookies.SESSION + "="))
                .toList();
        assertThat(sessionCookies).as("exactly one session cookie").hasSize(1);
        String header = sessionCookies.getFirst();
        List<String> attributes = attributes(header);
        assertThat(attributes).contains("HttpOnly", "Secure", "SameSite=Lax", "Path=/");
        assertThat(attributes).noneMatch(attribute -> attribute.startsWith("Domain"));
        assertThat(attributes).noneMatch(attribute -> attribute.startsWith("Max-Age"));
        assertThat(attributes).noneMatch(attribute -> attribute.startsWith("Expires"));
        assertThat(NoServletSessionChecks.setCookieNames(result.getResponse()))
                .as("only the session cookie and, from M3.12k, the renewed CSRF cookie")
                .containsExactlyInAnyOrder(SessionCookies.SESSION, SessionCookies.CSRF);
        assertThat(result.getRequest().getSession(false)).isNull();

        JsonNode body = json(result);
        assertThat(body.get("binding").asString()).isNotBlank();
        assertThat(body.at("/user/username").asString()).isEqualTo(HAEM_CHEM_ENTRY);
        Instant idle = Instant.parse(body.get("idleDeadline").asString());
        Instant absolute = Instant.parse(body.get("absoluteDeadline").asString());
        assertThat(idle).isBeforeOrEqualTo(absolute);
        assertThat(liveSessions(HAEM_CHEM_ENTRY)).isEqualTo(liveBefore + 1);
        assertThat(body.toString()
                        .contains(SessionTestSupport.setCookieValue(result.getResponse(), SessionCookies.SESSION)
                                .orElseThrow()))
                .as("the session cookie's value is in the body")
                .isFalse();
    }

    @Test
    void aFreshRequestWithTheCookieAloneRebuildsTheContextFromTheDatabase() throws Exception {
        Browser browser = signedIn(mockMvc, jsonMapper, SEROLOGY_HEAD, SEED_PASSWORD);

        MvcResult session = mockMvc.perform(as(browser, get(SecurityConfiguration.SESSION_PATH)))
                .andReturn();
        MvcResult me = mockMvc.perform(as(browser, get("/api/v1/me"))).andReturn();

        assertThat(session.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(session).get("binding").asString().equals(browser.binding()))
                .as("the session read answers the sign-in's binding")
                .isTrue();
        assertThat(json(session).at("/user/username").asString()).isEqualTo(SEROLOGY_HEAD);
        assertThat(json(session).has("serverTime")).isTrue();
        assertThat(me.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(me).get("username").asString()).isEqualTo(SEROLOGY_HEAD);
        for (MvcResult result : List.of(session, me)) {
            assertThat(result.getRequest().getSession(false))
                    .as("servlet session")
                    .isNull();
            assertThat(NoServletSessionChecks.setCookieNames(result.getResponse()))
                    .isEmpty();
        }
    }

    @Test
    void signOutEndsTheRowAndSetsNoCookieAndTheReplayedCookieGetsSessionEnded() throws Exception {
        Browser browser = signedIn(mockMvc, jsonMapper, SEROLOGY_ENTRY, SEED_PASSWORD);
        UUID sessionId = sessionIdOf(browser);

        MvcResult signOut = mockMvc.perform(as(browser, post(SecurityConfiguration.LOGOUT_PATH)))
                .andReturn();

        assertThat(signOut.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(signOut).has("providerLogoutUrl")).isTrue();
        assertThat(json(signOut).get("providerLogoutUrl").isNull()).isTrue();
        assertThat(NoServletSessionChecks.setCookieNames(signOut.getResponse()))
                .as("no cookie set or deleted")
                .isEmpty();
        assertThat(jdbc.sql("SELECT end_reason FROM user_session WHERE id = :id")
                        .param("id", sessionId)
                        .query(String.class)
                        .single())
                .isEqualTo("SIGNED_OUT");
        assertThat(jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'SIGNED_OUT' AND entity_id = :id")
                        .param("id", sessionId)
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);

        for (MvcResult replay : List.of(
                mockMvc.perform(as(browser, get("/api/v1/me"))).andReturn(),
                mockMvc.perform(as(browser, get(SecurityConfiguration.SESSION_PATH)))
                        .andReturn())) {
            assertThat(replay.getResponse().getStatus()).isEqualTo(401);
            assertThat(json(replay).get("type").asString()).isEqualTo(SessionProblems.SESSION_ENDED_TYPE);
            assertThat(NoServletSessionChecks.setCookieNames(replay.getResponse()))
                    .isEmpty();
        }
    }

    @Test
    void aSecondSignInReplacesTheSessionTheBrowserStillCarries() throws Exception {
        Browser first = signedIn(mockMvc, jsonMapper, HAEM_CHEM_HEAD, SEED_PASSWORD);
        UUID firstId = sessionIdOf(first);

        Browser second = browserAfter(
                signIn(mockMvc, HAEM_CHEM_HEAD, SEED_PASSWORD, first.csrf(), first.cookie()), jsonMapper, first.csrf());

        assertThat(second.cookie().equals(first.cookie()))
                .as("the second sign-in answers the first one's session cookie")
                .isFalse();
        assertThat(jdbc.sql("SELECT end_reason FROM user_session WHERE id = :id")
                        .param("id", firstId)
                        .query(String.class)
                        .single())
                .isEqualTo("REPLACED");
        assertThat(mockMvc.perform(as(second, get("/api/v1/me")))
                        .andReturn()
                        .getResponse()
                        .getStatus())
                .isEqualTo(200);
    }

    /**
     * Erratum 7 to section 5a, X148, step M3.12m: a local sign-in sent with a live session cookie and a bearer token gets
     * the sign-in's own answer, not the refused-token 401: the bearer token resolver's public check comes before the one
     * both-credentials check, so a stale token beside a cookie cannot block signing in again. The cookie is read only to
     * end its session as {@code REPLACED} on success.
     */
    @Test
    void aLocalSignInWithALiveCookieAndABearerTokenGetsTheSignInsOwnAnswer() throws Exception {
        Browser first = signedIn(mockMvc, jsonMapper, HAEM_CHEM_HEAD, SEED_PASSWORD);
        UUID firstId = sessionIdOf(first);
        String token = tokenFor(HAEM_CHEM_HEAD);

        MvcResult signIn = mockMvc.perform(post(SessionTestSupport.LOCAL_SIGN_IN)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + HAEM_CHEM_HEAD + "\",\"password\":\"" + SEED_PASSWORD + "\"}")
                        .cookie(
                                new jakarta.servlet.http.Cookie(SessionCookies.SESSION, first.cookie()),
                                new jakarta.servlet.http.Cookie(SessionCookies.CSRF, first.csrf()))
                        .header(SessionCookies.CSRF_HEADER, first.csrf())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andReturn();

        assertThat(signIn.getResponse().getStatus())
                .as("the sign-in's own answer, not the refused-token 401")
                .isEqualTo(200);
        assertThat(SessionTestSupport.setCookieValue(signIn.getResponse(), SessionCookies.SESSION)
                        .isPresent())
                .as("a session cookie is set")
                .isTrue();
        assertThat(jdbc.sql("SELECT end_reason FROM user_session WHERE id = :id")
                        .param("id", firstId)
                        .query(String.class)
                        .single())
                .as("the cookie's session ended as replaced")
                .isEqualTo("REPLACED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"nobody.here", HAEM_CHEM_HEAD})
    void aRefusedSignInSetsNoCookieAndStartsNoSession(String username) throws Exception {
        int rowsBefore = jdbc.sql("SELECT count(*) FROM user_session")
                .query(Integer.class)
                .single();

        MvcResult result =
                signIn(mockMvc, username, "synthetic-wrong-password", SessionTestSupport.TEST_CSRF_TOKEN, null);

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        assertThat(NoServletSessionChecks.setCookieNames(result.getResponse())).isEmpty();
        assertThat(jdbc.sql("SELECT count(*) FROM user_session")
                        .query(Integer.class)
                        .single())
                .isEqualTo(rowsBefore);
    }

    @Test
    void theModeIsPublicAndLocalHere() throws Exception {
        MvcResult result = mockMvc.perform(get(SecurityConfiguration.MODE_PATH)).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(result).get("mode").asString()).isEqualTo("local");
        assertThat(json(result).get("providerLogoutOrigin").isNull()).isTrue();
        assertThat(NoServletSessionChecks.setCookieNames(result.getResponse())).isEmpty();
    }

    @Test
    void theSessionReadAndSignOutNeedASession() throws Exception {
        assertThat(mockMvc.perform(get(SecurityConfiguration.SESSION_PATH))
                        .andReturn()
                        .getResponse()
                        .getStatus())
                .isEqualTo(401);
        // With a CSRF token: from M3.12 the sign-out needs one even without a session cookie (section 5a (h)).
        assertThat(mockMvc.perform(SessionTestSupport.withCsrf(
                                SessionTestSupport.TEST_CSRF_TOKEN, post(SecurityConfiguration.LOGOUT_PATH)))
                        .andReturn()
                        .getResponse()
                        .getStatus())
                .isEqualTo(401);
        // A token of compatibility C1 has no session: the session read answers session-ended.
        MvcResult byToken = getWithToken(tokenFor(HAEM_CHEM_ENTRY), SecurityConfiguration.SESSION_PATH);
        assertThat(byToken.getResponse().getStatus()).isEqualTo(401);
        assertThat(json(byToken).get("type").asString()).isEqualTo(SessionProblems.SESSION_ENDED_TYPE);
    }

    /**
     * One case per scoped endpoint family: a Haematology/Chemistry user's session is refused Serology's (or another
     * department's, or the Director's) data exactly as that user's token is: the same status, and a refusal.
     */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "/api/v1/departments/serology/tests",
                "/api/v1/departments/serology/form-schema?test=dengue_ns1",
                "/api/v1/metrics/results.volume?department=serology&range=7d",
                "/api/v1/departments/serology/dashboard?range=7d",
                "/api/v1/exports/csv?department=serology&range=7d",
                "/api/v1/metrics/amr.cultures?department=microbiology&range=7d",
                "/api/v1/hub",
                "/api/v1/audit-events"
            })
    void aSessionIsRefusedAnotherDepartmentsDataAsItsTokenIs(String path) throws Exception {
        Browser browser = signedIn(mockMvc, jsonMapper, HAEM_CHEM_ENTRY, SEED_PASSWORD);

        MvcResult bySession = mockMvc.perform(as(browser, get(path))).andReturn();
        MvcResult byToken = getAs(HAEM_CHEM_ENTRY, path);

        assertThat(bySession.getResponse().getStatus())
                .as(path)
                .isIn(403, 404)
                .isEqualTo(byToken.getResponse().getStatus());
    }

    private UUID sessionIdOf(Browser browser) throws Exception {
        MvcResult session = mockMvc.perform(as(browser, get(SecurityConfiguration.SESSION_PATH)))
                .andReturn();
        assertThat(session.getResponse().getStatus()).isEqualTo(200);
        return jdbc.sql("""
                        SELECT id FROM user_session
                        WHERE binding = :binding AND ended_at IS NULL
                        """)
                .param("binding", browser.binding())
                .query(UUID.class)
                .single();
    }

    /**
     * X71's first bullet (code review of unit M3-U4a, round 1, finding 3 (a)): the session id never reaches the browser.
     * The sign-in answer, {@code GET /api/v1/session} and the sign-out answer carry exactly their documented fields, so no
     * {@code id} or {@code sessionId} can appear in any of them.
     */
    @Test
    void theSignInTheSessionReadAndTheSignOutCarryExactlyTheirFields() throws Exception {
        MvcResult signIn = signIn(mockMvc, SEROLOGY_ENTRY, SEED_PASSWORD, SessionTestSupport.TEST_CSRF_TOKEN, null);
        Browser browser = SessionTestSupport.browserAfter(signIn, jsonMapper, SessionTestSupport.TEST_CSRF_TOKEN);
        MvcResult read = mockMvc.perform(as(browser, get(SecurityConfiguration.SESSION_PATH)))
                .andReturn();
        MvcResult signOut = mockMvc.perform(as(browser, post(SecurityConfiguration.LOGOUT_PATH)))
                .andReturn();

        for (MvcResult session : List.of(signIn, read)) {
            assertThat(json(session).propertyNames())
                    .containsExactlyInAnyOrder("binding", "idleDeadline", "absoluteDeadline", "serverTime", "user");
            assertThat(json(session).get("user").propertyNames()).containsExactlyInAnyOrder("username", "displayName");
        }
        assertThat(signOut.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(signOut).propertyNames()).containsExactly("providerLogoutUrl");
        assertThat(json(signOut).get("providerLogoutUrl").isNull())
                .as("local mode: none")
                .isTrue();
        UUID sessionId = jdbc.sql("SELECT id FROM user_session WHERE binding = :binding")
                .param("binding", browser.binding())
                .query(UUID.class)
                .single();
        for (MvcResult answer : List.of(signIn, read, signOut)) {
            assertThat(answer.getResponse().getContentAsString().contains(sessionId.toString()))
                    .as("the session id is in an answer")
                    .isFalse();
        }
    }

    /**
     * The local sign-in takes JSON only (privacy review of unit M3-U4a, round 1, finding 2): a cross-site form can send
     * {@code text/plain} (or a form encoding) without a preflight, so a body of another type is refused 415 before it is
     * read, and no cookie is set and no session started. Sent with a valid CSRF token since step M3.12k (without one the
     * CSRF filter refuses it first).
     */
    @ParameterizedTest
    @ValueSource(strings = {"text/plain", "application/x-www-form-urlencoded"})
    void aSignInBodyThatIsNotJsonIsRefused415AndSetsNoCookie(String contentType) throws Exception {
        int liveBefore = liveSessions(SEROLOGY_ENTRY);

        MvcResult result = mockMvc.perform(SessionTestSupport.withCsrf(
                        SessionTestSupport.TEST_CSRF_TOKEN,
                        post(SessionTestSupport.LOCAL_SIGN_IN)
                                .contentType(contentType)
                                .content("{\"username\":\"" + SEROLOGY_ENTRY + "\",\"password\":\"" + SEED_PASSWORD
                                        + "\",\"z\":\"=\"}")))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(415);
        assertThat(NoServletSessionChecks.setCookieNames(result.getResponse())).isEmpty();
        assertThat(liveSessions(SEROLOGY_ENTRY)).isEqualTo(liveBefore);
    }

    private int liveSessions(String username) {
        return jdbc.sql("SELECT count(*) FROM user_session WHERE user_id = :user AND ended_at IS NULL")
                .param("user", userId(username))
                .query(Integer.class)
                .single();
    }

    private static List<String> attributes(String setCookie) {
        return List.of(setCookie.split(";")).stream().skip(1).map(String::strip).toList();
    }
}
