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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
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
 * anonymous read and no sign-out sets a cookie; the legacy login needs none (C3).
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

    @AfterEach
    void endSessionsStartedHere() {
        started.forEach(session -> sessions.end(session, SessionEndReason.SIGNED_OUT, clock.now()));
        started.clear();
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

        MvcResult without = mockMvc.perform(asWithCsrfHeader(browser, null, registration(MediaType.TEXT_PLAIN_VALUE)))
                .andReturn();
        long afterTheRefusal = samples();
        MvcResult with = mockMvc.perform(as(browser, registration(MediaType.TEXT_PLAIN_VALUE)))
                .andReturn();

        assertThat(without.getResponse().getStatus()).isEqualTo(403);
        assertThat(refusedByCsrf(without)).as("refused by the CSRF filter").isTrue();
        assertThat(afterTheRefusal).as("no row").isEqualTo(samples);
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
     * is one of the routes.
     */
    @Test
    void everyWriteOfTheRouteTableNeedsTheTokenWhenItCarriesTheSessionCookie() throws Exception {
        Map<String, MediaType> writes = writes();
        List<String> admittedWithout = new ArrayList<>();
        List<String> refusedWith = new ArrayList<>();
        for (Map.Entry<String, MediaType> write : writes.entrySet()) {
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
            if (type.getProtectionDomain().getCodeSource() != null
                    && type.getProtectionDomain()
                            .getCodeSource()
                            .getLocation()
                            .getPath()
                            .contains("/test-classes/")) {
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
        return post(SAMPLES)
                .header(IDEMPOTENCY_KEY, issueKey(HAEM_CHEM_ENTRY, "sample", "haem-chem"))
                .contentType(contentType)
                .content(jsonMapper.writeValueAsString(sampleBody("haem-chem")));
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
