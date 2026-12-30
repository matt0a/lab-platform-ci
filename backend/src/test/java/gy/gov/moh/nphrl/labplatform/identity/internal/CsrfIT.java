package gy.gov.moh.nphrl.labplatform.identity.internal;

import static gy.gov.moh.nphrl.labplatform.identity.internal.SessionTestSupport.as;
import static gy.gov.moh.nphrl.labplatform.identity.internal.SessionTestSupport.asWithCsrfHeader;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.SamplesAndResultsApiSupport;
import gy.gov.moh.nphrl.labplatform.identity.SessionEndReason;
import gy.gov.moh.nphrl.labplatform.identity.SessionMethod;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.StartedSession;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionTestSupport.Browser;
import gy.gov.moh.nphrl.labplatform.imports.corpus.SyntheticFiles;
import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.util.ClassUtils;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Protection against forged requests through real cookie and header exchanges (main-application plan section 5a (h),
 * Amendment 23 (c) and (d); Erratum 7 to section 5a, X148). Step M3.12's half: a request that carries the session cookie
 * and is not a read needs the token of the CSRF cookie in its header, whatever its content type; no refusal, no
 * anonymous read and no sign-out sets a cookie; the legacy login needs none (C3). Step M3.12e: the bootstrap. Step
 * M3.12k: the local sign-in, the sign-out and the session activity endpoint need the token even without a session
 * cookie, and a successful sign-in renews it.
 *
 * <p>The common 403 has one fixed body for a missing permission and for a missing token alike, so {@link
 * #refusedByCsrf} also asks whether a handler was chosen: the CSRF filter refuses before the request reaches Spring MVC,
 * a permission is refused after. No assertion here prints a cookie, a token, a binding or a session id.
 *
 * <p>Planted faults: {@code .reviews/evidence/m3-u5c/M3.12-predictions.md}.
 */
class CsrfIT extends SamplesAndResultsApiSupport {

    /** A header value that is not the browser's token (synthetic, test only). */
    private static final String WRONG_TOKEN = "synthetic-wrong-csrf-token-test-only";

    /** A fixed synthetic id for every id in a path: no such record exists. */
    private static final String NO_SUCH_ID = "01900000-0000-7000-8000-00000000fa12";

    private static final String UPLOAD = "POST /api/v1/imports";
    private static final String LEGACY_LOGIN = "POST " + SecurityConfiguration.LOGIN_PATH;

    @Autowired
    private SessionService sessions;

    @Autowired
    private SessionClock clock;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;

    private final List<UUID> started = new ArrayList<>();

    /** The operation keys issued to {@code haemchem.entry} by this case, settled after it as the screens settle theirs. */
    private final List<String> keys = new ArrayList<>();

    @AfterEach
    void settleTheKeysAndEndTheSessionsOfThisCase() throws Exception {
        for (String key : keys) {
            settle(tokenFor(HAEM_CHEM_ENTRY), key);
        }
        keys.clear();
        started.forEach(session -> sessions.end(session, SessionEndReason.SIGNED_OUT, clock.now()));
        started.clear();
    }

    // ---- the bootstrap (step M3.12e) ----

    @Test
    void theBootstrapWithoutACsrfCookieSetsOneAndWritesNoRow() throws Exception {
        long sessionRows = sessionRows();
        RowCounts rows = counts();

        MvcResult result = mockMvc.perform(get(SecurityConfiguration.CSRF_PATH)).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(cookiesSet(result)).as("the CSRF cookie and no other").containsExactly(SessionCookies.CSRF);
        assertThat(json(result).propertyNames()).containsExactlyInAnyOrder("headerName", "token");
        assertThat(json(result).get("headerName").asString()).isEqualTo(SessionCookies.CSRF_HEADER);
        assertThat(tokenSet(result).equals(json(result).get("token").asString()))
                .as("the cookie and the body hold the same token")
                .isTrue();
        assertThat(sessionRows()).as("no session row").isEqualTo(sessionRows);
        assertThat(counts()).as("no audit row, nor any other").isEqualTo(rows);
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL))
                .as("no cache keeps the token")
                .contains("no-store");
    }

    @Test
    void theBootstrapWithACsrfCookieSetsNoneAndAnswersThatToken() throws Exception {
        MvcResult result = mockMvc.perform(get(SecurityConfiguration.CSRF_PATH)
                        .cookie(new Cookie(SessionCookies.CSRF, SessionTestSupport.TEST_CSRF_TOKEN)))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(cookiesSet(result)).isEmpty();
        assertThat(SessionTestSupport.TEST_CSRF_TOKEN.equals(
                        json(result).get("token").asString()))
                .as("the browser's own token")
                .isTrue();
    }

    @Test
    void theBootstrapsCookieHasExactlyThePinnedAttributesOnARequestThatIsNotSecure() throws Exception {
        MvcResult result = mockMvc.perform(get(SecurityConfiguration.CSRF_PATH).secure(false))
                .andReturn();

        assertThatTheCsrfCookieIsAsPinned(result);
    }

    /**
     * Public: with a live session cookie and a valid bearer token the bootstrap answers a token, is not refused as "both
     * credentials", admits neither and writes nothing.
     */
    @Test
    void theBootstrapWithASessionCookieAndABearerTokenAnswersATokenAndAdmitsNothing() throws Exception {
        Browser browser = startFor(HAEM_CHEM_ENTRY);
        String bearer = "Bearer " + tokenFor(HAEM_CHEM_ENTRY);
        RowCounts rows = counts();

        MvcResult both = mockMvc.perform(as(browser.withCsrf(null), get(SecurityConfiguration.CSRF_PATH))
                        .header(HttpHeaders.AUTHORIZATION, bearer))
                .andReturn();
        MvcResult cookieAlone = mockMvc.perform(as(browser.withCsrf(null), get(SecurityConfiguration.CSRF_PATH)))
                .andReturn();

        for (MvcResult result : List.of(both, cookieAlone)) {
            assertThat(result.getResponse().getStatus()).isEqualTo(200);
            assertThat(json(result).get("token").asString().isEmpty())
                    .as("no token answered")
                    .isFalse();
            assertThat(AppSecurityContextRepository.admittedSession(result.getRequest()) == null)
                    .as("no session admitted")
                    .isTrue();
        }
        assertThat(counts()).as("nothing written").isEqualTo(rows);
        assertThat(isLive(started.getLast())).as("the session is untouched").isTrue();
    }

    /** The third cookie as {@code CookieAttributesTest} pins it: its name and exactly these attributes. */
    private static void assertThatTheCsrfCookieIsAsPinned(MvcResult result) {
        String header = SessionTestSupport.setCookieHeader(result.getResponse(), SessionCookies.CSRF)
                .orElse("");
        assertThat(java.util.Arrays.stream(header.split(";")).skip(1).map(String::strip))
                .as("readable, Secure, Strict, at the root; no Domain, no Max-Age")
                .containsExactlyInAnyOrder("Path=/", "Secure", "SameSite=Strict");
    }

    /** The CSRF token an answer sets ("" when it sets none); compared, never printed. */
    private static String tokenSet(MvcResult result) {
        return SessionTestSupport.setCookieValue(result.getResponse(), SessionCookies.CSRF)
                .orElse("");
    }

    private long sessionRows() {
        return jdbc.sql("SELECT count(*) FROM user_session").query(Long.class).single();
    }

    // ---- the sign-in endpoints, without a session cookie (step M3.12k) ----

    @Test
    void aLocalSignInWithoutATokenIsRefusedAndWithOneItSucceedsAndAnswersANewToken() throws Exception {
        long sessionRows = sessionRows();

        MvcResult without = signIn(null, null, HAEM_CHEM_ENTRY, SEED_PASSWORD);
        long afterTheRefusal = sessionRows();
        MvcResult with = signIn(SessionTestSupport.TEST_CSRF_TOKEN, null, HAEM_CHEM_ENTRY, SEED_PASSWORD);

        assertThat(refusedByCsrf(without)).as("refused by the CSRF filter").isTrue();
        assertThat(cookiesSet(without)).isEmpty();
        assertThat(afterTheRefusal).as("no session started").isEqualTo(sessionRows);
        assertThat(with.getResponse().getStatus()).isEqualTo(200);
        assertThat(cookiesSet(with)).containsExactlyInAnyOrder(SessionCookies.SESSION, SessionCookies.CSRF);
        assertThat(tokenSet(with).isEmpty()).as("no new token answered").isFalse();
        assertThat(tokenSet(with).equals(SessionTestSupport.TEST_CSRF_TOKEN))
                .as("the new token is the old one")
                .isFalse();
        assertThatTheCsrfCookieIsAsPinned(with);
    }

    /**
     * As a browser goes through it, from its first request: the bootstrap; the sign-in with the cookie exactly as it was
     * set and the body's token under the body's header name; a write with the token held before the sign-in (refused) and
     * with the renewed one; the sign-out; the next person's sign-in with the token the browser still holds; and a second
     * sign-in over that one.
     */
    @Test
    void aFreshBrowserBootstrapsSignsInWritesSignsOutAndTheNextPersonSignsIn() throws Exception {
        MvcResult bootstrap =
                mockMvc.perform(get(SecurityConfiguration.CSRF_PATH)).andReturn();
        String header = json(bootstrap).get("headerName").asString();
        String first = json(bootstrap).get("token").asString();

        MvcResult signIn = mockMvc.perform(credentials(HAEM_CHEM_ENTRY, SEED_PASSWORD)
                        .cookie(cookieAsSet(bootstrap))
                        .header(header, first))
                .andReturn();
        assertThat(signIn.getResponse().getStatus())
                .as("the sign-in with the bootstrap's cookie and token")
                .isEqualTo(200);
        Browser browser = SessionTestSupport.browserAfter(signIn, jsonMapper, first);

        MvcResult old =
                mockMvc.perform(asWithCsrfHeader(browser, first, aWrite())).andReturn();
        MvcResult renewed = mockMvc.perform(as(browser, registration(MediaType.APPLICATION_JSON_VALUE)))
                .andReturn();
        MvcResult signOut = mockMvc.perform(as(browser, post(SecurityConfiguration.LOGOUT_PATH)))
                .andReturn();
        MvcResult next = signIn(browser.csrf(), browser.cookie(), SEROLOGY_ENTRY, SEED_PASSWORD);

        assertThat(refusedByCsrf(old)).as("the token held before the sign-in").isTrue();
        assertThat(renewed.getResponse().getStatus()).as("the renewed token").isEqualTo(201);
        assertThat(signOut.getResponse().getStatus()).isEqualTo(200);
        assertThat(cookiesSet(signOut)).as("the sign-out renews nothing").isEmpty();
        assertThat(next.getResponse().getStatus())
                .as("the next sign-in, with the token the browser still holds")
                .isEqualTo(200);
        assertThat(tokenSet(next).isEmpty() || tokenSet(next).equals(browser.csrf()))
                .as("the next sign-in answers no new token")
                .isFalse();

        Browser second = SessionTestSupport.browserAfter(next, jsonMapper, browser.csrf());
        assertThat(signIn(second.csrf(), second.cookie(), SEROLOGY_ENTRY, SEED_PASSWORD)
                        .getResponse()
                        .getStatus())
                .as("a second sign-in")
                .isEqualTo(200);
    }

    @Test
    void aRefusedLocalSignInChangesNoCsrfCookie() throws Exception {
        UUID user = userId(SEROLOGY_ENTRY);

        MvcResult wrongPassword =
                signIn(SessionTestSupport.TEST_CSRF_TOKEN, null, SEROLOGY_ENTRY, "synthetic-wrong-password-test-only");
        MvcResult disabled;
        setEnabled(user, false);
        try {
            disabled = signIn(SessionTestSupport.TEST_CSRF_TOKEN, null, SEROLOGY_ENTRY, SEED_PASSWORD);
        } finally {
            setEnabled(user, true);
        }

        for (MvcResult refused : List.of(wrongPassword, disabled)) {
            assertThat(refused.getResponse().getStatus())
                    .as("the sign-in's own refusal")
                    .isEqualTo(401);
            assertThat(cookiesSet(refused)).isEmpty();
        }
    }

    /**
     * Errata G1: without a session cookie, the sign-out and the session activity endpoint (step M3.13 builds it) answer
     * 403 without the token and the entry point's 401 with it.
     */
    @ParameterizedTest
    @ValueSource(strings = {SecurityConfiguration.LOGOUT_PATH, SecurityConfiguration.SESSION_ACTIVITY_PATH})
    void aCookielessSignOutOrActivityNeedsTheTokenAndWithItGets401(String path) throws Exception {
        MvcResult without = mockMvc.perform(post(path)).andReturn();
        MvcResult with = mockMvc.perform(SessionTestSupport.withCsrf(SessionTestSupport.TEST_CSRF_TOKEN, post(path)))
                .andReturn();

        assertThat(refusedByCsrf(without)).as("refused by the CSRF filter").isTrue();
        assertThat(cookiesSet(without)).isEmpty();
        assertThat(with.getResponse().getStatus()).isEqualTo(401);
        assertThat(cookiesSet(with)).isEmpty();
    }

    /**
     * As built, and not as G1's sentence has it (accepted by the main session, 28 Dec 2026, for the next erratum): Spring's
     * bearer token support exempts from the CSRF check a request whose bearer token its resolver returns, so a sign-out
     * with a bearer token alone and no CSRF token gets 401 {@code session-ended}, not 403. It carries no cookie another
     * site could make a browser send, and it has no session to end.
     */
    @Test
    void aSignOutWithABearerTokenAloneIsNotAskedForTheTokenAndEndsNothing() throws Exception {
        startFor(HAEM_CHEM_ENTRY);
        String bearer = "Bearer " + tokenFor(HAEM_CHEM_ENTRY);

        MvcResult result = mockMvc.perform(
                        post(SecurityConfiguration.LOGOUT_PATH).header(HttpHeaders.AUTHORIZATION, bearer))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        assertThat(result.getResponse().getContentAsString()).isEqualTo(SessionProblems.SESSION_ENDED_BODY);
        assertThat(cookiesSet(result)).isEmpty();
        assertThat(isLive(started.getLast()))
                .as("the user's session, whose cookie was not sent, is still live")
                .isTrue();
    }

    /** X123's must-hold: the token does not open the sign-in to a body a form can send. */
    @ParameterizedTest
    @ValueSource(strings = {"text/plain", "application/x-www-form-urlencoded"})
    void aSignInWithAValidTokenThatIsNotJsonIsRefused415AndStartsNoSession(String contentType) throws Exception {
        long sessionRows = sessionRows();

        MvcResult result = mockMvc.perform(SessionTestSupport.withCsrf(
                        SessionTestSupport.TEST_CSRF_TOKEN,
                        credentials(HAEM_CHEM_ENTRY, SEED_PASSWORD).contentType(contentType)))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(415);
        assertThat(cookiesSet(result)).isEmpty();
        assertThat(sessionRows()).as("no session started").isEqualTo(sessionRows);
    }

    /** A sign-in's credentials as JSON. */
    private MockHttpServletRequestBuilder credentials(String username, String password) {
        return post(SecurityConfiguration.LOCAL_SIGN_IN_PATH)
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(Map.of("username", username, "password", password)));
    }

    private MvcResult signIn(String csrf, String previousCookie, String username, String password) throws Exception {
        return SessionTestSupport.signIn(mockMvc, username, password, csrf, previousCookie);
    }

    /** The CSRF cookie an answer set, under the name it was set with, as a browser sends it back. */
    private static Cookie cookieAsSet(MvcResult result) {
        String header = result.getResponse().getHeader(HttpHeaders.SET_COOKIE);
        String pair = header.substring(0, header.indexOf(';'));
        return new Cookie(pair.substring(0, pair.indexOf('=')), pair.substring(pair.indexOf('=') + 1));
    }

    private void setEnabled(UUID user, boolean enabled) {
        jdbc.sql("UPDATE app_user SET enabled = :enabled WHERE id = :id")
                .param("enabled", enabled)
                .param("id", user)
                .update();
        identityLookup.evict(user);
    }

    // ---- what sets no cookie ----

    @Test
    void anAnonymousGetOfAPublicAndOfAProtectedPathSetsNoCookieAtAll() throws Exception {
        MvcResult open = mockMvc.perform(get(SecurityConfiguration.MODE_PATH)).andReturn();
        MvcResult closed = mockMvc.perform(get("/api/v1/me")).andReturn();

        assertThat(open.getResponse().getStatus()).isEqualTo(200);
        assertThat(closed.getResponse().getStatus()).isEqualTo(401);
        assertThat(cookiesSet(open)).as("a public path").isEmpty();
        assertThat(cookiesSet(closed)).as("a protected path").isEmpty();
    }

    @Test
    void aRefusedWriteSetsNoCookieWhateverItLacks() throws Exception {
        Browser browser = startFor(HAEM_CHEM_ENTRY);

        MvcResult noSession = mockMvc.perform(aWrite()).andReturn();
        MvcResult noCsrfCookie =
                mockMvc.perform(as(browser.withCsrf(null), aWrite())).andReturn();
        MvcResult noCsrfCookieButAHeader = mockMvc.perform(
                        asWithCsrfHeader(browser.withCsrf(null), WRONG_TOKEN, aWrite()))
                .andReturn();
        MvcResult wrongToken = mockMvc.perform(asWithCsrfHeader(browser, WRONG_TOKEN, aWrite()))
                .andReturn();
        MvcResult noHeader =
                mockMvc.perform(asWithCsrfHeader(browser, null, aWrite())).andReturn();

        assertThat(noSession.getResponse().getStatus())
                .as("no session cookie: the entry point's 401")
                .isEqualTo(401);
        assertThat(refusedByCsrf(noCsrfCookie)).as("no CSRF cookie").isTrue();
        assertThat(refusedByCsrf(noCsrfCookieButAHeader))
                .as("no CSRF cookie, a header")
                .isTrue();
        assertThat(refusedByCsrf(wrongToken)).as("a wrong token").isTrue();
        assertThat(refusedByCsrf(noHeader)).as("a missing header").isTrue();
        for (MvcResult refused : List.of(noSession, noCsrfCookie, noCsrfCookieButAHeader, wrongToken, noHeader)) {
            assertThat(cookiesSet(refused)).as("no cookie set by a refusal").isEmpty();
        }
    }

    // ---- what needs the token, and with it is served ----

    @Test
    void aWriteWithItsTokenSucceeds() throws Exception {
        Browser browser = startFor(HAEM_CHEM_ENTRY);
        long samples = samples();

        MvcResult written = mockMvc.perform(as(browser, registration(MediaType.APPLICATION_JSON_VALUE)))
                .andReturn();

        assertThat(written.getResponse().getStatus()).isEqualTo(201);
        assertThat(samples()).isEqualTo(samples + 1);
        assertThat(cookiesSet(written)).as("a write renews nothing").isEmpty();
    }

    /**
     * X123's must-hold: the rule reads no content type. A form of another origin can send a JSON body as
     * {@code text/plain} with no preflight, and the registration accepts it (the control, with the token).
     */
    @Test
    void aJsonBodySentAsTextPlainWithoutATokenIsRefusedAndWritesNoRow() throws Exception {
        Browser browser = startFor(HAEM_CHEM_ENTRY);
        long samples = samples();
        // One key and one body for both requests: a user holds one open key at a time, and the refused request, never
        // having reached the registration, leaves its key as it was issued.
        String key = issueTheKey();
        String body = jsonMapper.writeValueAsString(sampleBody("haem-chem"));

        MvcResult without = mockMvc.perform(
                        asWithCsrfHeader(browser, null, registration(MediaType.TEXT_PLAIN_VALUE, key, body)))
                .andReturn();
        long afterTheRefusal = samples();
        String keyAfterTheRefusal = operationStatus(key);
        MvcResult with = mockMvc.perform(as(browser, registration(MediaType.TEXT_PLAIN_VALUE, key, body)))
                .andReturn();

        assertThat(without.getResponse().getStatus()).isEqualTo(403);
        assertThat(refusedByCsrf(without)).as("refused by the CSRF filter").isTrue();
        assertThat(afterTheRefusal).as("no row").isEqualTo(samples);
        assertThat(keyAfterTheRefusal).as("the key is untouched").isEqualTo("ISSUED");
        assertThat(with.getResponse().getStatus())
                .as("control: the same body with the token is accepted")
                .isEqualTo(201);
        assertThat(samples()).isEqualTo(samples + 1);
    }

    /** Register item 172: the file import's upload is a write like any other. */
    @Test
    void anUploadWithoutTheTokenIsRefusedAndRecordsNothingAndWithItIsAdmitted() throws Exception {
        Browser browser = startFor(HAEM_CHEM_ENTRY);
        long loads = loads();

        MvcResult without =
                mockMvc.perform(asWithCsrfHeader(browser, null, upload())).andReturn();
        long afterTheRefusal = loads();
        MvcResult with = mockMvc.perform(as(browser, upload())).andReturn();

        assertThat(without.getResponse().getStatus()).isEqualTo(403);
        assertThat(refusedByCsrf(without)).as("refused by the CSRF filter").isTrue();
        assertThat(afterTheRefusal).as("no load recorded").isEqualTo(loads);
        assertThat(with.getResponse().getStatus()).isEqualTo(201);
        assertThat(loads()).isEqualTo(loads + 1);
    }

    @Test
    void theSignOutNeedsItsTokenAndSetsNoCookie() throws Exception {
        Browser browser = startFor(SEROLOGY_ENTRY);
        UUID session = started.getLast();

        MvcResult without = mockMvc.perform(asWithCsrfHeader(browser, null, post(SecurityConfiguration.LOGOUT_PATH)))
                .andReturn();
        boolean liveAfterTheRefusal = isLive(session);
        MvcResult with = mockMvc.perform(as(browser, post(SecurityConfiguration.LOGOUT_PATH)))
                .andReturn();

        assertThat(refusedByCsrf(without)).as("refused by the CSRF filter").isTrue();
        assertThat(liveAfterTheRefusal).as("the session is still live").isTrue();
        assertThat(with.getResponse().getStatus()).isEqualTo(200);
        assertThat(isLive(session)).as("signed out").isFalse();
        assertThat(cookiesSet(with)).as("the sign-out's answer").isEmpty();
    }

    @Test
    void aTokenInAFormParameterIsNotAcceptedAndOneInTheHeaderIs() throws Exception {
        Browser browser = startFor(HAEM_CHEM_ENTRY);

        MvcResult asParameter = mockMvc.perform(asWithCsrfHeader(
                        browser,
                        null,
                        aWrite().contentType(MediaType.APPLICATION_FORM_URLENCODED)
                                .param("_csrf", browser.csrf())))
                .andReturn();
        MvcResult asHeader = mockMvc.perform(as(
                        browser,
                        aWrite().contentType(MediaType.APPLICATION_FORM_URLENCODED)
                                .param("_csrf", WRONG_TOKEN)))
                .andReturn();

        assertThat(refusedByCsrf(asParameter)).as("a form parameter").isTrue();
        assertThat(reachedAHandler(asHeader)).as("the header").isTrue();
    }

    // ---- what needs none ----

    @Test
    void aCookielessAnonymousPostToAProtectedPathGets401Not403() throws Exception {
        MvcResult result = mockMvc.perform(aWrite()).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        assertThat(result.getResponse().getContentAsString()).isEqualTo(ProblemDetailsAuthenticationEntryPoint.BODY);
    }

    /** Compatibility C3, with the session cookie a browser may still hold. */
    @Test
    void theLegacyLoginNeedsNoTokenEvenBesideASessionCookie() throws Exception {
        Browser browser = startFor(HAEM_CHEM_ENTRY);

        MvcResult login = mockMvc.perform(asWithCsrfHeader(
                        browser.withCsrf(null),
                        null,
                        post(SecurityConfiguration.LOGIN_PATH)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(jsonMapper.writeValueAsString(
                                        Map.of("username", SEROLOGY_ENTRY, "password", SEED_PASSWORD)))))
                .andReturn();

        assertThat(login.getResponse().getStatus()).isEqualTo(200);
        assertThat(cookiesSet(login)).isEmpty();
    }

    // ---- the order with the both-credentials refusal (Erratum 7 to section 5a, X136) ----

    @Test
    void aWriteWithBothCredentialsAndNoTokenGetsTheCsrf403AndWithItTheRefusedToken401() throws Exception {
        Browser browser = startFor(HAEM_CHEM_ENTRY);
        String bearer = "Bearer " + tokenFor(HAEM_CHEM_ENTRY);

        MvcResult without = mockMvc.perform(
                        asWithCsrfHeader(browser, null, aWrite()).header(HttpHeaders.AUTHORIZATION, bearer))
                .andReturn();
        MvcResult with = mockMvc.perform(as(browser, aWrite()).header(HttpHeaders.AUTHORIZATION, bearer))
                .andReturn();

        assertThat(refusedByCsrf(without)).as("no token: the CSRF filter first").isTrue();
        assertThat(with.getResponse().getStatus()).isEqualTo(401);
        assertThat(with.getResponse().getContentAsString()).isEqualTo(ProblemDetailsAuthenticationEntryPoint.BODY);
    }

    // ---- the sweep ----

    /**
     * Every write of the application's handler mapping (so {@code POST /api/v1/imports} too, register item 172, and
     * every write a later step adds), asked with a live session cookie: without the token's header the CSRF filter
     * refuses it, before any handler is chosen and with no cookie set; with the token it reaches its handler, whatever
     * that answers. The one exception is the legacy login (C3). Each request has a session of its own, since the sign-out
     * is one of the routes. Asked with neither cookie nor token, exactly the local sign-in and the sign-out are refused
     * by the CSRF filter (step M3.12k).
     */
    @Test
    void everyWriteOfTheRouteTableNeedsTheTokenWhenItCarriesTheSessionCookie() throws Exception {
        Map<String, MediaType> writes = writes();
        // A mapping that declares no HTTP method answers every one, writes included, and would be on no list below.
        assertThat(mappingsWithoutAMethod())
                .as("application mappings that declare no HTTP method")
                .isEmpty();
        List<String> refusedCookieless = new ArrayList<>();
        List<String> admittedWithout = new ArrayList<>();
        List<String> refusedWith = new ArrayList<>();
        for (Map.Entry<String, MediaType> write : writes.entrySet()) {
            if (refusedByCsrf(
                    mockMvc.perform(request(write.getKey(), write.getValue())).andReturn())) {
                refusedCookieless.add(write.getKey());
            }
            MvcResult without = mockMvc.perform(
                            asWithCsrfHeader(startFor(HAEM_CHEM_HEAD), null, request(write.getKey(), write.getValue())))
                    .andReturn();
            if (!refusedByCsrf(without) || !cookiesSet(without).isEmpty()) {
                admittedWithout.add(write.getKey());
            }
            MvcResult with = mockMvc.perform(as(startFor(HAEM_CHEM_HEAD), request(write.getKey(), write.getValue())))
                    .andReturn();
            if (!reachedAHandler(with)) {
                refusedWith.add(write.getKey() + " (" + with.getResponse().getStatus() + ")");
            }
        }

        assertThat(writes)
                .as("the walk is not empty, and the upload is in it")
                .containsKeys(
                        UPLOAD,
                        "POST /api/v1/samples",
                        "POST /api/v1/results",
                        "POST " + SecurityConfiguration.LOCAL_SIGN_IN_PATH,
                        "POST " + SecurityConfiguration.LOGOUT_PATH);
        assertThat(refusedCookieless)
                .as("writes that need the token even without a session cookie")
                .containsExactly(
                        "POST " + SecurityConfiguration.LOCAL_SIGN_IN_PATH,
                        "POST " + SecurityConfiguration.LOGOUT_PATH);
        assertThat(admittedWithout)
                .as("writes not refused without the token (only the legacy login may be)")
                .containsExactly(LEGACY_LOGIN);
        assertThat(refusedWith)
                .as("writes that do not reach their handler with the token")
                .isEmpty();
    }

    /** "METHOD pattern" of every route that is not a read, with the content type it consumes; test-only ones left out. */
    private Map<String, MediaType> writes() {
        Map<String, MediaType> writes = new TreeMap<>();
        handlerMapping.getHandlerMethods().forEach((info, handler) -> {
            Class<?> type = ClassUtils.getUserClass(handler.getBeanType());
            if (testOnly(type)) {
                return;
            }
            MediaType consumes = info.getConsumesCondition().getConsumableMediaTypes().stream()
                    .findFirst()
                    .orElse(MediaType.APPLICATION_JSON);
            info.getMethodsCondition().getMethods().stream()
                    .map(Enum::name)
                    .filter(method -> !Set.of("GET", "HEAD", "OPTIONS").contains(method))
                    .forEach(method ->
                            info.getPatternValues().forEach(pattern -> writes.put(method + " " + pattern, consumes)));
        });
        return writes;
    }

    /** The mappings that declare no HTTP method, but for Spring Boot's error controller and test-only ones. */
    private List<String> mappingsWithoutAMethod() {
        List<String> found = new ArrayList<>();
        handlerMapping.getHandlerMethods().forEach((info, handler) -> {
            Class<?> type = ClassUtils.getUserClass(handler.getBeanType());
            boolean springsErrorController =
                    org.springframework.boot.webmvc.error.ErrorController.class.isAssignableFrom(type)
                            && type.getName().startsWith("org.springframework.boot.");
            if (info.getMethodsCondition().getMethods().isEmpty() && !testOnly(type) && !springsErrorController) {
                found.add(info.getPatternValues() + " of " + type.getName());
            }
        });
        return found;
    }

    /** Whether a class was compiled from the test sources, so is never shipped. */
    private static boolean testOnly(Class<?> type) {
        java.security.CodeSource source = type.getProtectionDomain().getCodeSource();
        return source != null && source.getLocation().getPath().contains("/test-classes/");
    }

    private static MockHttpServletRequestBuilder request(String route, MediaType contentType) {
        String method = route.substring(0, route.indexOf(' '));
        String path = route.substring(route.indexOf(' ') + 1).replaceAll("\\{[^}]*}", NO_SUCH_ID);
        return MockMvcRequestBuilders.request(HttpMethod.valueOf(method), path)
                .contentType(contentType)
                .content("{}")
                .header(IDEMPOTENCY_KEY, UUID.randomUUID().toString());
    }

    // ---- helpers ----

    /** A write whose own validation refuses it (an empty registration), for the cases that only ask who refuses. */
    private static MockHttpServletRequestBuilder aWrite() {
        return post(SAMPLES).contentType(MediaType.APPLICATION_JSON).content("{}");
    }

    /** A complete sample registration with a key of its own, its JSON body sent as {@code contentType}. */
    private MockHttpServletRequestBuilder registration(String contentType) throws Exception {
        return registration(contentType, issueTheKey(), jsonMapper.writeValueAsString(sampleBody("haem-chem")));
    }

    private static MockHttpServletRequestBuilder registration(String contentType, String key, String body) {
        return post(SAMPLES)
                .header(IDEMPOTENCY_KEY, key)
                .contentType(contentType)
                .content(body);
    }

    /** A key for one sample registration by {@code haemchem.entry}, settled after the case. */
    private String issueTheKey() throws Exception {
        String key = issueKey(HAEM_CHEM_ENTRY, "sample", "haem-chem");
        keys.add(key);
        return key;
    }

    private static MockHttpServletRequestBuilder upload() {
        return post("/api/v1/imports")
                .param("department", "haem-chem")
                .param("test", "glucose")
                .contentType("text/csv")
                .content(SyntheticFiles.template("glucose").bytes());
    }

    /** The common 403 (status and body), given before Spring MVC chose a handler. */
    private static boolean refusedByCsrf(MvcResult result) throws Exception {
        return result.getResponse().getStatus() == 403
                && ProblemDetailsAccessDeniedHandler.BODY.equals(
                        result.getResponse().getContentAsString())
                && !reachedAHandler(result);
    }

    private static boolean reachedAHandler(MvcResult result) {
        return result.getHandler() != null;
    }

    /** The names of the cookies an answer sets, never their values. */
    private static List<String> cookiesSet(MvcResult result) {
        return NoServletSessionChecks.setCookieNames(result.getResponse());
    }

    private Browser startFor(String username) {
        StartedSession session = sessions.start(userId(username), SessionMethod.LOCAL, null, clock.now());
        started.add(session.sessionId());
        return new Browser(session.token(), session.binding(), SessionTestSupport.TEST_CSRF_TOKEN);
    }

    private boolean isLive(UUID session) {
        return jdbc.sql("SELECT ended_at IS NULL FROM user_session WHERE id = :id")
                .param("id", session)
                .query(Boolean.class)
                .single();
    }

    private long samples() {
        return jdbc.sql("SELECT count(*) FROM sample").query(Long.class).single();
    }

    private long loads() {
        return jdbc.sql("SELECT count(*) FROM import_batch").query(Long.class).single();
    }
}
