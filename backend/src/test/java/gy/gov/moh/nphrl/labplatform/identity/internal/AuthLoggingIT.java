package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.LoggingPins;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * No password, password hash or token is ever written to the log (plan step S1.5), during successful and failed
 * logins, rate limiting and authenticated or rejected requests. To make this meaningful, the application's and
 * Spring Security's / Spring MVC's loggers are raised to DEBUG for the duration of each test.
 *
 * <p><b>What the absences can still catch, since the level floor of unit M2-U2a.</b> The floor refuses every library
 * line below INFO, so Spring Security's and Spring MVC's DEBUG lines no longer reach the console, raised or not. The
 * absences still cover everything that does: the application's own lines at DEBUG and above (its loggers stay
 * raisable), every library line at INFO and above, and anything printed straight to the streams. And the capture
 * proves itself in every test: two application lines, at DEBUG and at INFO, written through the real console at the
 * end of the test's window, must both be in it ({@link #assertTheCaptureWorks}). A window may otherwise be empty: in a
 * context started by an earlier test class, a refused request writes no line at all (shared run 49609762483, where
 * {@code MeEndpointIT} ran first and {@code isNotEmpty()} failed).
 */
@ExtendWith(OutputCaptureExtension.class)
@Import(AuthLoggingIT.MdcCapture.class)
class AuthLoggingIT extends SeededUsersIntegrationTest {

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private MdcCapture mdc;

    @Autowired
    private MeterRegistry meterRegistry;

    private static final List<String> VERBOSE_LOGGERS =
            List.of("gy.gov.moh.nphrl.labplatform", "org.springframework.security", "org.springframework.web");

    /** BCrypt hash shape ($2a$10$...). */
    private static final String BCRYPT_PATTERN = "(?s).*\\$2[aby]\\$\\d\\d\\$.*";

    /** An application logger (raised to DEBUG with the others) for the capture's own proof. */
    private static final Logger PROBE = LoggerFactory.getLogger(AuthLoggingIT.class);

    static final String PROBE_DEBUG = "Auth logging capture probe at DEBUG";
    static final String PROBE_INFO = "Auth logging capture probe at INFO";

    private final LoggingSystem loggingSystem = LoggingSystem.get(getClass().getClassLoader());

    private LoggingPins.Raised raised;

    @BeforeEach
    void verboseLogging() {
        Map<String, LogLevel> debug = new LinkedHashMap<>();
        VERBOSE_LOGGERS.forEach(name -> debug.put(name, LogLevel.DEBUG));
        raised = LoggingPins.raise(loggingSystem, debug);
    }

    /** Restores the exact previous levels (never just "unset"), so no other test is affected. */
    @AfterEach
    void restoreLogging() {
        raised.close();
    }

    @Test
    void loginSuccessAndUseOfTheTokenLogNoSecrets(CapturedOutput output) throws Exception {
        String token = tokenFor("haemchem.head");
        assertThat(getMe(token).getResponse().getStatus()).isEqualTo(200);

        assertNoSecrets(output, token);
        // Spring MVC logs request and response objects at DEBUG: they must not show who signed in.
        assertAbsent(output.getAll(), "the username", "haemchem.head");
    }

    @Test
    void invalidLoginRequestsLogNoSubmittedValues(CapturedOutput output) throws Exception {
        String oversizedUsername = "SENTINEL-oversized-" + "u".repeat(120);
        String passwordInUsernameField = "SENTINEL-Pass-In-Username!";
        String malformedSecret = "SENTINEL-malformed-secret";
        String oversizedPassword = "SENTINEL-oversized-password-" + "p".repeat(1100);

        List<MvcResult> results = List.of(
                login(oversizedUsername, "x"),
                login("serology.entry", oversizedPassword),
                login(passwordInUsernameField, ""),
                postRaw("{\"username\":\"serology.entry\",\"password\": " + malformedSecret + "}"),
                postRaw("{\"username\":\"" + malformedSecret + "\",\"password\":"),
                postRaw(malformedSecret));
        // Also a regular (well-formed) failed attempt with a password typed into the username field.
        MvcResult typedIntoUsername = login(passwordInUsernameField, "some-password");

        results.forEach(result -> assertThat(result.getResponse().getStatus()).isEqualTo(400));
        assertThat(typedIntoUsername.getResponse().getStatus()).isEqualTo(401);
        assertAbsent(output.getAll(), "a submitted value", "SENTINEL");
        assertAbsent(output.getAll(), "the password typed as a username", passwordInUsernameField);
        assertAbsent(output.getAll(), "the password sent with it", "some-password");
        assertNoSecrets(output, null);
    }

    @Test
    void failedAndRateLimitedLoginsLogNoSecrets(CapturedOutput output) throws Exception {
        String wrongPassword = "SENTINEL-wrong-password-1";
        for (int attempt = 0; attempt < 6; attempt++) {
            assertThat(login("serology.head", wrongPassword).getResponse().getStatus())
                    .as("attempt %d is refused", attempt + 1)
                    .isIn(401, 429);
        }
        assertThat(login("probe.nobody", wrongPassword).getResponse().getStatus())
                .as("an unknown user is refused")
                .isIn(401, 429);

        assertAbsent(output.getAll(), "the wrong password", wrongPassword);
        assertNoSecrets(output, null);
        // The block itself is logged, without the username.
        assertThat(output.getAll().contains("Sign-in attempts temporarily blocked"))
                .as("the block is logged")
                .isTrue();
        assertAbsent(output.getAll(), "the blocked username", "serology.head");
    }

    @Test
    void rejectedTokensAreNotLogged(CapturedOutput output) throws Exception {
        String forged = TestTokens.sign(
                TestTokens.validClaims(userId("director")),
                com.nimbusds.jose.JWSAlgorithm.HS256,
                "fake-test-only-forged-signing-key-000000000000000000");
        MvcResult rejected = mockMvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + forged))
                .andReturn();

        assertThat(rejected.getResponse().getStatus())
                .as("the forged token is refused")
                .isEqualTo(401);
        assertNoSecrets(output, forged);
    }

    /**
     * Main-application plan M3.11b (unit M3-U4's privacy review, duty "keep secrets out of logs"): the local session
     * sign-in, the session read, an authenticated request, the sign-out and the replayed cookie, all with the loggers
     * raised, write neither the session cookie's value, nor the binding, nor the CSRF token, nor the username, nor the
     * password; nor does a refused, never-issued cookie value.
     */
    @Test
    void theSessionsCookieBindingAndCsrfTokenAreNeverLogged(CapturedOutput output) throws Exception {
        String csrf = "SENTINEL-csrf-token-test-only";
        MvcResult signIn = SessionTestSupport.signIn(mockMvc, "serology.entry", SEED_PASSWORD, csrf, null);
        assertThat(signIn.getResponse().getStatus()).isEqualTo(200);
        SessionTestSupport.Browser browser = SessionTestSupport.browserAfter(signIn, jsonMapper, csrf);
        String stranger = SessionTokens.newValue();

        List<MvcResult> uses = List.of(
                mockMvc.perform(SessionTestSupport.as(browser, get(SecurityConfiguration.SESSION_PATH)))
                        .andReturn(),
                mockMvc.perform(SessionTestSupport.as(browser, get("/api/v1/me")))
                        .andReturn(),
                mockMvc.perform(SessionTestSupport.as(browser, post(SecurityConfiguration.LOGOUT_PATH)))
                        .andReturn(),
                mockMvc.perform(SessionTestSupport.as(browser, get("/api/v1/me")))
                        .andReturn(),
                mockMvc.perform(SessionTestSupport.as(browser.withCookie(stranger), get("/api/v1/me")))
                        .andReturn());

        assertThat(uses).extracting(use -> use.getResponse().getStatus()).containsExactly(200, 200, 200, 401, 401);
        assertNoSecrets(output, null);
        assertAbsent(output.getAll(), "the session cookie's value", browser.cookie());
        assertAbsent(output.getAll(), "the binding", browser.binding());
        assertAbsent(output.getAll(), "the CSRF token", csrf);
        assertThat(browser.csrf().equals(csrf))
                .as("control: the sign-in did not renew the CSRF token")
                .isFalse();
        assertAbsent(output.getAll(), "the renewed CSRF token", browser.csrf());
        assertAbsent(output.getAll(), "the never-issued cookie value", stranger);
        assertAbsent(output.getAll(), "the username", "serology.entry");
    }

    /**
     * A refused CSRF value is in no line Spring writes about the refusal (Codex's review of unit M3-U5c, round 2, finding
     * 2), read at the logger of Spring's own filter at TRACE, with the library level floor lifted for the one request, as
     * the next case does; the control is Spring's line about the refusal. (The exception's text is
     * {@code AppCsrfTokenRequestHandlerTest}'s: Spring 7.1.4 does not write it here.)
     */
    @Test
    void aRefusedCsrfValueIsInNoLineOfSpringsFilter(CapturedOutput output) throws Exception {
        String held = "SENTINEL-csrf-held-test-only";
        String sent = "SENTINEL-csrf-sent-test-only";
        String springsFilter = "org.springframework.security.web.csrf.CsrfFilter";
        raised.also(springsFilter, LogLevel.TRACE);
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(springsFilter);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> atTheLogger =
                new ch.qos.logback.core.read.ListAppender<>();
        atTheLogger.start();
        logger.addAppender(atTheLogger);
        MvcResult refused;
        try {
            refused = LoggingPins.withTheFloorDetached(() -> {
                try {
                    return mockMvc.perform(SessionTestSupport.asWithCsrfHeader(
                                    new SessionTestSupport.Browser(SessionTokens.newValue(), null, held),
                                    sent,
                                    post("/api/v1/samples")))
                            .andReturn();
                } catch (Exception failure) {
                    throw new IllegalStateException("the write could not be sent", failure);
                }
            });
        } finally {
            logger.detachAppender(atTheLogger);
        }
        StringBuilder written = new StringBuilder();
        for (ch.qos.logback.classic.spi.ILoggingEvent event : atTheLogger.list) {
            written.append(event.getFormattedMessage()).append('\n');
            if (event.getThrowableProxy() != null) {
                written.append(event.getThrowableProxy().getMessage()).append('\n');
            }
        }

        assertThat(refused.getResponse().getStatus()).isEqualTo(403);
        assertThat(written.indexOf("Invalid CSRF token found for") >= 0)
                .as("control: Spring wrote its line about the refusal")
                .isTrue();
        assertAbsent(written.toString(), "the value sent, at Spring's logger,", sent);
        assertAbsent(written.toString(), "the value held, at Spring's logger,", held);
        assertAbsent(output.getAll(), "the value sent, on the console,", sent);
        assertAbsent(output.getAll(), "the value held, on the console,", held);
        assertTheCaptureWorks(output);
    }

    /**
     * The CSRF bootstrap's token is in no log line (code review of unit M3-U5c, round 1, suggestion 3). Spring MVC writes
     * the answered object at DEBUG, through its {@code toString()}. In the application that line cannot reach the console:
     * its logger is pinned at INFO, the library level floor refuses it, and the console's appender drops a library's DEBUG
     * line; an absence read on the console would hold without the mask. This case therefore lifts the pin and the floor
     * for its one request and reads the line at Spring's own logger, through an appender of its own; the control is the
     * masked object in that line. A planted fault, the mask removed, turns it red.
     */
    @Test
    void theBootstrapsTokenIsNotLoggedEvenWhereSpringWritesTheAnsweredObject(CapturedOutput output) throws Exception {
        String springsWriter = "org.springframework.web.servlet.mvc.method.annotation.HttpEntityMethodProcessor";
        raised.also(springsWriter, LogLevel.DEBUG);
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(springsWriter);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> atTheLogger =
                new ch.qos.logback.core.read.ListAppender<>();
        atTheLogger.start();
        logger.addAppender(atTheLogger);
        MvcResult bootstrap;
        try {
            bootstrap = LoggingPins.withTheFloorDetached(() -> {
                try {
                    return mockMvc.perform(get(SecurityConfiguration.CSRF_PATH)).andReturn();
                } catch (Exception failure) {
                    throw new IllegalStateException("the bootstrap could not be asked", failure);
                }
            });
        } finally {
            logger.detachAppender(atTheLogger);
        }
        String written = String.join(
                "\n",
                atTheLogger.list.stream()
                        .map(ch.qos.logback.classic.spi.ILoggingEvent::getFormattedMessage)
                        .toList());

        String token = SessionTestSupport.setCookieValue(bootstrap.getResponse(), SessionCookies.CSRF)
                .orElse("");
        assertThat(token.isEmpty()).as("no token was answered").isFalse();
        assertThat(written.contains("CsrfResponse[headerName=" + SessionCookies.CSRF_HEADER + ", token="))
                .as("control: Spring wrote the answered object")
                .isTrue();
        assertAbsent(written, "the bootstrap's token, at Spring's logger,", token);
        assertAbsent(output.getAll(), "the bootstrap's token, on the console,", token);
        assertTheCaptureWorks(output);
    }

    /**
     * X71's second bullet beyond the log (code review of unit M3-U4a, round 1, finding 3 (b)): the session cookie's
     * token, the binding and the CSRF token are in no problem detail (the two 401 bodies), no audit {@code diff} (the
     * {@code SIGNED_IN}, {@code SIGNED_OUT} and {@code SIGN_IN_REFUSED} rows of the scenario), no MDC value captured
     * during the requests, and no meter's name or tag. Each check has its positive control: the session read's own body
     * does carry the binding; the scenario's three audit rows are found; an MDC value an outer test filter puts is
     * captured by the inner one; the registry holds tagged meters. From the confirm round (privacy note 2) the secrets
     * also hold the session's id and a username that matches no account (a sign-in with it is in the scenario), and the
     * log is checked for both: their controls are the session id as the scenario's {@code SIGNED_IN} row's entity and
     * the unknown username's fixed refusal.
     */
    @Test
    void theSessionsSecretsAreInNoProblemDetailAuditDiffMdcOrMetric(CapturedOutput output) throws Exception {
        String csrf = "SENTINEL-csrf-token-two-test-only";
        Instant start = Instant.now().minusSeconds(1);
        mdc.captured.clear();
        MvcResult signIn = SessionTestSupport.signIn(mockMvc, "serology.entry", SEED_PASSWORD, csrf, null);
        SessionTestSupport.Browser browser = SessionTestSupport.browserAfter(signIn, jsonMapper, csrf);
        String stranger = SessionTokens.newValue();
        // The confirm round's privacy note 2: the session id and a username that matches no account join the secrets.
        String sessionId = jdbc.sql("SELECT id::text FROM user_session WHERE binding = :binding")
                .param("binding", browser.binding())
                .query(String.class)
                .single();
        String nobody = "synthetic.nobody.test.only";
        MvcResult unknownUsername =
                SessionTestSupport.signIn(mockMvc, nobody, "synthetic-wrong-password-test-only", csrf, null);

        MvcResult read = mockMvc.perform(SessionTestSupport.as(browser, get(SecurityConfiguration.SESSION_PATH)))
                .andReturn();
        mockMvc.perform(SessionTestSupport.as(browser, post(SecurityConfiguration.LOGOUT_PATH)))
                .andReturn();
        MvcResult replayed = mockMvc.perform(SessionTestSupport.as(browser, get("/api/v1/me")))
                .andReturn();
        MvcResult unknown = mockMvc.perform(SessionTestSupport.as(browser.withCookie(stranger), get("/api/v1/me")))
                .andReturn();
        MvcResult refused = SessionTestSupport.signIn(
                mockMvc, "haemchem.entry", "synthetic-wrong-password-test-only", csrf, browser.cookie());
        List<String> secrets =
                List.of(browser.cookie(), browser.binding(), csrf, browser.csrf(), stranger, sessionId, nobody);

        // The new secrets' controls: the session id is the scenario's SIGNED_IN row's entity (so it is a real value of
        // the scenario), and the unknown username's sign-in went through the sign-in path (its fixed refusal).
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM audit_event
                         WHERE action = 'SIGNED_IN' AND entity_id::text = :session
                        """)
                        .param("session", sessionId)
                        .query(Integer.class)
                        .single())
                .as("control: the session id is the SIGNED_IN row's entity")
                .isEqualTo(1);
        assertThat(unknownUsername.getResponse().getStatus()).isEqualTo(401);
        assertThat(jsonMapper
                        .readTree(unknownUsername.getResponse().getContentAsString())
                        .get("title")
                        .asString())
                .as("control: refused as a sign-in")
                .isEqualTo(LoginProblems.FAILED_TITLE);
        // Erratum 7 to section 5a, X145 (h): the capture proves itself before the absence below is read, so that the
        // absence cannot pass on an empty capture (a window may be empty in an already started context).
        assertTheCaptureWorks(output);
        assertAbsent(output.getAll(), "the session id", sessionId);
        assertAbsent(output.getAll(), "the unknown username", nobody);

        // Problem details: the two 401 bodies and the refused sign-ins'; the control: the session read carries the
        // binding.
        assertThat(read.getResponse().getContentAsString().contains(browser.binding()))
                .as("control: the session read carries the binding")
                .isTrue();
        for (MvcResult problem : List.of(replayed, unknown, refused, unknownUsername)) {
            assertThat(problem.getResponse().getStatus()).isEqualTo(401);
            String body = problem.getResponse().getContentAsString();
            assertNoneIn(body, "a problem detail", secrets);
        }
        assertThat(replayed.getResponse().getContentAsString()).isEqualTo(SessionProblems.SESSION_ENDED_BODY);

        // Audit diffs of the scenario's rows; the control: all three actions found.
        List<Map<String, Object>> rows = jdbc.sql("""
                        SELECT action, diff::text AS diff FROM audit_event
                         WHERE action IN ('SIGNED_IN', 'SIGNED_OUT', 'SIGN_IN_REFUSED')
                           AND actor_id IN (SELECT id FROM app_user WHERE username IN ('serology.entry', 'haemchem.entry'))
                           AND occurred_at >= :start
                        """)
                .param("start", java.time.OffsetDateTime.ofInstant(start, java.time.ZoneOffset.UTC))
                .query()
                .listOfRows();
        assertThat(rows)
                .extracting(row -> row.get("action"))
                .as("control: the scenario's rows")
                .contains("SIGNED_IN", "SIGNED_OUT", "SIGN_IN_REFUSED");
        for (Map<String, Object> row : rows) {
            String diff = String.valueOf(row.get("diff"));
            assertNoneIn(diff, "an audit diff", secrets);
        }

        // The MDC during the requests; the control: the outer filter's probe value was captured.
        assertThat(mdc.captured)
                .as("control: the inner filter saw the outer one's MDC value")
                .anyMatch(context -> MdcCapture.PROBE_VALUE.equals(context.get(MdcCapture.PROBE_KEY)));
        for (Map<String, String> context : mdc.captured) {
            for (String value : context.values()) {
                assertNoneIn(value, "an MDC value", secrets);
            }
            for (String key : context.keySet()) {
                assertNoneIn(key, "an MDC key", secrets);
            }
        }

        // Meters: names and tags; the control: tagged meters exist.
        List<Meter> meters = meterRegistry.getMeters();
        assertThat(meters)
                .as("control: tagged meters")
                .anyMatch(meter -> !meter.getId().getTags().isEmpty());
        for (Meter meter : meters) {
            String id = meter.getId().getName() + " " + meter.getId().getTags();
            assertNoneIn(id, "a meter's name or tag", secrets);
        }
    }

    private MvcResult postRaw(String body) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn();
    }

    /**
     * The capture works in this test's window: an application line at DEBUG and one at INFO, written now through the
     * real console, are both in the captured output. A request in an already started context may write nothing, so
     * "the output is not empty" proves nothing (see the class comment).
     */
    private static void assertTheCaptureWorks(CapturedOutput output) {
        PROBE.debug(PROBE_DEBUG);
        PROBE.info(PROBE_INFO);
        String all = output.getAll();
        assertThat(all.contains(PROBE_DEBUG))
                .as("an application line at DEBUG reached the captured console")
                .isTrue();
        assertThat(all.contains(PROBE_INFO))
                .as("an application line at INFO reached the captured console")
                .isTrue();
    }

    private void assertNoSecrets(CapturedOutput output, String token) {
        assertTheCaptureWorks(output);
        String all = output.getAll();
        assertAbsent(all, "the password", SEED_PASSWORD);
        assertAbsent(all, "the signing key", JWT_SECRET);
        assertThat(all.matches(BCRYPT_PATTERN))
                .as("a password hash's shape is in the text")
                .isFalse();
        users.findAll().forEach(user -> assertAbsent(all, "a stored password hash", user.getPasswordHash()));
        if (token != null) {
            assertAbsent(all, "the token", token);
            String[] parts = token.split("\\.");
            assertAbsent(all, "the token's claims", parts[1]);
            assertAbsent(all, "the token's signature", parts[2]);
        }
    }

    /**
     * {@code value} is not in {@code text}. Compared as a boolean, so a failure prints neither of them, only {@code what}
     * the value is (register item 189 (w): AssertJ's {@code doesNotContain} would print both).
     */
    private static void assertAbsent(String text, String what, String value) {
        assertThat(text.contains(value)).as("%s is in the text", what).isFalse();
    }

    /** None of {@code secrets} is in {@code text}; a failure names {@code where} only. */
    private static void assertNoneIn(String text, String where, List<String> secrets) {
        assertThat(secrets.stream().anyMatch(text::contains))
                .as("one of the scenario's secrets is in %s", where)
                .isFalse();
    }

    /**
     * Captures the MDC during each request (code review of unit M3-U4a, round 1, finding 3 (b)): an outer filter puts a
     * probe value (the capture's positive control), and the innermost filter, after the security chain, copies the MDC
     * before and after the handler runs. Only requests that pass the security chain reach the inner filter: a request
     * the chain refuses (a 401 from the entry point) is not captured here; the log capture of the class covers those.
     */
    @TestConfiguration(proxyBeanMethods = false)
    static class MdcCapture {

        static final String PROBE_KEY = "auth-logging-probe";
        static final String PROBE_VALUE = "visible-test-only";

        final List<Map<String, String>> captured = new CopyOnWriteArrayList<>();

        @Bean
        FilterRegistrationBean<OncePerRequestFilter> mdcProbeOuter() {
            FilterRegistrationBean<OncePerRequestFilter> registration =
                    new FilterRegistrationBean<>(new OncePerRequestFilter() {
                        @Override
                        protected void doFilterInternal(
                                HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                                throws ServletException, IOException {
                            MDC.put(PROBE_KEY, PROBE_VALUE);
                            try {
                                chain.doFilter(request, response);
                            } finally {
                                MDC.remove(PROBE_KEY);
                            }
                        }
                    });
            registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
            return registration;
        }

        @Bean
        FilterRegistrationBean<OncePerRequestFilter> mdcCaptureInner() {
            FilterRegistrationBean<OncePerRequestFilter> registration =
                    new FilterRegistrationBean<>(new OncePerRequestFilter() {
                        @Override
                        protected void doFilterInternal(
                                HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                                throws ServletException, IOException {
                            record();
                            try {
                                chain.doFilter(request, response);
                            } finally {
                                record();
                            }
                        }
                    });
            registration.setOrder(Ordered.LOWEST_PRECEDENCE);
            return registration;
        }

        private void record() {
            Map<String, String> context = MDC.getCopyOfContextMap();
            if (context != null) {
                captured.add(context);
            }
        }
    }
}
