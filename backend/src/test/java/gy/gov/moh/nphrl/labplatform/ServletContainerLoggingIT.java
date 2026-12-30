package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import ch.qos.logback.core.AppenderBase;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionTestSupport;
import gy.gov.moh.nphrl.labplatform.shared.ApiDocs;
import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerAssertions;
import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerBoundary;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers;
import gy.gov.moh.nphrl.labplatform.testsupport.StatementObserver;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Row (d) of the table of known lines through the REAL embedded Tomcat (plan M2.6c, Amendment 13, correction 4; the
 * early privacy read): a bare Spring Boot start (logging initialised as at production startup, no database, no
 * security) with Tomcat on a random port and two test-only endpoints, registered in this test's own configuration,
 * never in main sources. Real HTTP requests, so the exception passes {@code StandardWrapperValve} (MockMvc does not):
 *
 * <ul>
 *   <li>{@code /spring}: a test-only controller behind Spring's {@code DispatcherServlet} throws an exception holding
 *       the three synthetic values; nothing handles it, so {@code FrameworkServlet} wraps it as
 *       {@code "Request processing failed: " + ex} and Tomcat logs
 *       {@code Servlet.service() for servlet [dispatcherServlet] in context with path [] threw exception [Request
 *       processing failed: …] with root cause};
 *   <li>{@code /direct}: a test-only servlet throws a {@code ServletException} holding the values itself, with no
 *       Spring bracket: Tomcat's English wording alone must be enough.
 * </ul>
 *
 * Each line is cut ({@code threw exception [message withheld]}) and no value is in the captured window. The test JVM's
 * default language is made English for the start, as {@code LabPlatformApplication.main} does, and the default with
 * both of its categories is restored after;
 * Tomcat reads its message bundle when its classes are first used, so a JVM that loaded them earlier in another
 * language would word the direct line differently (the Spring line is cut at the bracket in any language). M2.6e's
 * case 12 (the response holds no value) can build on this class.
 */
@MarkerBoundary
@ExtendWith(OutputCaptureExtension.class)
class ServletContainerLoggingIT {

    // The values (patient code, accession number, free text) are the registry's SyntheticMarkers.SERVLET_VALUES
    // (Amendment 14, correction 2).

    private Locale saved;
    private Locale savedDisplay;
    private Locale savedFormat;

    /** Saves the default locale and both categories (correction 5, B3): {@code setDefault(Locale)} sets all three. */
    @BeforeEach
    void english() {
        saved = Locale.getDefault();
        savedDisplay = Locale.getDefault(Locale.Category.DISPLAY);
        savedFormat = Locale.getDefault(Locale.Category.FORMAT);
        LabPlatformApplication.useEnglishUnlessAlready();
    }

    @AfterEach
    void restore() {
        Locale.setDefault(saved);
        Locale.setDefault(Locale.Category.DISPLAY, savedDisplay);
        Locale.setDefault(Locale.Category.FORMAT, savedFormat);
    }

    @Test
    void anUnhandledExceptionIsLoggedByTomcatWithItsMessageCut(CapturedOutput output) throws Exception {
        try (ConfigurableApplicationContext context = start()) {
            int port = ((WebServerApplicationContext) context).getWebServer().getPort();
            try (HttpClient client = ServletReporterSeams.client()) {
                int start = output.getAll().length();

                HttpResponse<String> spring = get(client, port, "/spring");
                HttpResponse<String> direct = get(client, port, "/direct");

                assertThat(spring.statusCode()).isEqualTo(500);
                assertThat(direct.statusCode()).isEqualTo(500);
                String written = output.getAll().substring(start);
                List<String> lines = written.lines()
                        .filter(line -> line.contains("Servlet.service()"))
                        .toList();
                assertThat(lines)
                        .as("Tomcat's line for each request (not vacuous: the valve logged)")
                        .anySatisfy(line -> assertThat(line)
                                .contains("Servlet.service() for servlet [dispatcherServlet] in context with path []"
                                        + " threw exception [message withheld]"))
                        .anySatisfy(line -> assertThat(line)
                                .contains("Servlet.service() for servlet [throwingServlet] in context with path []"
                                        + " threw exception [message withheld]"));
                assertThat(written)
                        .as("the root cause's class name is there")
                        .contains(IllegalStateException.class.getName())
                        .contains(ServletException.class.getName());
                MarkerAssertions.lacks(written, SyntheticMarkers.SERVLET_VALUES);
            }
        }
    }

    private static HttpResponse<String> get(HttpClient client, int port, String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(ServletReporterSeams.REQUEST_TIMEOUT)
                .GET()
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    /** A bare servlet start: no configuration files, only this test's beans. */
    private static ConfigurableApplicationContext start() {
        SpringApplication application = new SpringApplication(WebOnly.class);
        application.setWebApplicationType(WebApplicationType.SERVLET);
        application.setRegisterShutdownHook(false);
        return application.run(
                "--spring.profiles.active=test", "--spring.config.name=" + ProfileFilesWithoutDotEnv.NO_CONFIG_FILES);
    }

    /** Tomcat on a random port, Spring MVC with one throwing controller, and one throwing servlet. Test-only. */
    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    static class WebOnly {

        @Bean
        TomcatServletWebServerFactory tomcat() {
            TomcatServletWebServerFactory factory = new TomcatServletWebServerFactory(0);
            factory.setAddress(java.net.InetAddress.getLoopbackAddress());
            return factory;
        }

        @Bean
        DispatcherServlet dispatcherServlet() {
            return new DispatcherServlet();
        }

        @Bean
        ServletRegistrationBean<DispatcherServlet> dispatcherServletRegistration(DispatcherServlet servlet) {
            ServletRegistrationBean<DispatcherServlet> registration = new ServletRegistrationBean<>(servlet, "/");
            registration.setName("dispatcherServlet");
            return registration;
        }

        @Bean
        ServletRegistrationBean<ThrowingServlet> throwingServletRegistration() {
            ServletRegistrationBean<ThrowingServlet> registration =
                    new ServletRegistrationBean<>(new ThrowingServlet(), "/direct");
            registration.setName("throwingServlet");
            return registration;
        }

        @Bean
        ThrowingController throwingController() {
            return new ThrowingController();
        }
    }

    /** Throws an exception with the values that nothing in Spring MVC handles. */
    @RestController
    static class ThrowingController {

        @GetMapping("/spring")
        String fail() {
            throw new IllegalStateException(SyntheticMarkers.compose("unhandled ", SyntheticMarkers.SERVLET_VALUES)
                    .boundaryText());
        }
    }

    /** Throws a {@code ServletException} with the values itself, outside Spring. */
    static class ThrowingServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest request, HttpServletResponse response) throws ServletException {
            throw new ServletException(SyntheticMarkers.compose("direct ", SyntheticMarkers.SERVLET_VALUES)
                    .boundaryText());
        }
    }

    // ==== M2.6e2: the servlet container, cases 12 and 14 (Amendment 13, correction 6) ====

    /**
     * Plan M2.6e2, cases 12 and 14 (KIND E), in the REAL application: started once for both through
     * {@code LabPlatformApplication.main} (which makes the default language English and installs the uncaught-exception
     * handler), with this class's PostgreSQL 17 test database, the {@code ci} profile (its seeder creates the role
     * logins, with a fixed fake password of this test), a fixed fake token secret, a random port, the test-only endpoint
     * and counting filter of {@link ServletReporterSeams.Endpoints}, and the root logger and
     * {@code org.springframework}, {@code org.hibernate}, {@code com.zaxxer.hikari}, {@code org.postgresql} and
     * {@code org.apache} at TRACE from the start. Each case reads its own {@link ReporterWindow}. The default handler,
     * the language and the levels are put back afterwards. The control sections 12 (runs A, B, C) and 14 of
     * {@code UnprotectedControlIT} (same step) run the same seams ({@link ServletReporterSeams}) without the protections.
     *
     * <p><b>The rows of correction 6's classification for case 12, and where each is asserted</b> (the values are
     * {@link SyntheticMarkers#REPORTER_VALUES}, the message of the test-only controller's exception; the request itself
     * carries no value):
     *
     * <ul>
     *   <li>The message inside Tomcat's {@code threw exception [} ({@code StandardWrapperValve}, Tomcat 11.0.27 lines
     *       195-202, the {@code ServletException} branch; text rule (d)): the line present EXACTLY ONCE, cut to
     *       {@code threw exception [message withheld]}, the root cause's class attached, no value.
     *   <li>{@code FrameworkServlet.logResult}'s DEBUG route (spring-webmvc 7.0.10, line 1093, the failure
     *       concatenated) and TRACE route (lines 1089-1090, the failure attached): the floor and the pin
     *       ({@code DispatcherServlet} is pinned at INFO in {@code logback-spring.xml}); absent by their common wording
     *       {@value #FAILED_TO_COMPLETE}.
     *   <li>The ERROR-dispatch failure lines ({@code FrameworkServlet}'s {@value #UNRESOLVED_FAILURE}, lines 1083-1087;
     *       {@code StandardHostValve.custom}, line 391; {@code ApplicationDispatcher.invoke}, lines 518, 521, 527-528
     *       and 532): <b>"(ii) not on this path"</b>. Evidence, asserted: the body is Spring Boot's error controller's
     *       JSON with exactly the keys {@code timestamp}, {@code status} (500), {@code error} ({@code Internal Server
     *       Error}) and {@code path}; the counting filter, registered for ERROR dispatches only and at
     *       {@code Ordered.HIGHEST_PRECEDENCE} (asserted from its registration bean), was reached by exactly one ERROR
     *       dispatch and by no dispatch of another type, and that one returned normally; {@value #EXCEPTION_PROCESSING}
     *       (lines 119 and 391) absent; no line with {@value #SERVLET_SERVICE} other than the wrapper valve's one. Source:
     *       all of these lines run only when the forwarded ERROR dispatch itself throws (line 512 throwing, or
     *       {@code rd.forward} at line 379), which a normal return of the outermost filter excludes.
     *   <li>Tomcat's {@code StandardHostValve.invoke} line 119 ({@value #EXCEPTION_PROCESSING} with the request's URI):
     *       <b>"(ii) no emitter on this path, from the sources"</b>. Evidence, asserted: the wrapper valve's line
     *       ({@code standardWrapper.serviceExceptionRoot}, written only at {@code StandardWrapperValve} line 198) is
     *       present exactly once with the root cause's class, so the request's failure was caught in the
     *       {@code ServletException} branch; the fixed wording is absent. Source (correction 6, row 12): between the host
     *       valve's line 115 and the controller stand the {@code NonLoginAuthenticator} (no catch), the
     *       {@code StandardContextValve} (no catch) and the {@code StandardWrapperValve}, whose catches at lines 169-215
     *       take every throwable and record it without rethrowing; the host valve rethrows a {@code VirtualMachineError}
     *       at line 118 before line 119. It would emit if a later Tomcat let the wrapper valve rethrow, or a context valve
     *       that throws were added.
     *   <li>The values in the RESPONSE BODY: <b>rule (vi), a response setting</b>. {@code DefaultErrorAttributes}
     *       (spring-boot-webmvc 4.1.2) unwraps the {@code ServletException} to its cause (line 121), puts its message in
     *       {@code message} (line 163), and {@code options.retainIncluded} (line 87) removes what the settings do not
     *       include; {@code application.yaml} sets {@code spring.web.error.include-message: never} (and the exception,
     *       stack trace and binding errors off). Asserted: the body holds no value and exactly the four keys. Control:
     *       section 12, run C, the same request in a child started with {@code include-message=always}.
     * </ul>
     *
     * <p><b>Case 14:</b> {@code Uncaught exception in thread} on {@code LabPlatformApplication}'s uncaught-exceptions
     * logger, the task's exception attached: present, no value (the appender); control section 14. The floor: the
     * harness event of every window.
     *
     * <p><b>No job worker.</b> The start passes {@code --labplatform.jobs.worker.enabled=false}. Where the
     * application has unit M2-U3's job poller, which runs under {@code ci} unless it is switched off, this keeps every
     * poll's transaction out of the windows, as {@code UnprotectedControlIT}'s child and M2-U3's other starts outside
     * the {@code test} profile do; where it has none, the key binds to nothing and is ignored.
     *
     * <p><b>Time limits</b> (code review of M2-U2b, second reader): the start of the application, five minutes; each
     * case, two minutes; every request, {@link ServletReporterSeams#REQUEST_TIMEOUT}, through a client with a connect
     * time-out that is closed after the class.
     */
    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @Timeout(value = 2, unit = TimeUnit.MINUTES)
    class TheRealApplication {

        static final String JWT_SECRET = "fake-test-only-reporters-jwt-secret-0000000000000000000000";
        static final String SEED_PASSWORD = "fake-test-only-reporters-seed-password";

        static final String CONTAINER_LOGGER_PREFIX = "org.apache.catalina.core.ContainerBase.";
        static final String DISPATCHER_SERVLET = "org.springframework.web.servlet.DispatcherServlet";
        static final String SERVLET_SERVICE = "Servlet.service() for servlet [";
        static final String SERVLET_SERVICE_DISPATCHER = "Servlet.service() for servlet [dispatcherServlet]";
        static final String IN_CONTEXT = "in context with path [";
        static final String CUT = "threw exception [message withheld]";
        static final String EXCEPTION_PROCESSING = "Exception Processing [";
        static final String FAILED_TO_COMPLETE = "Failed to complete request";
        static final String UNRESOLVED_FAILURE = "Unresolved failure from";
        static final String UNCAUGHT = "Uncaught exception in thread";
        static final String REQUEST_LOGGER = "org.apache.catalina.connector.Request";
        static final String TOO_MANY_LOCALES = "More than the maximum allowed number of locales, [10], were detected."
                + " Use the maxLocaleCount attribute of the connector to resolve this if the application should"
                + " accept more locales.";

        private final HttpClient http = ServletReporterSeams.client();
        private ConfigurableApplicationContext context;
        private Thread.UncaughtExceptionHandler handlerBefore;
        private Locale localeBefore;
        private Locale displayBefore;
        private Locale formatBefore;

        @BeforeAll
        @Timeout(value = 5, unit = TimeUnit.MINUTES)
        void start() {
            handlerBefore = Thread.getDefaultUncaughtExceptionHandler();
            localeBefore = Locale.getDefault();
            displayBefore = Locale.getDefault(Locale.Category.DISPLAY);
            formatBefore = Locale.getDefault(Locale.Category.FORMAT);
            context = SpringApplication.from(LabPlatformApplication::main)
                    .with(
                            TestcontainersConfiguration.class,
                            ServletReporterSeams.Endpoints.class,
                            StatementObserver.Install.class)
                    .run(
                            "--spring.profiles.active=ci",
                            "--labplatform.identity.mode=local",
                            "--server.port=0",
                            "--server.address=127.0.0.1",
                            "--labplatform.security.jwt-secret=" + JWT_SECRET,
                            "--labplatform.seed.user-password=" + SEED_PASSWORD,
                            "--labplatform.jobs.worker.enabled=false",
                            "--logging.level.root=TRACE",
                            "--logging.level.org.springframework=TRACE",
                            "--logging.level.org.hibernate=TRACE",
                            "--logging.level.com.zaxxer.hikari=TRACE",
                            "--logging.level.org.postgresql=TRACE",
                            "--logging.level.org.apache=TRACE")
                    .getApplicationContext();
        }

        /** The second net: no recorder stays attached after a case, whatever it threw. */
        @AfterEach
        void detachWindows() {
            ReporterWindow.detachAll();
        }

        @AfterAll
        void stop() {
            try {
                http.close();
                if (context != null) {
                    context.close();
                }
            } finally {
                Thread.setDefaultUncaughtExceptionHandler(handlerBefore);
                Locale.setDefault(localeBefore);
                Locale.setDefault(Locale.Category.DISPLAY, displayBefore);
                Locale.setDefault(Locale.Category.FORMAT, formatBefore);
                ReporterWindow.restoreLevels();
            }
        }

        /**
         * Case 12: a real HTTP request, signed in, to the test-only endpoint whose controller throws an exception with
         * the values; nothing in the application handles it, so Tomcat's {@code StandardWrapperValve} reports it
         * (MockMvc would not pass the valve) and the ERROR dispatch renders Spring Boot's error body. See the class
         * comment for every row and its assertion.
         */
        @Test
        void case12TomcatsReporterTheErrorDispatchAndTheResponse(CapturedOutput output) throws Exception {
            JsonMapper json = context.getBean(JsonMapper.class);
            String token = ServletReporterSeams.signIn(http, base(), json, SEED_PASSWORD);

            HttpResponse<String> response;
            ReporterWindow.Closed closed;
            try (ReporterWindow window = ReporterWindow.open(output, "case 12")) {
                response = ServletReporterSeams.failingRequest(http, base(), token);
                closed = window.read();
            }

            assertThat(ServletReporterSeams.Endpoints.CALLS)
                    .as("the controller ran")
                    .hasValue(1);
            assertThat(response.statusCode()).isEqualTo(500);

            // The counting filter: registered for ERROR dispatches only, first in the chain (the source argument of the
            // ERROR-dispatch row rests on that), reached by exactly one ERROR dispatch, which returned normally.
            FilterRegistrationBean<?> counter =
                    context.getBean(ServletReporterSeams.COUNTER_REGISTRATION, FilterRegistrationBean.class);
            assertThat(counter.getOrder())
                    .as("the counting filter's registration: the highest precedence")
                    .isEqualTo(Ordered.HIGHEST_PRECEDENCE);
            assertThat(ServletReporterSeams.ErrorDispatchCounter.entered())
                    .as("the dispatches that reached the counting filter, by type")
                    .isEqualTo(Map.of(DispatcherType.ERROR, 1));
            assertThat(ServletReporterSeams.ErrorDispatchCounter.completed())
                    .as("the dispatches whose chain returned normally, by type")
                    .isEqualTo(Map.of(DispatcherType.ERROR, 1));

            // Rule (vi): the body is the error controller's JSON, with exactly its four keys and no value.
            String body = response.body();
            assertThat(body).as("the response body").isNotBlank();
            MarkerAssertions.lacks(body, SyntheticMarkers.REPORTER_VALUES);
            JsonNode tree = json.readTree(body);
            List<String> keys = new ArrayList<>();
            tree.propertyNames().forEach(keys::add);
            assertThat(keys)
                    .as("the error body's keys")
                    .containsExactlyInAnyOrder("timestamp", "status", "error", "path");
            assertThat(tree.get("status").asInt()).isEqualTo(500);
            assertThat(tree.get("error").asString()).isEqualTo("Internal Server Error");
            assertThat(tree.get("path").asString()).isEqualTo(ServletReporterSeams.FAILURE_PATH);

            // Text rule (d): Tomcat's wrapper-valve line, exactly once, cut, the root cause attached by class only.
            List<ReporterWindow.Event> lines = closed.hasReporterLineFromLoggerStartingWith(
                    CONTAINER_LOGGER_PREFIX, ch.qos.logback.classic.Level.ERROR, SERVLET_SERVICE_DISPATCHER);
            assertThat(lines).as("Tomcat's line, once").hasSize(1);
            assertThat(lines.getFirst().message()).contains(IN_CONTEXT).contains(CUT);
            assertThat(lines.getFirst().throwableClassNames()).contains(IllegalStateException.class.getName());
            assertThat(lines.getFirst().messagesWithheld())
                    .as("Tomcat's own event: every message of the attached root cause withheld")
                    .isTrue();
            assertThat(closed.linesWith(SERVLET_SERVICE))
                    .as("written lines with \"%s\": the wrapper valve's one only", SERVLET_SERVICE)
                    .hasSize(1);
            // The (ii) rows: lines 119 and 391, by their shared wording; FrameworkServlet's ERROR-dispatch line.
            closed.hasNoText(EXCEPTION_PROCESSING).hasNoText(UNRESOLVED_FAILURE);
            // The floor and the pin: FrameworkServlet.logResult's DEBUG and TRACE routes, by their common wording.
            closed.hasNoLine(DISPATCHER_SERVLET, FAILED_TO_COMPLETE);
            closed.holdsNoValue(SyntheticMarkers.REPORTER_VALUES).holdsNoLibraryLineBelowInfo();
        }

        /**
         * Main-application plan, Erratum 7 to section 5a, X148 (step M3.12d): the session path's own ERROR dispatch,
         * beside case 12. The same failing request, signed in at the local sign-in and sent with the session cookie
         * alone (no bearer token): the ERROR dispatch keeps the session's authentication (the admission already loaded
         * for the request, {@code AppSecurityContextRepository}) and renders the error, 500 with Spring Boot's error
         * body, not 401. So M3.28, which removes the bearer branch of the ERROR dispatch, removes it against a test of
         * the session path that already exists. The cookie's value is in no line of the window (compared without
         * printing it), and the window's floor holds.
         */
        @Test
        void theErrorDispatchOfASessionRequestKeepsItsSessionAndRendersTheError(CapturedOutput output)
                throws Exception {
            String cookie = signInBySession(context.getBean(JsonMapper.class));

            HttpResponse<String> response;
            ReporterWindow.Closed closed;
            try (ReporterWindow window = ReporterWindow.open(output, "session error dispatch")) {
                response = failingRequestBySession(cookie);
                closed = window.read();
            }

            assertThat(ServletReporterSeams.Endpoints.CALLS)
                    .as("the controller ran")
                    .hasValue(1);
            assertThat(response.statusCode()).as("the error, not 401").isEqualTo(500);
            assertThat(ServletReporterSeams.ErrorDispatchCounter.entered())
                    .as("the dispatches that reached the counting filter, by type")
                    .isEqualTo(Map.of(DispatcherType.ERROR, 1));
            JsonNode tree = context.getBean(JsonMapper.class).readTree(response.body());
            assertThat(tree.get("status").asInt()).isEqualTo(500);
            assertThat(tree.get("path").asString()).isEqualTo(ServletReporterSeams.FAILURE_PATH);
            assertThat(closed.text().contains(cookie))
                    .as("the session cookie's value is in no line of the window")
                    .isFalse();
            closed.holdsNoValue(SyntheticMarkers.REPORTER_VALUES).holdsNoLibraryLineBelowInfo();
        }

        /**
         * A URL that Spring's firewall rejects is answered by {@code sendError} before any security filter, the CSRF
         * filter among them, and Tomcat then runs the chain on its ERROR dispatch, as a {@code GET} whatever the request
         * was. No session is looked at there: not for a request with both credentials (reviews of unit M3-U5, round 1,
         * point 1), and not for one with the session cookie alone (Codex's review of unit M3-U5c, round 2, finding 1: a
         * form of a same-site page can send such a {@code POST}, with the cookie and no CSRF token). With the cookie of a
         * session past its idle deadline: no statement on {@code user_session}, the session not ended, no audit row. The
         * answer is an anonymous request's, for a live session as for an expired one, so it says nothing about it. The
         * controls: the same cookie on a proper URL is read and its session ended; and a request admitted before its
         * error keeps its session on the ERROR dispatch ({@link
         * #theErrorDispatchOfASessionRequestKeepsItsSessionAndRendersTheError}).
         */
        @ParameterizedTest
        @CsvSource({"GET, //api/v1/me", "GET, /api/v1/me;x", "POST, //api/v1/me", "POST, /api/v1/me;x"})
        void aRejectedUrlLeavesTheSessionAloneWithTheCookieAloneOrBothCredentials(String method, String rejected)
                throws Exception {
            JsonMapper json = context.getBean(JsonMapper.class);
            JdbcClient jdbc = context.getBean(JdbcClient.class);
            StatementObserver statements = context.getBean(StatementObserver.class);
            String cookie = signInBySession(json);
            String token = ServletReporterSeams.signIn(http, base(), json, SEED_PASSWORD);
            UUID session = jdbc.sql("""
                            SELECT s.id FROM user_session s JOIN app_user u ON u.id = s.user_id
                             WHERE u.username = :username ORDER BY s.created_at DESC LIMIT 1
                            """)
                    .param("username", ServletReporterSeams.SIGN_IN_USER)
                    .query(UUID.class)
                    .single();
            HttpResponse<String> anonymous = sent(method, rejected, null, null);
            HttpResponse<String> live = sent(method, rejected, cookie, null);
            jdbc.sql("""
                            UPDATE user_session SET last_activity_at = last_activity_at - interval '1 hour',
                                   idle_deadline = idle_deadline - interval '1 hour' WHERE id = :id
                            """).param("id", session).update();
            int auditRows = auditRows(jdbc);

            statements.clear();
            HttpResponse<String> both = sent(method, rejected, cookie, token);
            HttpResponse<String> cookieAlone = sent(method, rejected, cookie, null);
            long reads = sessionStatements(statements);
            boolean ended = ended(jdbc, session);
            int auditRowsAfter = auditRows(jdbc);
            statements.clear();
            HttpResponse<String> control = sent("GET", "/api/v1/me", cookie, null);
            long controlReads = sessionStatements(statements);

            assertThat(reads).as("statements on user_session").isZero();
            assertThat(ended).as("the session is not ended").isFalse();
            assertThat(auditRowsAfter).as("no audit row").isEqualTo(auditRows);
            for (HttpResponse<String> answer : List.of(anonymous, live, both, cookieAlone)) {
                assertThat(answer.statusCode()).isEqualTo(401);
                assertThat(answer.body()).as("an anonymous request's answer").isEqualTo(anonymous.body());
                assertThat(answer.headers().map().containsKey("set-cookie"))
                        .as("a cookie is set")
                        .isFalse();
            }
            assertThat(control.statusCode())
                    .as("control: the cookie on a proper URL")
                    .isEqualTo(401);
            assertThat(controlReads).as("control: it is read there").isPositive();
            assertThat(ended(jdbc, session))
                    .as("control: and its session ended")
                    .isTrue();
            assertThat(signedOutRows(jdbc, session)).isOne();
        }

        /**
         * Codex's review of unit M3-U5c, round 3: a header that can hold a secret, with a value Spring's firewall does not
         * allow (the secret and one byte {@code 0x85}, which Tomcat lets through), is refused as every value of that kind
         * is, and the secret is in no text: not in the rejection's message, {@code toString()}, causes or stack trace (as
         * the rejected-request handler receives it: it logs it at DEBUG, read here at Spring's loggers with the library
         * level floor lifted), not in any other line of Spring's or the application's at any level, nor in the answer.
         * For the forgery-protection token and for the bearer token. No session is looked at, no audit row written. The
         * controls: the rejection was captured, and the same secret without that byte is accepted. Compared as booleans,
         * so a failure prints no value. (Tomcat's own loggers are left out: at TRACE it writes every request as received,
         * which the floor refuses; the console's output, floor and all, is looked at whole.)
         */
        @ParameterizedTest
        @ValueSource(strings = {"X-XSRF-TOKEN", "Authorization"})
        void aSecretInAHeaderTheFirewallRefusesIsInNoText(String header, CapturedOutput output) throws Exception {
            boolean csrf = header.equals("X-XSRF-TOKEN");
            JsonMapper json = context.getBean(JsonMapper.class);
            JdbcClient jdbc = context.getBean(JdbcClient.class);
            StatementObserver statements = context.getBean(StatementObserver.class);
            String cookie = signInBySession(json);
            UUID session = jdbc.sql("""
                            SELECT s.id FROM user_session s JOIN app_user u ON u.id = s.user_id
                             WHERE u.username = :username ORDER BY s.created_at DESC LIMIT 1
                            """)
                    .param("username", ServletReporterSeams.SIGN_IN_USER)
                    .query(UUID.class)
                    .single();
            String secret = csrf
                    ? json.readTree(sent("GET", "/api/v1/auth/csrf", null, null).body())
                            .get("token")
                            .asString()
                    : ServletReporterSeams.signIn(http, base(), json, SEED_PASSWORD);
            String request = csrf
                    ? "POST /api/v1/auth/logout HTTP/1.1\r\nCookie: " + ApiDocs.SESSION_COOKIE_NAME + "=" + cookie
                            + "; __Host-XSRF-TOKEN=" + secret + "\r\nContent-Length: 0\r\nX-XSRF-TOKEN: " + secret
                    : "GET /api/v1/me HTTP/1.1\r\nAuthorization: Bearer " + secret;
            String anonymousBody = sent("GET", "/api/v1/me;x", null, null).body();
            int auditRows = auditRows(jdbc);

            statements.clear();
            List<ILoggingEvent> events = new CopyOnWriteArrayList<>();
            String refused = withSpringsLinesRecorded(events, () -> raw(request + (char) 0x85));
            long reads = sessionStatements(statements);
            boolean ended = ended(jdbc, session);
            int auditRowsAfter = auditRows(jdbc);
            String accepted = raw(request);

            assertThat(statusLine(refused)).as("the status").isEqualTo("HTTP/1.1 401");
            assertThat(refused.contains(anonymousBody))
                    .as("the body is an anonymous request's")
                    .isTrue();
            List<Throwable> rejections = events.stream()
                    .filter(event -> event.getLoggerName().endsWith(".HttpStatusRequestRejectedHandler"))
                    .map(event -> ((ThrowableProxy) event.getThrowableProxy()).getThrowable())
                    .toList();
            assertThat(rejections.size())
                    .as("control: the rejection the handler received")
                    .isOne();
            assertThat(everyText(rejections.getFirst()).contains(secret))
                    .as("the secret is in the rejection's text")
                    .isFalse();
            assertThat(events.stream()
                            .anyMatch(event -> event.getFormattedMessage().contains(secret)
                                    || (event.getThrowableProxy() instanceof ThrowableProxy thrown
                                            && everyText(thrown.getThrowable()).contains(secret))))
                    .as("the secret is in a line of Spring's or the application's")
                    .isFalse();
            assertThat(output.getAll().contains(secret))
                    .as("the secret is on the console")
                    .isFalse();
            assertThat(refused.contains(secret))
                    .as("the secret is in the answer")
                    .isFalse();
            assertThat(reads).as("statements on user_session").isZero();
            assertThat(ended).as("the session is not ended").isFalse();
            assertThat(auditRowsAfter).as("no audit row").isEqualTo(auditRows);
            assertThat(statusLine(accepted))
                    .as("control: without the byte it is accepted")
                    .isEqualTo("HTTP/1.1 200");
        }

        /** Runs {@code request} with the level floor lifted and every line of Spring's and the application's recorded. */
        private static String withSpringsLinesRecorded(List<ILoggingEvent> events, Callable<String> request) {
            AppenderBase<ILoggingEvent> recorder = new AppenderBase<>() {
                @Override
                protected void append(ILoggingEvent event) {
                    events.add(event);
                }
            };
            recorder.start();
            List<Logger> loggers = Stream.of("org.springframework", ReporterWindow.APPLICATION_PACKAGE)
                    .map(name -> (Logger) LoggerFactory.getLogger(name))
                    .toList();
            loggers.forEach(logger -> logger.addAppender(recorder));
            try {
                return LoggingPins.withTheFloorDetached(() -> {
                    try {
                        return request.call();
                    } catch (Exception failure) {
                        throw new IllegalStateException("the request could not be sent", failure);
                    }
                });
            } finally {
                loggers.forEach(logger -> logger.detachAppender(recorder));
            }
        }

        /** The message, {@code toString()}, causes and stack trace of {@code thrown}. */
        private static String everyText(Throwable thrown) {
            StringWriter text = new StringWriter();
            thrown.printStackTrace(new PrintWriter(text, true));
            return thrown.getMessage() + "\n" + thrown + "\n" + text;
        }

        /** Sends {@code head}, one byte a character, as Java's own client would not, and returns the whole answer. */
        private String raw(String head) throws IOException {
            try (Socket socket = new Socket(base().getHost(), base().getPort())) {
                socket.setSoTimeout((int) ServletReporterSeams.REQUEST_TIMEOUT.toMillis());
                socket.getOutputStream()
                        .write((head + "\r\nHost: localhost\r\nConnection: close\r\n\r\n")
                                .getBytes(StandardCharsets.ISO_8859_1));
                socket.getOutputStream().flush();
                return new String(socket.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
            }
        }

        /** The version and the status of a raw answer, without the rest of the line. */
        private static String statusLine(String answer) {
            return answer.substring(0, Math.min(12, answer.length()));
        }

        /** The statements recorded since the last clear that name {@code user_session}. */
        private static long sessionStatements(StatementObserver statements) {
            return statements.entries().stream()
                    .filter(entry -> entry.sql() != null && entry.sql().contains("user_session"))
                    .count();
        }

        private static int auditRows(JdbcClient jdbc) {
            return jdbc.sql("SELECT count(*) FROM audit_event")
                    .query(Integer.class)
                    .single();
        }

        /**
         * A GET, or a form's POST, of {@code rawPath}, sent as it is written, with the session cookie and the bearer token
         * where given; never with a CSRF token.
         */
        private HttpResponse<String> sent(String method, String rawPath, String cookie, String token) throws Exception {
            HttpRequest.Builder request =
                    HttpRequest.newBuilder(URI.create(base() + rawPath)).timeout(ServletReporterSeams.REQUEST_TIMEOUT);
            if (method.equals("POST")) {
                request.header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString("synthetic=1"));
            } else {
                request.GET();
            }
            if (cookie != null) {
                request.header("Cookie", ApiDocs.SESSION_COOKIE_NAME + "=" + cookie);
            }
            if (token != null) {
                request.header("Authorization", "Bearer " + token);
            }
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }

        private static boolean ended(JdbcClient jdbc, UUID session) {
            return jdbc.sql("SELECT ended_at IS NOT NULL FROM user_session WHERE id = :id")
                    .param("id", session)
                    .query(Boolean.class)
                    .single();
        }

        private static int signedOutRows(JdbcClient jdbc, UUID session) {
            return jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'SIGNED_OUT' AND entity_id = :id")
                    .param("id", session)
                    .query(Integer.class)
                    .single();
        }

        /**
         * Signs in as {@link ServletReporterSeams#SIGN_IN_USER} at the local sign-in (the {@code local} identity mode
         * of this start) and returns the session cookie's value the answer set; fails, naming the status only, if it is
         * refused or sets no session cookie.
         */
        private String signInBySession(JsonMapper json) throws Exception {
            String body = json.writeValueAsString(
                    Map.of("username", ServletReporterSeams.SIGN_IN_USER, "password", SEED_PASSWORD));
            HttpResponse<String> response = http.send(
                    HttpRequest.newBuilder(base().resolve("/api/v1/auth/local/sign-in"))
                            .timeout(ServletReporterSeams.REQUEST_TIMEOUT)
                            .header("Content-Type", "application/json")
                            // Main-application plan M3.12k: the sign-in needs the forgery-protection token, the same
                            // value in its cookie and its header (any value: the two are only compared).
                            .header("Cookie", "__Host-XSRF-TOKEN=" + SessionTestSupport.TEST_CSRF_TOKEN)
                            .header("X-XSRF-TOKEN", SessionTestSupport.TEST_CSRF_TOKEN)
                            .POST(HttpRequest.BodyPublishers.ofString(body))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("local sign-in refused: " + response.statusCode());
            }
            String prefix = ApiDocs.SESSION_COOKIE_NAME + "=";
            for (String header : response.headers().allValues("Set-Cookie")) {
                if (header.startsWith(prefix)) {
                    int end = header.indexOf(';');
                    return header.substring(prefix.length(), end < 0 ? header.length() : end);
                }
            }
            throw new IllegalStateException("local sign-in set no session cookie");
        }

        /** Case 12's failing request, with the session cookie alone, after the counters are reset. */
        private HttpResponse<String> failingRequestBySession(String cookie) throws Exception {
            ServletReporterSeams.Endpoints.CALLS.set(0);
            ServletReporterSeams.ErrorDispatchCounter.reset();
            return http.send(
                    HttpRequest.newBuilder(base().resolve(ServletReporterSeams.FAILURE_PATH))
                            .timeout(ServletReporterSeams.REQUEST_TIMEOUT)
                            .header("Cookie", ApiDocs.SESSION_COOKIE_NAME + "=" + cookie)
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        /**
         * Case 14: an uncaught exception on the thread of an executor that has no handler of its own, inside the
         * started application: the handler {@code main} installed reports it, the exception attached.
         */
        @Test
        void case14AnUncaughtExceptionOnAnExecutorsThread(CapturedOutput output) throws Exception {
            assertThat(Thread.getDefaultUncaughtExceptionHandler())
                    .as("main installed its handler")
                    .isNotNull()
                    .isNotSameAs(handlerBefore);

            ServletReporterSeams.Uncaught uncaught;
            ReporterWindow.Closed closed;
            try (ReporterWindow window = ReporterWindow.open(output, "case 14")) {
                uncaught = ServletReporterSeams.uncaughtOnAnExecutorThread(
                        TransactionSeams.failure(IllegalStateException.class));
                closed = window.read();
            }

            assertThat(uncaught.terminated()).as("the executor ended").isTrue();
            assertThat(uncaught.ran()).as("the task ran").isEqualTo(1);
            assertThat(uncaught.noHandlerOfItsOwn())
                    .as("the executor's thread had no handler of its own")
                    .isTrue();
            assertThat(uncaught.threadEnded()).as("the thread ended").isTrue();
            List<ReporterWindow.Event> lines = closed.hasReporterLine(
                    ServletReporterSeams.UNCAUGHT_EXCEPTIONS_LOGGER, ch.qos.logback.classic.Level.ERROR, UNCAUGHT);
            assertThat(lines)
                    .anyMatch(event -> event.throwableClassNames().contains(IllegalStateException.class.getName()));
            assertThat(lines)
                    .as("the reporter's own event: every message of its exception withheld")
                    .anyMatch(event -> event.throwableClassNames().contains(IllegalStateException.class.getName())
                            && event.messagesWithheld());
            closed.hasText("[message withheld");
            closed.holdsNoValue(SyntheticMarkers.REPORTER_VALUES).holdsNoLibraryLineBelowInfo();
        }

        /**
         * Plan Amendment 24, change (c), step F.2: Tomcat 11.0.30's notice for a request whose {@code Accept-Language}
         * lists more than ten locales. Where the application reads the locale ({@code .reviews/evidence/boot-4.1.4/
         * reread.md}, section 8): Spring Boot's {@code OrderedRequestContextFilter} calls {@code request.getLocale()}
         * on EVERY request, before the security chain, so any path will do; this case uses the public
         * {@code /actuator/info}. {@code Request.parseLocales} keeps the first ten, writes at INFO on
         * {@value #REQUEST_LOGGER} the fixed text {@value #TOO_MANY_LOCALES} once, and the request goes on (Tomcat 11.0.27
         * threw an {@code IllegalArgumentException} instead, and such a request failed). The line is left as it is in
         * {@code LogTextRules} (fixed words and a number, no request value).
         *
         * <p>Each of the eleven locales is the plain synthetic marker {@link SyntheticMarkers#SERVLET_NOTE} (any token
         * counts as a locale). Asserted: the normal answer (the same status, 200, and body as the same request without
         * the header); the notice exactly once, with exactly its fixed text; and the marker in NO output: not in the
         * window, not in any recorded event, nowhere in the test's whole captured output, and not in any letter case
         * or with {@code _} for {@code -} (the forms a {@code Locale} would print it in). The window's floor holds too:
         * no library line below INFO, so Tomcat's request-header lines at DEBUG are refused although
         * {@code org.apache} is at TRACE.
         */
        @Test
        void tooManyLocalesGiveTomcatsNoticeOnceAndTheNormalAnswer(CapturedOutput output) throws Exception {
            String locales =
                    String.join(", ", java.util.Collections.nCopies(11, textOf(SyntheticMarkers.SERVLET_NOTE)));

            HttpResponse<String> plain;
            HttpResponse<String> withLocales;
            ReporterWindow.Closed closed;
            try (ReporterWindow window = ReporterWindow.open(output, "locales")) {
                plain = info(null);
                withLocales = info(locales);
                closed = window.read();
            }

            assertThat(plain.statusCode()).as("the request without the header").isEqualTo(200);
            assertThat(withLocales.statusCode())
                    .as("the request with eleven locales: the normal answer")
                    .isEqualTo(200);
            assertThat(withLocales.body().equals(plain.body()))
                    .as("the same body as without the header")
                    .isTrue();

            List<ReporterWindow.Event> notices = closed.hasReporterLine(
                    REQUEST_LOGGER,
                    ch.qos.logback.classic.Level.INFO,
                    "More than the maximum allowed number of locales");
            assertThat(notices).as("Tomcat's notice, once").hasSize(1);
            assertThat(notices.getFirst().message()).isEqualTo(TOO_MANY_LOCALES);
            assertThat(closed.linesWith("More than the maximum allowed number of locales"))
                    .as("written lines with the notice")
                    .hasSize(1);

            closed.holdsNoValue(SyntheticMarkers.SERVLET_NOTE).holdsNoLibraryLineBelowInfo();
            String everything = output.getAll();
            MarkerAssertions.lacks(everything, SyntheticMarkers.SERVLET_NOTE);
            MarkerAssertions.lacksFragments(everything, SyntheticMarkers.SERVLET_NOTE, ReporterWindow.PLAIN_FRAGMENT);
            lacksInAnyCase(everything, SyntheticMarkers.SERVLET_NOTE, ReporterWindow.PLAIN_FRAGMENT);
        }

        /** A GET of {@code /actuator/info}, with {@code Accept-Language} when {@code locales} is given. */
        private HttpResponse<String> info(String locales) throws Exception {
            HttpRequest.Builder request = HttpRequest.newBuilder(base().resolve("/actuator/info"))
                    .timeout(ServletReporterSeams.REQUEST_TIMEOUT)
                    .GET();
            if (locales != null) {
                request.header("Accept-Language", locales);
            }
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }

        /**
         * The marker's text, for the request header and the any-case search (the guard's rule L3: a whole return
         * value of a named method). The absences above search for the marker's own text, so a copy built from it
         * cannot hide it from them.
         */
        private static String textOf(SyntheticMarkers.Marker marker) {
            return marker.boundaryText();
        }

        /**
         * No run of {@code length} characters of the marker is in {@code text} in any letter case, nor with {@code _}
         * where the marker has {@code -}; a failure names the marker and counts the runs, showing neither.
         */
        private static void lacksInAnyCase(String text, SyntheticMarkers.Marker marker, int length) {
            String haystack = text.toLowerCase(Locale.ROOT).replace('_', '-');
            String needle = textOf(marker).toLowerCase(Locale.ROOT);
            int found = 0;
            for (int i = 0; i + length <= needle.length(); i++) {
                if (haystack.contains(needle.substring(i, i + length))) {
                    found++;
                }
            }
            assertThat(found)
                    .as("runs of %d characters of %s in any letter case", length, marker.name())
                    .isZero();
        }

        private URI base() {
            int port = ((WebServerApplicationContext) context).getWebServer().getPort();
            return URI.create("http://127.0.0.1:" + port);
        }
    }
}
