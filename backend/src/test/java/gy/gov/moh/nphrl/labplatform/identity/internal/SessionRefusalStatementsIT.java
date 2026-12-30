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
import gy.gov.moh.nphrl.labplatform.testsupport.StatementObserver;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.firewall.RequestRejectedException;

/**
 * Every refused session cookie costs the same single read (main-application plan, Errata 4 to section 5a, X70, duty 6
 * of unit M3-U4's privacy review; code review of unit M3-U4a, round 1, finding 2): an unknown token, an ended session
 * and a session whose user is not active each send exactly one statement, the session row read by its token's hash with
 * its user ({@code SessionService.admit}), and nothing more before the same 401 {@code session-ended}, so the paths do
 * not differ by a second query. <b>The one exception, named:</b> a live session found past a deadline is ended on that
 * path (its end and its {@code SIGNED_OUT} written, section 5a (c)), which shows only what the token's holder already
 * knows; the case also proves the counter sees a second statement when there is one.
 *
 * <p><b>The counting mechanism:</b> step M4.2c's {@link StatementObserver}, installed in this class's own context
 * ({@link StatementObserver.Install}): a JDK proxy over the application's {@code DataSource} that records each statement
 * the application's code executes, never a value. Counted: entries of kind {@code EXECUTE} (each execution of a prepared
 * statement) and of plain statements, between the request's start and its answer. The session-check pool is not that
 * data source and is not used on these paths (no write is made).
 */
@Import(StatementObserver.Install.class)
class SessionRefusalStatementsIT extends DepartmentIsolationIT {

    @Autowired
    private StatementObserver statements;

    @Autowired
    private SessionService sessions;

    @Autowired
    private SessionClock clock;

    @Autowired
    private AppSecurityContextRepository repository;

    private final List<UUID> started = new ArrayList<>();

    @AfterEach
    void endSessionsStartedHere() {
        for (UUID sessionId : started) {
            sessions.end(sessionId, SessionEndReason.SIGNED_OUT, clock.now());
        }
        started.clear();
    }

    @Test
    void anUnknownTokenAnEndedSessionAndAnInactiveUserEachCostOneRead() throws Exception {
        Browser unknown = new Browser(SessionTokens.newValue(), null, SessionTestSupport.TEST_CSRF_TOKEN);
        Browser ended = startFor(HAEM_CHEM_ENTRY);
        sessions.end(started.getLast(), SessionEndReason.SIGNED_OUT, clock.now());
        Browser inactive = startFor(SEROLOGY_ENTRY);

        List<String> unknownReads = refused(unknown);
        List<String> endedReads = refused(ended);
        UUID user = userId(SEROLOGY_ENTRY);
        setEnabled(user, false);
        List<String> inactiveReads;
        try {
            inactiveReads = refused(inactive);
        } finally {
            setEnabled(user, true);
        }

        assertThat(unknownReads).as("an unknown token").hasSize(1);
        assertThat(unknownReads.getFirst())
                .as("the session row by its token's hash")
                .contains("user_session");
        assertThat(endedReads).as("an ended session: the same read").isEqualTo(unknownReads);
        assertThat(inactiveReads).as("a user not active: the same read").isEqualTo(unknownReads);
    }

    /** The named exception, and the counter's positive control: a session past its deadline is ended on the path. */
    @Test
    void aSessionFoundPastItsDeadlineIsEndedOnThePathTheOneNamedException() throws Exception {
        StartedSession old = sessions.start(
                userId(HAEM_CHEM_ENTRY), SessionMethod.LOCAL, null, clock.now().minus(Duration.ofHours(9)));
        started.add(old.sessionId());
        Browser expired = new Browser(old.token(), old.binding(), SessionTestSupport.TEST_CSRF_TOKEN);

        List<String> expiredStatements = refused(expired);

        assertThat(expiredStatements)
                .as("the read, then the end in its own transaction")
                .hasSizeGreaterThan(1);
        assertThat(expiredStatements.getFirst()).contains("user_session");
    }

    /**
     * A session cookie and a bearer token together (the main session's decision of 26 Dec 2026): refused before the
     * session is read, so the request sends no statement at all (no admission, no user lookup); the control: the same
     * cookie alone sends the admission read.
     */
    @Test
    void aCookieAndABearerTokenTogetherAreRefusedBeforeAnyRead() throws Exception {
        Browser live = startFor(HAEM_CHEM_ENTRY);
        String token = tokenFor(SEROLOGY_ENTRY);

        statements.clear();
        MockHttpServletResponse both = mockMvc.perform(
                        as(live, get("/api/v1/me")).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andReturn()
                .getResponse();
        List<StatementObserver.Entry> sentWithBoth = statements.entries();
        statements.clear();
        MockHttpServletResponse alone =
                mockMvc.perform(as(live, get("/api/v1/me"))).andReturn().getResponse();
        List<StatementObserver.Entry> sentAlone = statements.entries();

        assertThat(both.getStatus()).isEqualTo(401);
        assertThat(sentWithBoth).as("nothing read, nothing written").isEmpty();
        assertThat(alone.getStatus()).isEqualTo(200);
        assertThat(sentAlone)
                .as("control: the cookie alone is read")
                .anyMatch(entry -> entry.sql() != null && entry.sql().contains("user_session"));
    }

    /**
     * Erratum 7 to section 5a, X148 (step M3.12d): the session path's own ERROR dispatch, at the repository. A request
     * admitted on its session cookie keeps its session's authentication on the ERROR dispatch of the same request, so a
     * failing session request renders its error (500) and is not answered 401: Spring Security's context holder filter
     * asks the repository again on the ERROR dispatch, and the repository finds the admission already loaded on the
     * request (its request attribute, set on the REQUEST dispatch) and does not admit again, so the ERROR dispatch sends
     * no second read of {@code user_session}. The control: the REQUEST dispatch's load does read it. The real dispatch
     * through Tomcat is the session case of {@code ServletContainerLoggingIT$TheRealApplication}, beside case 12.
     */
    @Test
    void theErrorDispatchOfASessionRequestKeepsItsSessionWithNoSecondRead() {
        Browser live = startFor(HAEM_CHEM_ENTRY);
        UUID sessionId = started.getLast();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/me");
        request.setCookies(new Cookie(SessionCookies.SESSION, live.cookie()));

        statements.clear();
        Authentication onRequest = repository.loadDeferredContext(request).get().getAuthentication();
        List<StatementObserver.Entry> requestReads = sessionReads();
        request.setDispatcherType(DispatcherType.ERROR);
        request.setRequestURI("/error");
        statements.clear();
        Authentication onError = repository.loadDeferredContext(request).get().getAuthentication();
        List<StatementObserver.Entry> errorReads = sessionReads();

        // Compared without printing (Erratum 7 to section 5a, X148: no session id in an assertion message).
        assertThat(onRequest instanceof AppSessionAuthentication session
                        && session.getPrincipal().sessionId().equals(sessionId))
                .as("the REQUEST dispatch is admitted on the cookie, as its own session")
                .isTrue();
        assertThat(requestReads.size())
                .as("control: the REQUEST dispatch reads the session row")
                .isPositive();
        assertThat(onError instanceof AppSessionAuthentication session
                        && session.getPrincipal().equals(((AppSessionAuthentication) onRequest).getPrincipal()))
                .as("the ERROR dispatch keeps the session's authentication, the same principal")
                .isTrue();
        assertThat(errorReads.size()).as("no second read of user_session").isZero();
    }

    /**
     * Reviews of unit M3-U5, round 1, point 1: a request that carries both credentials is not admitted at the repository
     * either, on a REQUEST and on an ERROR dispatch (where the bearer token resolver, which refuses it, does not run);
     * nor is one whose {@code Authorization} header cannot be read. The cookie is of a session past its idle deadline,
     * which an admission would end: no statement at all is sent, and the row stays as it was. The control: the same
     * cookie alone, on a REQUEST dispatch, is read and ended. (On an ERROR dispatch no cookie is loaded for the first
     * time at all: the next case.)
     */
    @Test
    void aRequestWithBothCredentialsIsNeverAdmittedOnAnyDispatch() {
        StartedSession old = sessions.start(
                userId(HAEM_CHEM_ENTRY), SessionMethod.LOCAL, null, clock.now().minus(Duration.ofHours(1)));
        started.add(old.sessionId());
        MockHttpServletRequest onRequest = withCookie(old, DispatcherType.REQUEST);
        onRequest.addHeader(HttpHeaders.AUTHORIZATION, "Bearer synthetic-test-only");
        MockHttpServletRequest onError = withCookie(old, DispatcherType.ERROR);
        onError.addHeader(HttpHeaders.AUTHORIZATION, "Bearer synthetic-test-only");
        MockHttpServletRequest unreadable = new MockHttpServletRequest("GET", "/api/v1/me") {
            @Override
            public String getHeader(String name) {
                throw new RequestRejectedException("synthetic, test only");
            }
        };
        unreadable.setCookies(new Cookie(SessionCookies.SESSION, old.token()));

        List<Integer> sent = new ArrayList<>();
        List<Boolean> anonymous = new ArrayList<>();
        for (MockHttpServletRequest request : List.of(onRequest, onError, unreadable)) {
            statements.clear();
            anonymous.add(repository.loadDeferredContext(request).get().getAuthentication() == null);
            sent.add(statements.entries().size());
        }
        String endedAfterThem = endReason(old.sessionId());
        statements.clear();
        repository.loadDeferredContext(withCookie(old, DispatcherType.REQUEST)).get();
        int readByTheCookieAlone = sessionReads().size();

        assertThat(sent)
                .as("statements sent for both credentials on REQUEST, on ERROR, and for an unreadable header")
                .containsExactly(0, 0, 0);
        assertThat(anonymous).as("each gives an empty context").containsExactly(true, true, true);
        assertThat(endedAfterThem).as("the session is not ended").isNull();
        assertThat(readByTheCookieAlone)
                .as("control: the cookie alone is read on a REQUEST dispatch")
                .isPositive();
        assertThat(endReason(old.sessionId()))
                .as("control: and its session, past its deadline, is ended")
                .isEqualTo("IDLE");
    }

    /**
     * Codex's review of unit M3-U5c, round 2, finding 1: a session cookie is never loaded for the first time on another
     * dispatch than the REQUEST one, where alone the CSRF filter is sure to have run. With the cookie of a session past
     * its idle deadline, which an admission would end: no statement, an empty context, the row unchanged. The control:
     * the same cookie on a REQUEST dispatch is read and its session ended. That an admission already made is kept on the
     * ERROR dispatch is {@link #theErrorDispatchOfASessionRequestKeepsItsSessionWithNoSecondRead}'s; the real dispatch
     * through Tomcat, {@code ServletContainerLoggingIT}'s.
     */
    @ParameterizedTest
    @EnumSource(value = DispatcherType.class, mode = EnumSource.Mode.EXCLUDE, names = "REQUEST")
    void aCookieIsNeverLoadedForTheFirstTimeOnAnotherDispatchThanTheRequestsOwn(DispatcherType dispatch) {
        StartedSession old = sessions.start(
                userId(HAEM_CHEM_ENTRY), SessionMethod.LOCAL, null, clock.now().minus(Duration.ofHours(1)));
        started.add(old.sessionId());
        java.util.Map<String, Object> before = lifetimeOf(old.sessionId());

        statements.clear();
        MockHttpServletRequest first = withCookie(old, dispatch);
        boolean anonymous = repository.loadDeferredContext(first).get().getAuthentication() == null;
        boolean contained = repository.containsContext(first);
        int sent = statements.entries().size();
        java.util.Map<String, Object> after = lifetimeOf(old.sessionId());
        statements.clear();
        repository.loadDeferredContext(withCookie(old, DispatcherType.REQUEST)).get();
        int readOnRequest = sessionReads().size();

        assertThat(sent).as("statements sent").isZero();
        assertThat(anonymous).as("an empty context").isTrue();
        assertThat(contained).as("containsContext").isFalse();
        assertThat(after).as("the session row unchanged").isEqualTo(before);
        assertThat(readOnRequest).as("control: read on a REQUEST dispatch").isPositive();
        assertThat(endReason(old.sessionId()))
                .as("control: and ended, so it was past its deadline")
                .isEqualTo("IDLE");
    }

    private static MockHttpServletRequest withCookie(StartedSession session, DispatcherType dispatch) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/me");
        request.setCookies(new Cookie(SessionCookies.SESSION, session.token()));
        request.setDispatcherType(dispatch);
        return request;
    }

    /** Why the session ended, or null while it is live. */
    private String endReason(UUID sessionId) {
        return jdbc.sql("SELECT coalesce(end_reason, '') FROM user_session WHERE id = :id")
                .param("id", sessionId)
                .query(String.class)
                .optional()
                .filter(reason -> !reason.isEmpty())
                .orElse(null);
    }

    /**
     * Privacy and code confirms of unit M3-U5 (28 Dec 2026): Spring Security's own resource metadata address (its answer
     * is pinned in {@code SessionWiringIT}) is answered before any credential is read. Asked with the cookie of a session
     * past its idle deadline and a valid bearer token, and with that cookie alone, it sends no statement on
     * {@code user_session} and leaves the row unchanged and not ended. The control: the same cookie on a protected path
     * is read, and its session ended.
     */
    @Test
    void springsResourceMetadataAddressReadsNoCredential() throws Exception {
        StartedSession old = sessions.start(
                userId(HAEM_CHEM_ENTRY), SessionMethod.LOCAL, null, clock.now().minus(Duration.ofHours(1)));
        started.add(old.sessionId());
        Browser expired = new Browser(old.token(), old.binding(), SessionTestSupport.TEST_CSRF_TOKEN);
        String bearer = "Bearer " + tokenFor(HAEM_CHEM_ENTRY);
        String address = "/.well-known/oauth-protected-resource";
        java.util.Map<String, Object> before = lifetimeOf(old.sessionId());

        statements.clear();
        MockHttpServletResponse both = mockMvc.perform(
                        as(expired, get(address)).header(HttpHeaders.AUTHORIZATION, bearer))
                .andReturn()
                .getResponse();
        MockHttpServletResponse cookieAlone =
                mockMvc.perform(as(expired, get(address))).andReturn().getResponse();
        List<StatementObserver.Entry> reads = sessionReads();
        java.util.Map<String, Object> after = lifetimeOf(old.sessionId());
        statements.clear();
        MockHttpServletResponse control =
                mockMvc.perform(as(expired, get("/api/v1/me"))).andReturn().getResponse();
        List<StatementObserver.Entry> controlReads = sessionReads();
        String anonymous =
                mockMvc.perform(get(address)).andReturn().getResponse().getContentAsString();

        for (MockHttpServletResponse answer : List.of(both, cookieAlone)) {
            assertThat(answer.getStatus()).isEqualTo(200);
            assertThat(answer.getContentAsString())
                    .as("the answer an anonymous request gets, pinned in SessionWiringIT")
                    .isEqualTo(anonymous);
            assertThat(NoServletSessionChecks.setCookieNames(answer)).isEmpty();
        }
        assertThat(reads.size()).as("statements on user_session").isZero();
        assertThat(after).as("the session row unchanged").isEqualTo(before);
        assertThat(after.get("ended_at")).as("not ended").isNull();
        assertThat(control.getStatus()).as("control: a protected path").isEqualTo(401);
        assertThat(controlReads.size()).as("control: the cookie is read there").isPositive();
        assertThat(lifetimeOf(old.sessionId()).get("end_reason"))
                .as("control: it was past its idle deadline")
                .isEqualTo("IDLE");
    }

    /**
     * A write refused for its missing CSRF token reads no session (privacy review of unit M3-U5c, round 1, note 4): with
     * the cookie of a session past its idle deadline and no token, it gets the common 403, sends no statement on
     * {@code user_session} and leaves the row unchanged and not ended, so the refusal tells nothing about the session.
     * The control: the same write with its token passes the CSRF filter, is read, and its session ended.
     */
    @Test
    void aWriteRefusedForItsMissingCsrfTokenReadsNoSession() throws Exception {
        StartedSession old = sessions.start(
                userId(HAEM_CHEM_ENTRY), SessionMethod.LOCAL, null, clock.now().minus(Duration.ofHours(1)));
        started.add(old.sessionId());
        Browser expired = new Browser(old.token(), old.binding(), SessionTestSupport.TEST_CSRF_TOKEN);
        java.util.Map<String, Object> before = lifetimeOf(old.sessionId());

        statements.clear();
        MockHttpServletResponse refused = mockMvc.perform(
                        SessionTestSupport.asWithCsrfHeader(expired, null, post("/api/v1/samples")))
                .andReturn()
                .getResponse();
        List<StatementObserver.Entry> reads = sessionReads();
        java.util.Map<String, Object> after = lifetimeOf(old.sessionId());
        statements.clear();
        MockHttpServletResponse control = mockMvc.perform(as(expired, post("/api/v1/samples")))
                .andReturn()
                .getResponse();
        List<StatementObserver.Entry> controlReads = sessionReads();

        assertThat(refused.getStatus()).isEqualTo(403);
        assertThat(refused.getContentAsString()).isEqualTo(ProblemDetailsAccessDeniedHandler.BODY);
        assertThat(reads.size()).as("statements on user_session").isZero();
        assertThat(after).as("the session row unchanged").isEqualTo(before);
        assertThat(after.get("ended_at")).as("not ended").isNull();
        assertThat(control.getStatus()).as("control: with the token").isEqualTo(401);
        assertThat(controlReads.size()).as("control: the session is read then").isPositive();
        assertThat(lifetimeOf(old.sessionId()).get("end_reason"))
                .as("control: it was past its idle deadline")
                .isEqualTo("IDLE");
    }

    /** A session's activity, deadlines and end (no id, token hash or binding). */
    private java.util.Map<String, Object> lifetimeOf(UUID sessionId) {
        return jdbc.sql("""
                        SELECT last_activity_at, idle_deadline, absolute_deadline, ended_at, end_reason
                          FROM user_session WHERE id = :id
                        """).param("id", sessionId).query().singleRow();
    }

    /** The statements recorded since the last clear that name {@code user_session}. */
    private List<StatementObserver.Entry> sessionReads() {
        return statements.entries().stream()
                .filter(entry -> entry.sql() != null && entry.sql().contains("user_session"))
                .toList();
    }

    /** One request to a protected path with {@code browser}'s cookie: the 401, and the statements it sent. */
    private List<String> refused(Browser browser) throws Exception {
        statements.clear();
        MockHttpServletResponse answer =
                mockMvc.perform(as(browser, get("/api/v1/me"))).andReturn().getResponse();
        List<String> sent = statements.entries().stream()
                .filter(entry -> entry.kind() == StatementObserver.Kind.EXECUTE)
                .map(entry -> entry.sql() == null ? "" : entry.sql())
                .toList();
        assertThat(answer.getStatus()).isEqualTo(401);
        assertThat(answer.getContentAsString()).isEqualTo(SessionProblems.SESSION_ENDED_BODY);
        return sent;
    }

    private Browser startFor(String username) {
        StartedSession session = sessions.start(userId(username), SessionMethod.LOCAL, null, clock.now());
        started.add(session.sessionId());
        return new Browser(session.token(), session.binding(), SessionTestSupport.TEST_CSRF_TOKEN);
    }

    private void setEnabled(UUID user, boolean enabled) {
        jdbc.sql("UPDATE app_user SET enabled = :enabled WHERE id = :id")
                .param("enabled", enabled)
                .param("id", user)
                .update();
        identityLookup.evict(user);
    }
}
