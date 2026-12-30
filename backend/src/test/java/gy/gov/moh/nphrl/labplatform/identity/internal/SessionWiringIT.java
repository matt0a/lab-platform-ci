package gy.gov.moh.nphrl.labplatform.identity.internal;

import static gy.gov.moh.nphrl.labplatform.identity.internal.SessionTestSupport.as;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.identity.SessionEndReason;
import gy.gov.moh.nphrl.labplatform.identity.SessionMethod;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.StartedSession;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionTestSupport.Browser;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AuthenticationFilter;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.test.web.servlet.MvcResult;

/**
 * The security wiring of sessions (main-application plan M3.11 as Amendment 23 splits it): the session cookie alone
 * rebuilds the context through {@link AppSecurityContextRepository}, {@code @PreAuthorize} works on the authorities
 * {@link AccessContextFilter} gives an {@link AppRequestAuthentication}, a disabled user's session is refused, the
 * repository's (s) rows for the types built here, {@code containsContext}, and Spring's default logout is off.
 *
 * <p>Sessions are started through {@link SessionService} itself (the sign-in endpoint is M3.11b's). Every request
 * sends the session cookie, a CSRF cookie and header and the binding ({@link SessionTestSupport}), so the class stays
 * valid when M3.12 turns both checks on. The base's {@code alwaysExpect} checks every answer for a servlet session and
 * for cookies.
 *
 * <p>Planted faults (Amendment 23, M3.11): {@code logout} left at Spring's default turns
 * {@link #theDefaultLogoutPathIsNotHandled} red (a redirect, not 404); no session branch in
 * {@link AccessContextFilter} turns {@link #aSessionCookieAloneRebuildsTheContext} and the 200 case of
 * {@link #preAuthorizeAnswersAsTheSessionUsersPermissionsSay} red; {@code saveContext} saving any type (writing a
 * cookie) turns {@link #saveContextStoresNothingForTheOtherTypesAndWarnsOnce} red.
 */
@ExtendWith(OutputCaptureExtension.class)
class SessionWiringIT extends DepartmentIsolationIT {

    @Autowired
    private SessionService sessions;

    @Autowired
    private SessionClock clock;

    @Autowired
    private AppSecurityContextRepository repository;

    @Autowired
    private List<SecurityFilterChain> chains;

    private final List<UUID> started = new ArrayList<>();

    @AfterEach
    void endSessionsStartedHere() {
        for (UUID sessionId : started) {
            sessions.end(sessionId, SessionEndReason.SIGNED_OUT, clock.now());
        }
        started.clear();
    }

    @Test
    void aSessionCookieAloneRebuildsTheContext() throws Exception {
        Browser browser = startFor(HAEM_CHEM_HEAD);

        MvcResult result = mockMvc.perform(as(browser, get("/api/v1/me"))).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(result).get("username").asString()).isEqualTo(HAEM_CHEM_HEAD);
        assertThat(result.getRequest().getHeader(HttpHeaders.AUTHORIZATION)).isNull();
        assertThat(NoServletSessionChecks.setCookieNames(result.getResponse())).isEmpty();
    }

    @Test
    void preAuthorizeAnswersAsTheSessionUsersPermissionsSay() throws Exception {
        assertThat(mockMvc.perform(as(startFor(DIRECTOR), get("/api/v1/hub")))
                        .andReturn()
                        .getResponse()
                        .getStatus())
                .as("HUB_READ held")
                .isEqualTo(200);
        assertThat(mockMvc.perform(as(startFor(HAEM_CHEM_HEAD), get("/api/v1/hub")))
                        .andReturn()
                        .getResponse()
                        .getStatus())
                .as("HUB_READ not held")
                .isEqualTo(403);
    }

    @Test
    void aDisabledUsersSessionIsRefusedWithSessionEnded() throws Exception {
        Browser browser = startFor(SEROLOGY_ENTRY);
        UUID user = userId(SEROLOGY_ENTRY);
        setEnabled(user, false);
        try {
            MvcResult result = mockMvc.perform(as(browser, get("/api/v1/me"))).andReturn();

            assertThat(result.getResponse().getStatus()).isEqualTo(401);
            assertThat(json(result).get("type").asString()).isEqualTo(SessionProblems.SESSION_ENDED_TYPE);
            assertThat(result.getResponse().getHeader(HttpHeaders.WWW_AUTHENTICATE))
                    .isNull();
            assertThat(NoServletSessionChecks.setCookieNames(result.getResponse()))
                    .isEmpty();
        } finally {
            setEnabled(user, true);
        }
    }

    @Test
    void anUnknownSessionCookieIsRefusedWithSessionEndedAndNoCookie() throws Exception {
        // Well formed (32 random bytes, base64url) but never issued, so admit reads the table and finds nothing.
        Browser stranger = new Browser(SessionTokens.newValue(), "unknown-binding", SessionTestSupport.TEST_CSRF_TOKEN);

        MvcResult result = mockMvc.perform(as(stranger, get("/api/v1/me"))).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        assertThat(json(result).get("type").asString()).isEqualTo(SessionProblems.SESSION_ENDED_TYPE);
        assertThat(NoServletSessionChecks.setCookieNames(result.getResponse())).isEmpty();
    }

    /**
     * Unit M3-U4's privacy review, duty "one answer for every refusal": an unknown token, a token that is not a token at
     * all, a session found past its deadlines (ended by this request) and a live session whose user is not active all
     * get the same status, the same headers that matter and byte for byte the same body, so a cookie cannot be used to
     * learn whether an account is active. The bearer answer is the control: it differs, so the comparison can fail.
     */
    @Test
    void everyRefusedSessionCookieGetsTheSameAnswer() throws Exception {
        Browser unknown = new Browser(SessionTokens.newValue(), null, SessionTestSupport.TEST_CSRF_TOKEN);
        Browser notAToken = new Browser("not-a-session-token-test-only", null, SessionTestSupport.TEST_CSRF_TOKEN);
        StartedSession old = sessions.start(
                userId(HAEM_CHEM_ENTRY), SessionMethod.LOCAL, null, clock.now().minus(java.time.Duration.ofHours(9)));
        started.add(old.sessionId());
        Browser expired = new Browser(old.token(), old.binding(), SessionTestSupport.TEST_CSRF_TOKEN);
        Browser inactive = startFor(SEROLOGY_ENTRY);

        List<MockHttpServletResponse> answers = new ArrayList<>();
        answers.add(mockMvc.perform(as(unknown, get("/api/v1/me"))).andReturn().getResponse());
        answers.add(
                mockMvc.perform(as(notAToken, get("/api/v1/me"))).andReturn().getResponse());
        answers.add(mockMvc.perform(as(expired, get("/api/v1/me"))).andReturn().getResponse());
        UUID user = userId(SEROLOGY_ENTRY);
        setEnabled(user, false);
        try {
            answers.add(
                    mockMvc.perform(as(inactive, get("/api/v1/me"))).andReturn().getResponse());
        } finally {
            setEnabled(user, true);
        }

        assertThat(jdbc.sql("SELECT end_reason FROM user_session WHERE id = :id")
                        .param("id", old.sessionId())
                        .query(String.class)
                        .single())
                .as("the expired session was really found past its deadlines and ended")
                .isEqualTo("IDLE");
        MockHttpServletResponse first = answers.getFirst();
        assertThat(first.getStatus()).isEqualTo(401);
        assertThat(first.getContentAsString()).isEqualTo(SessionProblems.SESSION_ENDED_BODY);
        for (MockHttpServletResponse answer : answers) {
            assertThat(answer.getStatus()).isEqualTo(401);
            assertThat(answer.getContentType()).isEqualTo(first.getContentType());
            assertThat(answer.getContentAsString()).isEqualTo(first.getContentAsString());
            assertThat(answer.getHeader(HttpHeaders.WWW_AUTHENTICATE)).isNull();
            assertThat(NoServletSessionChecks.setCookieNames(answer)).isEmpty();
        }
        MockHttpServletResponse bearer = mockMvc.perform(
                        get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-valid-token-test-only"))
                .andReturn()
                .getResponse();
        assertThat(bearer.getStatus()).isEqualTo(401);
        assertThat(bearer.getContentAsString()).as("the control differs").isNotEqualTo(first.getContentAsString());
    }

    /**
     * A request with both a session cookie (in whatever state) and an {@code Authorization: Bearer} header is refused
     * 401, never decided for one of them (the main session's decision of 26 Dec 2026, from the privacy review of unit
     * M3-U4a's confirm round, note 1, replacing "the cookie decides"): the bearer token filter refuses it before the
     * session is loaded, any scope opened or the token validated, in the form of a refused token's 401
     * ({@link ProblemDetailsAuthenticationEntryPoint#BODY}, a {@code Bearer} challenge). Live cookie with the same user's
     * valid token, live cookie with another user's valid token (an export, which would write an {@code EXPORT_CREATED}
     * row under its user: no row under either and the session row unchanged), live cookie with an invalid token, and an
     * ended cookie with a valid token: each 401. The controls: the cookie alone is a session request, the token alone a
     * token request (C1).
     */
    @Test
    void aRequestWithBothASessionCookieAndABearerTokenIsRefused() throws Exception {
        Browser cookie = startFor(HAEM_CHEM_HEAD);
        UUID sessionId = started.getLast();
        String sameUsersToken = tokenFor(HAEM_CHEM_HEAD);
        String otherUsersToken = tokenFor(SEROLOGY_HEAD);
        // Erratum 7 to section 5a, X145 (j): an export the token's user may make, the same request as
        // theRefusedExportWritesItsRowWithTheTokenAlone, so "no row" holds on the token's side as well.
        String export = "/api/v1/exports/csv?department=serology&range=7d";
        int rowsBefore = auditRows(HAEM_CHEM_HEAD) + auditRows(SEROLOGY_HEAD);
        Map<String, Object> sessionBefore = sessionRow(sessionId);

        MvcResult sameUser = mockMvc.perform(
                        as(cookie, get("/api/v1/me")).header(HttpHeaders.AUTHORIZATION, "Bearer " + sameUsersToken))
                .andReturn();
        MvcResult otherUser = mockMvc.perform(
                        as(cookie, get(export)).header(HttpHeaders.AUTHORIZATION, "Bearer " + otherUsersToken))
                .andReturn();
        MvcResult invalidToken = mockMvc.perform(as(cookie, get("/api/v1/me"))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer not-a-valid-token-test-only"))
                .andReturn();
        int rowsAfter = auditRows(HAEM_CHEM_HEAD) + auditRows(SEROLOGY_HEAD);
        Map<String, Object> sessionAfter = sessionRow(sessionId);
        MvcResult cookieAlone = mockMvc.perform(as(cookie, get("/api/v1/me"))).andReturn();
        sessions.end(sessionId, SessionEndReason.SIGNED_OUT, clock.now());
        MvcResult endedCookie = mockMvc.perform(
                        as(cookie, get("/api/v1/me")).header(HttpHeaders.AUTHORIZATION, "Bearer " + sameUsersToken))
                .andReturn();
        MvcResult tokenAlone = mockMvc.perform(
                        get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + otherUsersToken))
                .andReturn();

        // The rows first (Erratum 7 to section 5a, X145 (j)): with the refusal removed, the export round would write
        // its
        // row under the token's user, and this is the assertion that says so.
        assertThat(rowsAfter).as("no audit row under either user").isEqualTo(rowsBefore);
        assertThat(sessionAfter).as("the session row unchanged (no activity)").isEqualTo(sessionBefore);
        for (MvcResult refused : List.of(sameUser, otherUser, invalidToken, endedCookie)) {
            assertThat(refused.getResponse().getStatus()).isEqualTo(401);
            assertThat(refused.getResponse().getContentAsString())
                    .isEqualTo(ProblemDetailsAuthenticationEntryPoint.BODY);
            assertThat(refused.getResponse().getHeader(HttpHeaders.WWW_AUTHENTICATE))
                    .startsWith("Bearer");
        }
        assertThat(cookieAlone.getResponse().getStatus())
                .as("control: the cookie alone")
                .isEqualTo(200);
        assertThat(json(cookieAlone).get("username").asString()).isEqualTo(HAEM_CHEM_HEAD);
        assertThat(tokenAlone.getResponse().getStatus())
                .as("control: the token alone")
                .isEqualTo(200);
        assertThat(json(tokenAlone).get("username").asString()).isEqualTo(SEROLOGY_HEAD);
    }

    /**
     * The ERROR dispatch of a request authenticated by its bearer token keeps that token's authentication (the unit's
     * full run, {@code ServletContainerLoggingIT} case 12: a failing bearer request answered 401 instead of its 500),
     * and nothing else is taken from Spring's request attribute: not on a REQUEST dispatch (A27-U0's saved-context route
     * stays closed), and not an authentication of another type. The real error dispatch through Tomcat is case 12's.
     */
    @Test
    void anErrorDispatchKeepsOnlyItsOwnRequestsBearerAuthentication() {
        JwtAuthenticationToken token = new JwtAuthenticationToken(Jwt.withTokenValue("synthetic-test-only")
                .header("alg", "none")
                .subject(UUID.randomUUID().toString())
                .build());
        RequestAttributeSecurityContextRepository bearerFilters = new RequestAttributeSecurityContextRepository();

        MockHttpServletRequest error = new MockHttpServletRequest("GET", "/error");
        error.setDispatcherType(DispatcherType.ERROR);
        bearerFilters.saveContext(new SecurityContextImpl(token), error, new MockHttpServletResponse());
        MockHttpServletRequest plain = new MockHttpServletRequest("GET", "/api/v1/me");
        bearerFilters.saveContext(new SecurityContextImpl(token), plain, new MockHttpServletResponse());
        MockHttpServletRequest otherType = new MockHttpServletRequest("GET", "/error");
        otherType.setDispatcherType(DispatcherType.ERROR);
        bearerFilters.saveContext(
                new SecurityContextImpl(
                        UsernamePasswordAuthenticationToken.authenticated("synthetic", null, List.of())),
                otherType,
                new MockHttpServletResponse());

        assertThat(repository.loadDeferredContext(error).get().getAuthentication())
                .as("the error dispatch of a bearer request")
                .isSameAs(token);
        assertThat(repository.loadDeferredContext(plain).get().getAuthentication())
                .as("a REQUEST dispatch never reads the attribute")
                .isNull();
        assertThat(repository.loadDeferredContext(otherType).get().getAuthentication())
                .as("only the token's own authentication")
                .isNull();
    }

    /** The same refused export, by the token alone, writes its row: the "no row" above is not vacuous. */
    @Test
    void theRefusedExportWritesItsRowWithTheTokenAlone() throws Exception {
        int before = auditRows(SEROLOGY_HEAD);

        MvcResult export = mockMvc.perform(get("/api/v1/exports/csv?department=serology&range=7d")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(SEROLOGY_HEAD)))
                .andReturn();

        assertThat(export.getResponse().getStatus()).isEqualTo(200);
        assertThat(auditRows(SEROLOGY_HEAD)).isEqualTo(before + 1);
    }

    /**
     * Erratum 7 to section 5a, X146 (a case X125 named that unit M3-U4a did not build): the cookie of a session past its
     * idle deadline and not yet ended, with a valid token, gets the refused token's 401 before any admission, which
     * would have ended it: no {@code SIGNED_OUT} row, the session row unchanged and not ended. The control: the same
     * cookie alone is refused by
     * admission, which does end it ({@code IDLE}), so the cookie really was past its deadline.
     */
    @Test
    void aCookiePastItsIdleDeadlineWithABearerTokenIsRefusedBeforeAdmissionCouldEndIt() throws Exception {
        StartedSession old = sessions.start(
                userId(HAEM_CHEM_HEAD), SessionMethod.LOCAL, null, clock.now().minus(Duration.ofHours(1)));
        started.add(old.sessionId());
        Browser expired = new Browser(old.token(), old.binding(), SessionTestSupport.TEST_CSRF_TOKEN);
        String token = tokenFor(HAEM_CHEM_HEAD);
        Map<String, Object> before = sessionRow(old.sessionId());
        int signedOutBefore = signedOutRows(old.sessionId());

        MvcResult refused = mockMvc.perform(
                        as(expired, get("/api/v1/me")).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andReturn();
        int signedOutAfter = signedOutRows(old.sessionId());
        Map<String, Object> after = sessionRow(old.sessionId());
        MvcResult cookieAlone = mockMvc.perform(as(expired, get("/api/v1/me"))).andReturn();

        // "No SIGNED_OUT" first: a refusal that came only after an admission would have ended the session here.
        assertThat(signedOutAfter).as("no SIGNED_OUT row").isEqualTo(signedOutBefore);
        assertThat(after).as("the session row unchanged").isEqualTo(before);
        assertThat(after.get("ended_at")).as("not ended").isNull();
        assertThat(refused.getResponse().getStatus()).isEqualTo(401);
        assertThat(refused.getResponse().getContentAsString()).isEqualTo(ProblemDetailsAuthenticationEntryPoint.BODY);
        assertThat(refused.getResponse().getHeader(HttpHeaders.WWW_AUTHENTICATE))
                .startsWith("Bearer");
        assertThat(cookieAlone.getResponse().getStatus())
                .as("control: the cookie alone is refused")
                .isEqualTo(401);
        assertThat(sessionRow(old.sessionId()).get("end_reason"))
                .as("control: admission ends it, so it was past its idle deadline")
                .isEqualTo("IDLE");
        assertThat(signedOutRows(old.sessionId()))
                .as("control: admission writes its SIGNED_OUT row")
                .isEqualTo(signedOutBefore + 1);
    }

    /**
     * Erratum 7 to section 5a, X146 (the other case X125 named): a sign-out with a live cookie and a valid token gets
     * the refused token's 401 (the sign-out is not a public request), writes no audit row, and the session is still live
     * afterwards: the cookie alone is admitted.
     */
    @Test
    void aSignOutWithBothASessionCookieAndABearerTokenIsRefusedAndTheSessionStaysLive() throws Exception {
        Browser cookie = startFor(HAEM_CHEM_HEAD);
        UUID sessionId = started.getLast();
        String token = tokenFor(HAEM_CHEM_HEAD);
        int rowsBefore = auditRowsOf(HAEM_CHEM_HEAD, sessionId);
        Map<String, Object> before = sessionRow(sessionId);

        MvcResult refused = mockMvc.perform(as(cookie, post(SecurityConfiguration.LOGOUT_PATH))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andReturn();
        int rowsAfter = auditRowsOf(HAEM_CHEM_HEAD, sessionId);
        Map<String, Object> after = sessionRow(sessionId);
        MvcResult stillLive = mockMvc.perform(as(cookie, get("/api/v1/me"))).andReturn();

        assertThat(refused.getResponse().getStatus()).isEqualTo(401);
        assertThat(refused.getResponse().getContentAsString()).isEqualTo(ProblemDetailsAuthenticationEntryPoint.BODY);
        assertThat(refused.getResponse().getHeader(HttpHeaders.WWW_AUTHENTICATE))
                .startsWith("Bearer");
        assertThat(rowsAfter).as("no audit row").isEqualTo(rowsBefore);
        assertThat(after).as("the session row unchanged").isEqualTo(before);
        assertThat(after.get("ended_at")).as("not ended").isNull();
        assertThat(stillLive.getResponse().getStatus())
                .as("the session is still live: the cookie alone is admitted")
                .isEqualTo(200);
        assertThat(json(stillLive).get("username").asString()).isEqualTo(HAEM_CHEM_HEAD);
    }

    /**
     * Reviews of unit M3-U5, round 1, point 2: Spring Security's DPoP support is off. Its configurer adds a filter that
     * reads {@code Authorization: DPoP} only where a chain asks for it ({@code oauth2ResourceServer(...).dPoP(...)},
     * spring-security-config 7.1.4), and no chain of the application does. So the scheme is no credential here: beside a
     * live cookie the request runs as the cookie's user, whatever valid token the header holds; alone it gets the
     * application's own 401; and it does not block a sign-in. Planted fault: {@code dPoP(...)} called on the API chain
     * turns this case and the next red.
     */
    @Test
    void theDpopSchemeIsNoCredentialHere() throws Exception {
        Browser cookie = startFor(HAEM_CHEM_HEAD);
        UUID sessionId = started.getLast();
        String otherUsers = "DPoP " + tokenFor(SEROLOGY_HEAD);
        Map<String, Object> before = sessionRow(sessionId);

        MvcResult besideTheCookie = mockMvc.perform(as(cookie, get("/api/v1/me"))
                        .header(HttpHeaders.AUTHORIZATION, otherUsers)
                        .header("DPoP", "synthetic-proof-test-only"))
                .andReturn();
        MvcResult alone = mockMvc.perform(get("/api/v1/me")
                        .header(HttpHeaders.AUTHORIZATION, otherUsers)
                        .header("DPoP", "synthetic-proof-test-only"))
                .andReturn();
        MvcResult signIn = mockMvc.perform(post(SessionTestSupport.LOCAL_SIGN_IN)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + HAEM_CHEM_ENTRY + "\",\"password\":\"" + SEED_PASSWORD + "\"}")
                        .cookie(new Cookie(SessionCookies.CSRF, SessionTestSupport.TEST_CSRF_TOKEN))
                        .header(SessionCookies.CSRF_HEADER, SessionTestSupport.TEST_CSRF_TOKEN)
                        .header(HttpHeaders.AUTHORIZATION, otherUsers)
                        .header("DPoP", "synthetic-proof-test-only"))
                .andReturn();

        assertThat(List.of(
                        besideTheCookie.getResponse().getStatus(),
                        alone.getResponse().getStatus(),
                        signIn.getResponse().getStatus()))
                .as("beside a live cookie, alone, and on a sign-in")
                .containsExactly(200, 401, 200);
        assertThat(json(besideTheCookie).get("username").asString())
                .as("the cookie's user, not the header's")
                .isEqualTo(HAEM_CHEM_HEAD);
        assertThat(sessionRow(sessionId)).as("the session row unchanged").isEqualTo(before);
        assertThat(alone.getResponse().getContentAsString())
                .as("the application's own 401 body")
                .isEqualTo(ProblemDetailsAuthenticationEntryPoint.BODY);
    }

    /** The same point, on the chains themselves: none holds the filter that DPoP support adds. */
    @Test
    void noChainHoldsSpringsGenericAuthenticationFilter() {
        assertThat(chains).as("control: the application's chains").isNotEmpty();
        assertThat(chains.stream()
                        .flatMap(chain -> chain.getFilters().stream())
                        .anyMatch(BearerTokenAuthenticationFilter.class::isInstance))
                .as("control: the API chain's bearer token filter is seen")
                .isTrue();
        assertThat(chains.stream()
                        .flatMap(chain -> chain.getFilters().stream())
                        .filter(AuthenticationFilter.class::isInstance)
                        .count())
                .as("AuthenticationFilter, which DPoP support adds")
                .isZero();
    }

    /**
     * Privacy confirm of unit M3-U5 (28 Dec 2026): Spring Security's resource server support adds a filter of its own
     * ({@code OAuth2ProtectedResourceMetadataFilter}, spring-security-oauth2-resource-server 7.1.4) that answers
     * {@code GET /.well-known/oauth-protected-resource}, and any path below it, before sign-in. Left as it is until step
     * M3.28 removes the token path, and pinned here so that it never says more: exactly three fields, two of them fixed
     * (the last is not true of this application's tokens), the first the request's own scheme, host and port and the path
     * after the fixed part. That no credential on it is read: {@code SessionRefusalStatementsIT}.
     */
    @Test
    void springsResourceMetadataAddressAnswersExactlyItsThreeFieldsBeforeSignIn() throws Exception {
        String address = "/.well-known/oauth-protected-resource";
        MvcResult itself = mockMvc.perform(get(address)).andReturn();
        MvcResult below = mockMvc.perform(get(address + "/synthetic")).andReturn();

        for (MvcResult answer : List.of(itself, below)) {
            assertThat(answer.getResponse().getStatus()).isEqualTo(200);
            assertThat(NoServletSessionChecks.setCookieNames(answer.getResponse()))
                    .isEmpty();
            assertThat(json(answer).propertyNames())
                    .containsExactlyInAnyOrder(
                            "resource", "bearer_methods_supported", "tls_client_certificate_bound_access_tokens");
            assertThat(json(answer).get("bearer_methods_supported").toString()).isEqualTo("[\"header\"]");
            assertThat(json(answer)
                            .get("tls_client_certificate_bound_access_tokens")
                            .toString())
                    .isEqualTo("true");
        }
        assertThat(json(itself).get("resource").asString())
                .as("scheme, host and port only")
                .matches("https?://[^/?#]+");
        assertThat(json(below).get("resource").asString())
                .as("the path after the fixed part is repeated")
                .matches("https?://[^/?#]+/synthetic");
    }

    private int signedOutRows(UUID sessionId) {
        return jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'SIGNED_OUT' AND entity_id = :id")
                .param("id", sessionId)
                .query(Integer.class)
                .single();
    }

    /** The audit rows naming {@code username} as actor or the session as entity. */
    private int auditRowsOf(String username, UUID sessionId) {
        return jdbc.sql("SELECT count(*) FROM audit_event WHERE actor_id = :user OR entity_id = :session")
                .param("user", userId(username))
                .param("session", sessionId)
                .query(Integer.class)
                .single();
    }

    private int auditRows(String username) {
        return jdbc.sql("SELECT count(*) FROM audit_event WHERE actor_id = :user")
                .param("user", userId(username))
                .query(Integer.class)
                .single();
    }

    private Map<String, Object> sessionRow(UUID sessionId) {
        return jdbc.sql(
                        "SELECT idle_deadline, absolute_deadline, ended_at, end_reason FROM user_session WHERE id = :id")
                .param("id", sessionId)
                .query()
                .singleRow();
    }

    @Test
    void anAppSessionAuthenticationIsNeverWrittenAndNoneIsNothing(CapturedOutput output) {
        int linesBefore = warnings(output);
        int rowsBefore = sessionRows();

        for (Authentication nothingToWrite : new Authentication[] {
            new AppSessionAuthentication(new AppPrincipal(userId(HAEM_CHEM_HEAD), UUID.randomUUID())),
            new AnonymousAuthenticationToken(
                    "synthetic-key", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")),
            null
        }) {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/me");
            MockHttpServletResponse response = new MockHttpServletResponse();
            repository.saveContext(new SecurityContextImpl(nothingToWrite), request, response);
            assertThat(NoServletSessionChecks.setCookieNames(response)).isEmpty();
            assertThat(request.getSession(false)).isNull();
        }
        repository.saveContext(null, new MockHttpServletRequest(), new MockHttpServletResponse());

        assertThat(sessionRows()).isEqualTo(rowsBefore);
        assertThat(warnings(output)).isEqualTo(linesBefore);
    }

    @Test
    void saveContextStoresNothingForTheOtherTypesAndWarnsOnce(CapturedOutput output) {
        int rowsBefore = sessionRows();
        AppPrincipal principal = new AppPrincipal(userId(HAEM_CHEM_HEAD), UUID.randomUUID());
        List<Authentication> others = List.of(
                new AppRequestAuthentication(principal, List.of(new SimpleGrantedAuthority("RESULT_READ"))),
                UsernamePasswordAuthenticationToken.authenticated(
                        HAEM_CHEM_HEAD, null, AuthorityUtils.createAuthorityList("RESULT_READ")),
                new TestingOnlyAuthentication());

        for (Authentication other : others) {
            int before = warnings(output);
            MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/results");
            MockHttpServletResponse response = new MockHttpServletResponse();
            SecurityContext context = new SecurityContextImpl(other);

            repository.saveContext(context, request, response);

            assertThat(NoServletSessionChecks.setCookieNames(response))
                    .as(other.getClass().getSimpleName())
                    .isEmpty();
            assertThat(request.getSession(false)).isNull();
            assertThat(warnings(output) - before)
                    .as("one fixed WARN line for " + other.getClass().getSimpleName())
                    .isEqualTo(1);
        }
        assertThat(sessionRows()).isEqualTo(rowsBefore);
        assertThat(output.getAll())
                .doesNotContain(HAEM_CHEM_HEAD)
                .doesNotContain(principal.userId().toString());
    }

    @Test
    void containsContextIsTrueOnlyForAnAdmittedSession() {
        Browser browser = startFor(HAEM_CHEM_ENTRY);

        assertThat(repository.containsContext(requestWith(browser.cookie()))).isTrue();
        assertThat(repository.containsContext(new MockHttpServletRequest("GET", "/api/v1/me")))
                .as("no cookie")
                .isFalse();
        assertThat(repository.containsContext(requestWith("bm90LWEtc2Vzc2lvbi0wMg")))
                .as("unknown cookie")
                .isFalse();

        UUID user = userId(HAEM_CHEM_ENTRY);
        setEnabled(user, false);
        try {
            assertThat(repository.containsContext(requestWith(browser.cookie())))
                    .as("disabled user")
                    .isFalse();
        } finally {
            setEnabled(user, true);
        }
    }

    @Test
    void theDefaultLogoutPathIsNotHandled() throws Exception {
        Browser browser = startFor(HAEM_CHEM_HEAD);
        UUID sessionId = started.getLast();

        MvcResult result = mockMvc.perform(as(browser, post("/logout"))).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(404);
        assertThat(NoServletSessionChecks.setCookieNames(result.getResponse())).isEmpty();
        assertThat(jdbc.sql("SELECT ended_at IS NULL FROM user_session WHERE id = :id")
                        .param("id", sessionId)
                        .query(Boolean.class)
                        .single())
                .as("the session is still live")
                .isTrue();
        assertThat(mockMvc.perform(as(browser, get("/api/v1/me")))
                        .andReturn()
                        .getResponse()
                        .getStatus())
                .isEqualTo(200);
    }

    private Browser startFor(String username) {
        StartedSession session = sessions.start(userId(username), SessionMethod.LOCAL, null, clock.now());
        started.add(session.sessionId());
        return new Browser(session.token(), session.binding(), SessionTestSupport.TEST_CSRF_TOKEN);
    }

    private static MockHttpServletRequest requestWith(String cookie) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/me");
        request.setCookies(new Cookie(SessionCookies.SESSION, cookie));
        return request;
    }

    private void setEnabled(UUID user, boolean enabled) {
        jdbc.sql("UPDATE app_user SET enabled = :enabled WHERE id = :id")
                .param("enabled", enabled)
                .param("id", user)
                .update();
        identityLookup.evict(user);
    }

    private int sessionRows() {
        return jdbc.sql("SELECT count(*) FROM user_session")
                .query(Integer.class)
                .single();
    }

    private static int warnings(CapturedOutput output) {
        return output.getAll().split(AppSecurityContextRepository.UNSAVED_WARNING, -1).length - 1;
    }

    /** Some other authentication type (as an OIDC token will be until M3.16 adds its rows). */
    private static final class TestingOnlyAuthentication
            extends org.springframework.security.authentication.AbstractAuthenticationToken {

        private static final long serialVersionUID = 1L;

        TestingOnlyAuthentication() {
            super(List.of());
            setAuthenticated(true);
        }

        @Override
        public Object getCredentials() {
            return null;
        }

        @Override
        public Object getPrincipal() {
            return "synthetic-principal";
        }
    }
}
