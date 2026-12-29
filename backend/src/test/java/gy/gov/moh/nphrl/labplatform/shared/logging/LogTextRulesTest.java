package gy.gov.moh.nphrl.labplatform.shared.logging;

import static gy.gov.moh.nphrl.labplatform.shared.logging.LogTextRules.DATABASE_MESSAGE_WITHHELD;
import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.classic.util.LogbackMDCAdapter;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.servlet.mvc.annotation.ResponseStatusExceptionResolver;
import org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver;
import org.springframework.web.servlet.mvc.support.DefaultHandlerExceptionResolver;

/**
 * The table of known lines (plan M2.6c, Amendment 13, measure 4): for each row a text that is kept, one that is
 * withheld or cut, and the near-misses (a code line followed by anything further; a negative error code; the same text
 * on a logger outside the row: untouched). Then the rules in place: applied by {@link RedactedEvent} to the safe text
 * (after the arguments are formatted, before the encoder), keyed on the original logger name, and what the encoder
 * writes. The texts are those read from the resolved libraries (see {@link LogTextRules}); the values are synthetic.
 */
@MarkerBoundary
class LogTextRulesTest {

    static final String PATIENT = "P-7F3K9Q";
    static final String ACCESSION = "NPHRL-261208-0012";
    // The free text the scrubber does not know (only the rules keep it out of these lines), and the values with it,
    // are the registry's SyntheticMarkers.RULES_NOTE and SyntheticMarkers.RULES_VALUES (Amendment 14, correction 2).
    // The rules' inputs put them at set places among fixed words, so the tests take their text from rulesNote() and
    // rulesValues(), and look for them in a rule's output through MarkerAssertions.

    static final String WITHHELD = RedactedThrowableProxy.MESSAGE_WITHHELD;

    /** A driver's message as PostgreSQL words it, quoting the values. */
    static final String DRIVER_MESSAGE = "ERROR: duplicate key value violates unique constraint"
            + " \"sample_accession_no_key\"  Detail: Key (accession_no)=(" + rulesValues() + ") already exists.";

    static final String TOMCAT_LOGGER =
            "org.apache.catalina.core.ContainerBase.[Tomcat].[localhost].[/].[dispatcherServlet]";
    static final String CONTEXT_LOGGER = "org.springframework.context.annotation.AnnotationConfigApplicationContext";
    static final String JPA_LOGGER = "org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean";
    static final String APPLICATION_LOGGER = "gy.gov.moh.nphrl.labplatform.results.ResultService";

    static final String SERVLET_LINE = "Servlet.service() for servlet [dispatcherServlet] in context with path []"
            + " threw exception [Request processing failed: java.lang.IllegalStateException: " + rulesValues()
            + "] with root cause";
    static final String SERVLET_LINE_CUT =
            "Servlet.service() for servlet [dispatcherServlet] in context with path [] threw exception " + WITHHELD;

    static final String REFRESH_LINE = LogTextRules.REFRESH_FAILED
            + "org.springframework.beans.factory.BeanCreationException: Error creating bean with name 'loader':"
            + " Failed to instantiate [java.lang.Object]: Factory method 'loader' threw exception with message: "
            + rulesValues();

    static final String RESOLVED_LINE =
            "Resolved [org.springframework.web.server.ResponseStatusException: 404 NOT_FOUND \"" + rulesValues()
                    + "\"]";
    static final String RESOLVED_LINE_KEPT =
            "Resolved [org.springframework.web.server.ResponseStatusException " + WITHHELD + "]";

    private static void assertNoValue(String text) {
        MarkerAssertions.lacks(text, SyntheticMarkers.RULES_VALUES);
    }

    /** The patient code, the accession number and the free text, as the rules' inputs quote them. */
    static String rulesValues() {
        return SyntheticMarkers.RULES_VALUES.boundaryText();
    }

    /** The free text alone. */
    static String rulesNote() {
        return SyntheticMarkers.RULES_NOTE.boundaryText();
    }

    /** The backend module's directory (Maven's {@code basedir}), checked as {@code NoAiServiceInMvpTest} checks it. */
    static Path moduleDirectory() {
        Path module = Path.of(System.getProperty("basedir", "")).toAbsolutePath();
        assertThat(module.resolve("pom.xml")).as("pom.xml in " + module).isRegularFile();
        assertThat(module.resolve("src/main/java/gy/gov/moh/nphrl/labplatform/LabPlatformApplication.java"))
                .isRegularFile();
        return module;
    }

    // ---- (a) and (b): Hibernate's SQL error and warning loggers ----

    @Nested
    class HibernateCodeLines {

        @ParameterizedTest
        @ValueSource(strings = {LogTextRules.HIBERNATE_JDBC_ERROR, LogTextRules.HIBERNATE_JDBC_WARN})
        void theCodeLineIsKeptAsTheSameText(String logger) {
            for (String line : List.of(
                    "HHH000247: ErrorCode: 0, SQLState: 23505",
                    "HHH000247: ErrorCode: 0, SQLState: 22P02",
                    "HHH000247: ErrorCode: 1205, SQLState: 40001",
                    "HHH000247: ErrorCode: 2147483647, SQLState: 08006",
                    "HHH000247: ErrorCode: 0, SQLState: null",
                    "HHH000247: ErrorCode: 0, SQLState: ",
                    "HHH000247: ErrorCode: 0, SQLState: 01")) {
                assertThat(LogTextRules.apply(logger, line)).as(line).isSameAs(line);
            }
        }

        @ParameterizedTest
        @ValueSource(strings = {LogTextRules.HIBERNATE_JDBC_ERROR, LogTextRules.HIBERNATE_JDBC_WARN})
        void theDriversMessageIsWithheld(String logger) {
            assertThat(LogTextRules.apply(logger, DRIVER_MESSAGE)).isEqualTo(DATABASE_MESSAGE_WITHHELD);
            assertThat(LogTextRules.apply(logger, "")).isEqualTo(DATABASE_MESSAGE_WITHHELD);
        }

        @ParameterizedTest
        @ValueSource(strings = {LogTextRules.HIBERNATE_JDBC_ERROR, LogTextRules.HIBERNATE_JDBC_WARN})
        void aNearMissIsWithheld(String logger) {
            for (String line : List.of(
                    // a code line followed by anything further
                    "HHH000247: ErrorCode: 0, SQLState: 23505 " + rulesValues(),
                    "HHH000247: ErrorCode: 0, SQLState: 23505\n" + rulesValues(),
                    "HHH000247: ErrorCode: 0, SQLState: 23505\n",
                    "HHH000247: ErrorCode: 0, SQLState: null" + rulesNote(),
                    // a negative error code, a sign, a leading zero, an error code too long for an int
                    "HHH000247: ErrorCode: -1, SQLState: 23505",
                    "HHH000247: ErrorCode: +1, SQLState: 23505",
                    "HHH000247: ErrorCode: 007, SQLState: 23505",
                    "HHH000247: ErrorCode: 12345678901, SQLState: 23505",
                    // a state of six characters, in lower case, with a space, or an identifier's shape
                    "HHH000247: ErrorCode: 0, SQLState: 235050",
                    "HHH000247: ErrorCode: 0, SQLState: 22p02",
                    "HHH000247: ErrorCode: 0, SQLState: 23 05",
                    "HHH000247: ErrorCode: 0, SQLState: " + PATIENT,
                    // something before the code line, another id, the warning handler's other wording
                    rulesNote() + " HHH000247: ErrorCode: 0, SQLState: 23505",
                    "HHH000248: Could not log SQL warnings",
                    "SQL Warning Code: 0, SQLState: 01000")) {
                assertThat(LogTextRules.apply(logger, line)).as(line).isEqualTo(DATABASE_MESSAGE_WITHHELD);
            }
        }

        @ParameterizedTest
        @ValueSource(
                strings = {
                    "org.hibernate.orm.jdbc.error.detail",
                    "org.hibernate.orm.jdbc.errors",
                    "org.hibernate.orm",
                    "org.hibernate.engine.jdbc.spi.SqlExceptionHelper",
                    APPLICATION_LOGGER
                })
        void theSameTextOnALoggerOutsideTheRowIsUntouched(String logger) {
            assertThat(LogTextRules.apply(logger, DRIVER_MESSAGE)).isSameAs(DRIVER_MESSAGE);
        }
    }

    // ---- (c): HHH100045 on Hibernate's JDBC logger ----

    @Nested
    class ConnectionMetadata {

        private static final String LINE = "HHH100045: Could not obtain connection metadata:"
                + " org.postgresql.util.PSQLException: " + rulesValues();

        @Test
        void anotherTextOnTheLoggerIsKept() {
            String other = "HHH100046: Could not obtain connection to query JDBC database metadata";
            assertThat(LogTextRules.apply(LogTextRules.HIBERNATE_JDBC, other)).isSameAs(other);
        }

        @Test
        void theLineIsCutAfterTheFixedWords() {
            assertThat(LogTextRules.apply(LogTextRules.HIBERNATE_JDBC, LINE))
                    .isEqualTo("HHH100045: Could not obtain connection metadata");
        }

        @Test
        void theIdWithOtherWordsIsWithheld() {
            assertThat(LogTextRules.apply(LogTextRules.HIBERNATE_JDBC, "HHH100045: " + rulesValues()))
                    .isEqualTo("HHH100045: " + WITHHELD);
            assertThat(LogTextRules.apply(LogTextRules.HIBERNATE_JDBC, "HHH100045:" + rulesValues()))
                    .isEqualTo("HHH100045: " + WITHHELD);
        }

        @ParameterizedTest
        @ValueSource(strings = {"org.hibernate.orm.jdbc.batch", "org.hibernate.orm", APPLICATION_LOGGER})
        void theSameTextOnALoggerOutsideTheRowIsUntouched(String logger) {
            assertThat(LogTextRules.apply(logger, LINE)).isSameAs(LINE);
        }
    }

    // ---- (d): Tomcat's servlet exception line ----

    @Nested
    class ServletExceptionLine {

        @Test
        void theLineIsCutAfterThrewException() {
            assertThat(LogTextRules.apply(TOMCAT_LOGGER, SERVLET_LINE)).isEqualTo(SERVLET_LINE_CUT);
            String root = "org.apache.catalina.core.ContainerBase.[Tomcat]";
            assertThat(LogTextRules.apply(root, SERVLET_LINE)).isEqualTo(SERVLET_LINE_CUT);
        }

        @Test
        void theLineWithoutTheMessageIsKept() {
            // standardWrapper.serviceException: the throwable is attached, the text holds no message.
            String fixed = "Servlet.service() for servlet [dispatcherServlet] in context with path [] threw exception";
            assertThat(LogTextRules.apply(TOMCAT_LOGGER, fixed)).isSameAs(fixed);
            String other = "Allocate exception for servlet [dispatcherServlet]";
            assertThat(LogTextRules.apply(TOMCAT_LOGGER, other)).isSameAs(other);
        }

        @Test
        void aMessageThatRepeatsTheWordsIsCutAtTheFirst() {
            String twice = "Servlet.service() for servlet [dispatcherServlet] in context with path [] threw exception ["
                    + rulesValues() + " threw exception [" + rulesValues() + "]] with root cause";
            assertThat(LogTextRules.apply(TOMCAT_LOGGER, twice)).isEqualTo(SERVLET_LINE_CUT);
        }

        @ParameterizedTest
        @ValueSource(
                strings = {
                    "org.apache.catalina.core.ContainerBase",
                    "org.apache.catalina.core.StandardWrapperValve",
                    "org.apache.catalina.core.ContainerBaseX.[Tomcat]",
                    APPLICATION_LOGGER
                })
        void theSameTextOnALoggerOutsideTheRowIsUntouched(String logger) {
            assertThat(LogTextRules.apply(logger, SERVLET_LINE)).isSameAs(SERVLET_LINE);
        }

        /**
         * Correction 4: Tomcat words the line in the JVM's language, Spring builds the bracket in English. The French
         * wording is Tomcat 11.0.27's own ({@code LocalStrings_fr.properties}); the German one is MADE UP for the test,
         * because Tomcat 11.0.27's German bundle has no entry for this key (a JVM in German prints the English line),
         * and a later bundle could add one.
         */
        @Test
        void aWordingInAnotherLanguageIsCutAtSpringsEnglishBracket() {
            String bracket = "[Request processing failed: java.lang.IllegalStateException: " + rulesValues() + "]";
            String french = "Servlet.service() du Servlet [dispatcherServlet] dans le contexte au chemin []"
                    + " a retourné une exception " + bracket + " avec la cause";
            String german = "Servlet.service() für das Servlet [dispatcherServlet] im Kontext mit dem Pfad []"
                    + " hat eine Ausnahme ausgelöst " + bracket + " mit der Ursache";

            assertThat(LogTextRules.apply(TOMCAT_LOGGER, french))
                    .isEqualTo("Servlet.service() du Servlet [dispatcherServlet] dans le contexte au chemin []"
                            + " a retourné une exception " + WITHHELD);
            assertThat(LogTextRules.apply(TOMCAT_LOGGER, german))
                    .isEqualTo("Servlet.service() für das Servlet [dispatcherServlet] im Kontext mit dem Pfad []"
                            + " hat eine Ausnahme ausgelöst " + WITHHELD);
            // The English line gives the same text as before correction 4 (both cuts fall on the same bracket).
            assertThat(LogTextRules.apply(TOMCAT_LOGGER, SERVLET_LINE)).isEqualTo(SERVLET_LINE_CUT);
            // Near-miss: the bracket on a logger outside the row is untouched; a lower-case bracket is not Spring's.
            assertThat(LogTextRules.apply("org.apache.catalina.core.StandardWrapperValve", french))
                    .isSameAs(french);
            String other = "Servlet.service() du Servlet [x] a retourné une exception [request processing failed]";
            assertThat(LogTextRules.apply(TOMCAT_LOGGER, other)).isSameAs(other);
        }

        /**
         * Finding 1 of the privacy review of M2-U2a: a value whose shape runs across Spring's bracket (a colour sequence
         * just before it makes the bracket and the {@code R} part of the value) is not cut in two; the cut moves back
         * to the value's start, so no part of it is kept.
         */
        @Test
        void aValueThatRunsAcrossSpringsBracketIsNotCutInTwo() {
            String text = "Servlet.service() for servlet [x] note P-7F3K\u001B[Request processing failed: x]";
            int bracket = text.indexOf(LogTextRules.REQUEST_PROCESSING_FAILED);
            // Not vacuous: in the text as it came, the patient-code shape runs across the bracket.
            assertThat(IdentifierScrubber.safeCut(text, bracket)).isEqualTo(text.indexOf("P-7F3K"));

            assertThat(LogTextRules.apply(TOMCAT_LOGGER, text))
                    .isEqualTo("Servlet.service() for servlet [x] note " + WITHHELD);
        }

        /**
         * Plan M2.6u (Amendment 25), T5: the same with the scrubber's new characters, an en dash or a soft hyphen in
         * the hyphen's place and a zero-width space inside. The shape still runs across the bracket, so the cut moves
         * back to the value's start.
         */
        @ParameterizedTest
        @ValueSource(strings = {"P\u20137F3K", "P\u00AD7F3K", "P-7F\u200B3K"})
        void aLookAlikeValueThatRunsAcrossSpringsBracketIsNotCutInTwo(String valueStart) {
            String text =
                    "Servlet.service() for servlet [x] note " + valueStart + "\u001B[Request processing failed: x]";
            int bracket = text.indexOf(LogTextRules.REQUEST_PROCESSING_FAILED);
            assertThat(IdentifierScrubber.safeCut(text, bracket)).isEqualTo(text.indexOf(valueStart));

            assertThat(LogTextRules.apply(TOMCAT_LOGGER, text))
                    .isEqualTo("Servlet.service() for servlet [x] note " + WITHHELD);
        }
    }

    // ---- (h): Spring Modulith's failed listener line ----

    @Nested
    class FailedListener {

        private static final String LISTENER = "gy.gov.moh.nphrl.labplatform.alerts.internal.CreAlertListener.on";
        private static final String LINE = LogTextRules.INVOCATION_OF_LISTENER + LISTENER
                + " failed with message ERROR: injected " + rulesValues() + ". Leaving event publication uncompleted.";

        @Test
        void theLineIsCutAfterFailedWithMessage() {
            assertThat(LogTextRules.apply(LogTextRules.MODULITH_INTERCEPTOR, LINE))
                    .isEqualTo("Invocation of listener " + LISTENER + " failed with message " + WITHHELD);
            // A null message, as SLF4J prints it: cut the same way.
            String nullMessage = "Invocation of listener " + LISTENER + " failed with message null. Leaving event"
                    + " publication uncompleted.";
            assertThat(LogTextRules.apply(LogTextRules.MODULITH_INTERCEPTOR, nullMessage))
                    .isEqualTo("Invocation of listener " + LISTENER + " failed with message " + WITHHELD);
        }

        @Test
        void anotherTextOnTheLoggerIsKept() {
            // The DEBUG form (unreachable under the floor) has the throwable attached and no message in its text.
            String debug = "Invocation of listener " + LISTENER + " failed. Leaving event publication uncompleted.";
            assertThat(LogTextRules.apply(LogTextRules.MODULITH_INTERCEPTOR, debug))
                    .isSameAs(debug);
        }

        @ParameterizedTest
        @ValueSource(
                strings = {
                    "org.springframework.modulith.events.support.CompletionRegisteringAdvisor",
                    "org.springframework.modulith.events.core.DefaultEventPublicationRegistry",
                    APPLICATION_LOGGER
                })
        void theSameTextOnALoggerOutsideTheRowIsUntouched(String logger) {
            assertThat(LogTextRules.apply(logger, LINE)).isSameAs(LINE);
        }
    }

    // ---- (i): "response already committed", on any logger ----

    @Nested
    class CommittedResponse {

        private static final String HANDLER_LOGGER = "gy.gov.moh.nphrl.labplatform.shared.internal.ApiExceptionHandler";
        private static final String RESOLVER_LOGGER =
                "org.springframework.web.servlet.mvc.support.DefaultHandlerExceptionResolver";

        @ParameterizedTest
        @ValueSource(strings = {HANDLER_LOGGER, RESOLVER_LOGGER, "com.example.invented.Handler"})
        void bothPrefixesKeepTheClassNameOnAnApplicationAndALibraryLogger(String logger) {
            assertThat(LogTextRules.apply(
                            logger,
                            LogTextRules.RESPONSE_ALREADY_COMMITTED
                                    + "org.springframework.web.server.ResponseStatusException: 409 CONFLICT \""
                                    + rulesValues() + "\""))
                    .isEqualTo(LogTextRules.RESPONSE_ALREADY_COMMITTED
                            + "org.springframework.web.server.ResponseStatusException " + WITHHELD);
            assertThat(LogTextRules.apply(
                            logger,
                            LogTextRules.RESPONSE_COMMITTED_ALREADY
                                    + "org.springframework.http.converter.HttpMessageNotWritableException: "
                                    + rulesValues()))
                    .isEqualTo(LogTextRules.RESPONSE_COMMITTED_ALREADY
                            + "org.springframework.http.converter.HttpMessageNotWritableException " + WITHHELD);
            assertThat(LogTextRules.apply(logger, LogTextRules.RESPONSE_ALREADY_COMMITTED + "java.io.IOException"))
                    .isEqualTo(LogTextRules.RESPONSE_ALREADY_COMMITTED + "java.io.IOException " + WITHHELD);
        }

        @Test
        void aClassNameFollowedByAnythingButAColonIsNotKept() {
            for (String rest : List.of(
                    "org.example.Thing " + rulesValues(),
                    "org.example.Thing; " + rulesValues(),
                    rulesNote() + ": " + rulesValues(),
                    "",
                    "Smith: " + rulesValues(),
                    "9foo.Bar: " + rulesValues(),
                    "org.example.: " + rulesValues())) {
                assertThat(LogTextRules.apply(HANDLER_LOGGER, LogTextRules.RESPONSE_ALREADY_COMMITTED + rest))
                        .as(rest)
                        .isEqualTo(LogTextRules.RESPONSE_ALREADY_COMMITTED + WITHHELD);
            }
        }

        @Test
        void aTextThatDoesNotStartWithThePrefixIsUntouched() {
            String inside =
                    "Note: " + LogTextRules.RESPONSE_ALREADY_COMMITTED + "java.lang.Exception: " + rulesValues();
            assertThat(LogTextRules.apply(HANDLER_LOGGER, inside)).isSameAs(inside);
        }

        /**
         * The application's own code writes no line beginning with either prefix: no main source holds either text,
         * apart from this table itself. A line of ours with that prefix would otherwise have its text cut.
         */
        @Test
        void noMainSourceOfTheApplicationHoldsEitherPrefix() throws IOException {
            Path java = moduleDirectory().resolve("src/main/java");
            List<Path> sources;
            try (Stream<Path> files = Files.walk(java)) {
                sources =
                        files.filter(path -> path.toString().endsWith(".java")).toList();
            }
            assertThat(sources).as("main sources found").hasSizeGreaterThanOrEqualTo(300);
            List<String> holding = new ArrayList<>();
            for (Path source : sources) {
                if (source.getFileName().toString().equals("LogTextRules.java")) {
                    continue;
                }
                String text = Files.readString(source, StandardCharsets.UTF_8);
                for (String prefix : List.of("Response already committed", "response committed already")) {
                    if (text.contains(prefix)) {
                        holding.add(java.relativize(source) + ": " + prefix);
                    }
                }
            }
            assertThat(holding).isEmpty();
        }
    }

    // ---- (j): a database notice while a migration runs ----

    @Nested
    class MigrationNotice {

        @Test
        void theNoticeIsWithheldAndItsStateAndCodeAreKept() {
            assertThat(LogTextRules.apply(LogTextRules.FLYWAY_SCRIPT_EXECUTOR, "DB: relation exists " + rulesValues()))
                    .isEqualTo(LogTextRules.FLYWAY_DB_WITHHELD);
            assertThat(LogTextRules.apply(
                            LogTextRules.FLYWAY_SCRIPT_EXECUTOR,
                            "DB: value " + rulesValues() + " (SQL State: 01000 - Error Code: 0)"))
                    .isEqualTo("DB: [database message withheld] (SQL State: 01000 - Error Code: 0)");
            assertThat(LogTextRules.apply(
                            LogTextRules.FLYWAY_SCRIPT_EXECUTOR, "DB: x (SQL State: 42P07 - Error Code: 1205)"))
                    .isEqualTo("DB: [database message withheld] (SQL State: 42P07 - Error Code: 1205)");
        }

        @Test
        void aNearMissKeepsNoStateOrCode() {
            for (String suffix : List.of(
                    " (SQL State: 01000 - Error Code: -1)",
                    " (SQL State: 010000 - Error Code: 0)",
                    " (SQL State: 01000 - Error Code: 0) " + rulesNote(),
                    " (SQL State: 01000 - Error Code: 0)\n" + rulesNote(),
                    " (SQL State: " + PATIENT + " - Error Code: 0)",
                    " (SQL State: null - Error Code: 0)")) {
                assertThat(LogTextRules.apply(LogTextRules.FLYWAY_SCRIPT_EXECUTOR, "DB: " + rulesValues() + suffix))
                        .as(suffix)
                        .isEqualTo(LogTextRules.FLYWAY_DB_WITHHELD);
            }
        }

        @Test
        void anotherTextOnTheLoggerIsKept() {
            String other = "Executing SQL: CREATE TABLE example (id uuid)";
            assertThat(LogTextRules.apply(LogTextRules.FLYWAY_SCRIPT_EXECUTOR, other))
                    .isSameAs(other);
        }

        @ParameterizedTest
        @ValueSource(strings = {"org.flywaydb.core.internal.command.DbMigrate", APPLICATION_LOGGER})
        void theSameTextOnALoggerOutsideTheRowIsUntouched(String logger) {
            String line = "DB: relation exists " + rulesValues();
            assertThat(LogTextRules.apply(logger, line)).isSameAs(line);
        }
    }

    // ---- (k): Spring Boot's Tomcat start failure ----

    @Nested
    class TomcatStartFailure {

        @Test
        void theClassNameIsKeptAndTheMessageWithheld() {
            String line =
                    LogTextRules.TOMCAT_CONTEXT_FAILED + "java.lang.IllegalStateException. Message: " + rulesValues();
            assertThat(LogTextRules.apply(LogTextRules.BOOT_TOMCAT_INITIALIZERS, line))
                    .isEqualTo(LogTextRules.TOMCAT_CONTEXT_FAILED + "java.lang.IllegalStateException. Message: "
                            + WITHHELD);
            String nested =
                    LogTextRules.TOMCAT_CONTEXT_FAILED + "gy.test.Outer$Inner. Message: a. Message: " + rulesValues();
            assertThat(LogTextRules.apply(LogTextRules.BOOT_TOMCAT_INITIALIZERS, nested))
                    .isEqualTo(LogTextRules.TOMCAT_CONTEXT_FAILED + "gy.test.Outer$Inner. Message: " + WITHHELD);
        }

        @Test
        void aNearMissKeepsOnlyThePrefix() {
            for (String rest : List.of(
                    rulesNote() + " " + rulesValues() + ". Message: x",
                    "java.lang.IllegalStateException: " + rulesValues(),
                    ". Message: " + rulesValues(),
                    "",
                    "Smith. Message: " + rulesValues(),
                    "9foo.Bar. Message: " + rulesValues(),
                    "org.example.. Message: " + rulesValues())) {
                assertThat(LogTextRules.apply(
                                LogTextRules.BOOT_TOMCAT_INITIALIZERS, LogTextRules.TOMCAT_CONTEXT_FAILED + rest))
                        .as(rest)
                        .isEqualTo(LogTextRules.TOMCAT_CONTEXT_FAILED + WITHHELD);
            }
        }

        @Test
        void anotherTextOnTheLoggerIsKept() {
            String other = "Tomcat initialized with port 8080 (http)";
            assertThat(LogTextRules.apply(LogTextRules.BOOT_TOMCAT_INITIALIZERS, other))
                    .isSameAs(other);
        }

        @ParameterizedTest
        @ValueSource(strings = {"org.springframework.boot.tomcat.TomcatWebServer", APPLICATION_LOGGER})
        void theSameTextOnALoggerOutsideTheRowIsUntouched(String logger) {
            String line =
                    LogTextRules.TOMCAT_CONTEXT_FAILED + "java.lang.IllegalStateException. Message: " + rulesValues();
            assertThat(LogTextRules.apply(logger, line)).isSameAs(line);
        }
    }

    // ---- (l): Tomcat's cookie parser (the run through the real parser is CookieParserLoggingIT) ----

    @Nested
    class CookieParser {

        @Test
        void everyTextOnTheLoggerIsTheFixedText() {
            for (String text : List.of(
                    "A cookie header was received [SESSION=abc] JSESSIONID=" + rulesNote()
                            + "] that contained an invalid cookie. That cookie will be ignored.",
                    "anything at all " + rulesValues(),
                    "")) {
                assertThat(LogTextRules.apply(LogTextRules.TOMCAT_COOKIE_PARSER, text))
                        .as(text)
                        .isEqualTo(LogTextRules.COOKIE_WITHHELD);
            }
        }

        @ParameterizedTest
        @ValueSource(
                strings = {
                    "org.apache.tomcat.util.http.parser.CookieX",
                    "org.apache.tomcat.util.http.Rfc6265CookieProcessor",
                    APPLICATION_LOGGER
                })
        void theSameTextOnALoggerOutsideTheRowIsUntouched(String logger) {
            String line = "A cookie header was received [a=" + rulesNote() + "] that contained an invalid cookie.";
            assertThat(LogTextRules.apply(logger, line)).isSameAs(line);
        }
    }

    // ---- (e): Spring's refresh failure line ----

    @Nested
    class RefreshFailure {

        /** The servlet application's context class in Spring Boot 4.1.2, as the context's own logger. */
        private static final String BOOT_CONTEXT_LOGGER = "org.springframework.boot.web.server.servlet.context."
                + "AnnotationConfigServletWebServerApplicationContext";

        @ParameterizedTest
        @ValueSource(strings = {CONTEXT_LOGGER, BOOT_CONTEXT_LOGGER})
        void thePrefixAndTheClassNameAreKept(String logger) {
            assertThat(LogTextRules.apply(logger, REFRESH_LINE))
                    .isEqualTo(LogTextRules.REFRESH_FAILED + "org.springframework.beans.factory.BeanCreationException "
                            + WITHHELD);
        }

        @Test
        void aClassNameWithoutAMessageAndANestedClassAreKept() {
            String bare = LogTextRules.REFRESH_FAILED + "java.lang.IllegalStateException";
            assertThat(LogTextRules.apply(CONTEXT_LOGGER, bare))
                    .isEqualTo(LogTextRules.REFRESH_FAILED + "java.lang.IllegalStateException " + WITHHELD);
            String nested = LogTextRules.REFRESH_FAILED + "gy.test.Outer$Inner_2: " + rulesValues();
            assertThat(LogTextRules.apply(CONTEXT_LOGGER, nested))
                    .isEqualTo(LogTextRules.REFRESH_FAILED + "gy.test.Outer$Inner_2 " + WITHHELD);
        }

        @Test
        void textThatIsNotAClassNameIsNotKept() {
            // An exception whose toString() is overridden: no class name followed by ':' or the end.
            for (String rest : List.of(
                    rulesNote() + " " + rulesValues(),
                    PATIENT + ": " + rulesValues(),
                    " " + rulesValues(),
                    "",
                    // The tightening of the early privacy read: only a qualified name counts.
                    "Smith: " + rulesValues(),
                    "9foo.Bar: " + rulesValues(),
                    "org.example.: " + rulesValues(),
                    "IllegalStateException: " + rulesValues())) {
                String result = LogTextRules.apply(CONTEXT_LOGGER, LogTextRules.REFRESH_FAILED + rest);
                assertThat(result).as(rest).isEqualTo(LogTextRules.REFRESH_FAILED + WITHHELD);
            }
        }

        @Test
        void anotherTextOnTheLoggerIsKept() {
            String other = "Refreshing " + CONTEXT_LOGGER + "@1f2a3b";
            assertThat(LogTextRules.apply(CONTEXT_LOGGER, other)).isSameAs(other);
        }

        @ParameterizedTest
        @ValueSource(strings = {"com.example.invented.Context", "org.springframeworkX.Context", APPLICATION_LOGGER})
        void theSameTextOnALoggerOutsideTheRowIsUntouched(String logger) {
            assertThat(LogTextRules.apply(logger, REFRESH_LINE)).isSameAs(REFRESH_LINE);
        }
    }

    // ---- (f): Spring's JPA failure line ----

    @Nested
    class JpaFailure {

        private static final String LINE = LogTextRules.JPA_FAILED + "[PersistenceUnit: default] " + rulesValues();

        @Test
        void thePrefixIsKept() {
            assertThat(LogTextRules.apply(JPA_LOGGER, LINE)).isEqualTo(LogTextRules.JPA_FAILED + WITHHELD);
        }

        @Test
        void anotherTextOnTheLoggerIsKept() {
            String other = "Initialized JPA EntityManagerFactory for persistence unit 'default'";
            assertThat(LogTextRules.apply(JPA_LOGGER, other)).isSameAs(other);
        }

        @ParameterizedTest
        @ValueSource(
                strings = {
                    "org.springframework.orm.jpaX.Factory",
                    "org.springframework.boot.SpringApplication",
                    APPLICATION_LOGGER
                })
        void theSameTextOnALoggerOutsideTheRowIsUntouched(String logger) {
            assertThat(LogTextRules.apply(logger, LINE)).isSameAs(LINE);
        }
    }

    // ---- (g): Spring MVC's "Resolved [...]" lines ----

    @Nested
    class ResolvedException {

        @ParameterizedTest
        @MethodSource("gy.gov.moh.nphrl.labplatform.shared.logging.LogTextRulesTest#resolverLoggers")
        void theClassNameIsKept(String logger) {
            assertThat(LogTextRules.apply(logger, RESOLVED_LINE)).isEqualTo(RESOLVED_LINE_KEPT);
            // The DEBUG form, with the view after it.
            assertThat(LogTextRules.apply(logger, RESOLVED_LINE + " to ModelAndView [view=" + rulesNote() + "]"))
                    .isEqualTo(RESOLVED_LINE_KEPT);
            // An exception without a message.
            assertThat(LogTextRules.apply(logger, "Resolved [java.lang.IllegalStateException]"))
                    .isEqualTo("Resolved [java.lang.IllegalStateException " + WITHHELD + "]");
        }

        @ParameterizedTest
        @MethodSource("gy.gov.moh.nphrl.labplatform.shared.logging.LogTextRulesTest#resolverLoggers")
        void textThatIsNotAClassNameIsNotKept(String logger) {
            for (String rest : List.of(
                    rulesNote() + " " + rulesValues() + "]",
                    "Smith: " + rulesValues() + "]",
                    "9foo.Bar: " + rulesValues() + "]",
                    "org.example.]",
                    "IllegalStateException]")) {
                assertThat(LogTextRules.apply(logger, "Resolved [" + rest))
                        .as(rest)
                        .isEqualTo("Resolved [" + WITHHELD + "]");
            }
        }

        @ParameterizedTest
        @MethodSource("gy.gov.moh.nphrl.labplatform.shared.logging.LogTextRulesTest#resolverLoggers")
        void anotherTextOnTheLoggerIsKept(String logger) {
            String other = "Using @ExceptionHandler gy.gov.moh.nphrl.labplatform.shared.internal.ApiExceptionHandler";
            assertThat(LogTextRules.apply(logger, other)).isSameAs(other);
        }

        @Test
        void theThreeLoggersAreTheDefaultResolvers() {
            assertThat(LogTextRules.RESOLVER_LOGGERS)
                    .containsExactlyInAnyOrder(
                            ExceptionHandlerExceptionResolver.class.getName(),
                            ResponseStatusExceptionResolver.class.getName(),
                            DefaultHandlerExceptionResolver.class.getName());
        }

        @ParameterizedTest
        @ValueSource(
                strings = {
                    "org.springframework.web.servlet.handler.AbstractHandlerExceptionResolver",
                    "org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolverX",
                    APPLICATION_LOGGER
                })
        void theSameTextOnALoggerOutsideTheRowIsUntouched(String logger) {
            assertThat(LogTextRules.apply(logger, RESOLVED_LINE)).isSameAs(RESOLVED_LINE);
        }
    }

    /** A listener of the shape Spring Modulith wraps, for row (h)'s real argument. */
    static final class ListenerShape {

        void on(String event) {
            // Never called: only its Method is used.
        }
    }

    /** The three resolver loggers of row (g), for the parameterised tests. */
    static List<String> resolverLoggers() {
        return List.copyOf(LogTextRules.RESOLVER_LOGGERS);
    }

    // ---- Generally ----

    @Test
    void nullIsPassedThrough() {
        assertThat(LogTextRules.apply(null, DRIVER_MESSAGE)).isSameAs(DRIVER_MESSAGE);
        assertThat(LogTextRules.apply(LogTextRules.HIBERNATE_JDBC_ERROR, null)).isNull();
    }

    /**
     * Why the original logger name and the scrubbed one select the same rows today: no key of a row is changed by the
     * scrubber. A row added later whose key the scrubber would change fails here, and then the order matters.
     */
    @Test
    void noKeyOfARowIsChangedByTheScrubber() {
        List<String> keys = new ArrayList<>(List.of(
                LogTextRules.HIBERNATE_JDBC_ERROR,
                LogTextRules.HIBERNATE_JDBC_WARN,
                LogTextRules.HIBERNATE_JDBC,
                LogTextRules.TOMCAT_CONTAINER_LOGGERS,
                LogTextRules.SPRING_LOGGERS,
                LogTextRules.SPRING_JPA_LOGGERS,
                LogTextRules.MODULITH_INTERCEPTOR,
                LogTextRules.FLYWAY_SCRIPT_EXECUTOR,
                LogTextRules.BOOT_TOMCAT_INITIALIZERS,
                LogTextRules.TOMCAT_COOKIE_PARSER));
        keys.addAll(LogTextRules.RESOLVER_LOGGERS);
        for (String key : keys) {
            assertThat(IdentifierScrubber.scrub(key)).as(key).isSameAs(key);
        }
    }

    // ---- In place: through the redacting appender and the encoder ----

    @Nested
    class InPlace {

        private final LoggerContext context = new LoggerContext();
        private final ListAppender<ILoggingEvent> behind = new ListAppender<>();
        private final RedactingAppender redacting = new RedactingAppender();

        InPlace() {
            context.setName("log-text-rules-test");
            context.setMDCAdapter(new LogbackMDCAdapter());
            behind.setContext(context);
            behind.start();
            redacting.setContext(context);
            redacting.setName("REDACTING");
            redacting.addAppender(behind);
            redacting.start();
        }

        @AfterEach
        void stop() {
            context.stop();
        }

        /** Hands one event on through the redacting appender and returns the copy the appender behind it got. */
        private ILoggingEvent handOn(String logger, Level level, String message, Object... arguments) {
            LoggingEvent event = new LoggingEvent(
                    LogTextRulesTest.class.getName(),
                    context.getLogger(logger),
                    level,
                    message,
                    null,
                    arguments.length == 0 ? null : arguments);
            int before = behind.list.size();
            redacting.doAppend(event);
            assertThat(behind.list).hasSize(before + 1);
            return behind.list.getLast();
        }

        @Test
        void eachRowIsAppliedToTheCopy() {
            assertThat(handOn(LogTextRules.HIBERNATE_JDBC_ERROR, Level.WARN, DRIVER_MESSAGE)
                            .getFormattedMessage())
                    .isEqualTo(DATABASE_MESSAGE_WITHHELD);
            assertThat(handOn(LogTextRules.HIBERNATE_JDBC_WARN, Level.WARN, DRIVER_MESSAGE)
                            .getFormattedMessage())
                    .isEqualTo(DATABASE_MESSAGE_WITHHELD);
            assertThat(handOn(
                                    LogTextRules.HIBERNATE_JDBC,
                                    Level.WARN,
                                    "HHH100045: Could not obtain connection metadata: java.sql.SQLException: "
                                            + rulesValues())
                            .getFormattedMessage())
                    .isEqualTo(LogTextRules.METADATA_KEPT);
            assertThat(handOn(TOMCAT_LOGGER, Level.ERROR, SERVLET_LINE).getFormattedMessage())
                    .isEqualTo(SERVLET_LINE_CUT);
            assertThat(handOn(CONTEXT_LOGGER, Level.WARN, REFRESH_LINE).getFormattedMessage())
                    .isEqualTo(LogTextRules.REFRESH_FAILED + "org.springframework.beans.factory.BeanCreationException "
                            + WITHHELD);
            assertThat(handOn(JPA_LOGGER, Level.ERROR, LogTextRules.JPA_FAILED + rulesValues())
                            .getFormattedMessage())
                    .isEqualTo(LogTextRules.JPA_FAILED + WITHHELD);
            for (String logger : LogTextRules.RESOLVER_LOGGERS) {
                ILoggingEvent copy = handOn(logger, Level.WARN, RESOLVED_LINE);
                assertThat(copy.getFormattedMessage()).as(logger).isEqualTo(RESOLVED_LINE_KEPT);
                assertThat(copy.getMessage()).isEqualTo(copy.getFormattedMessage());
            }
        }

        /** The rules see the FORMATTED safe text, not the pattern: a code line built from arguments is kept. */
        @Test
        void theRulesSeeTheTextAfterTheArgumentsAreFormatted() {
            String pattern = "HHH000247: ErrorCode: {}, SQLState: {}";
            ILoggingEvent copy = handOn(LogTextRules.HIBERNATE_JDBC_ERROR, Level.WARN, pattern, 0, "23505");
            assertThat(copy.getFormattedMessage()).isEqualTo("HHH000247: ErrorCode: 0, SQLState: 23505");

            ILoggingEvent driver = handOn(LogTextRules.HIBERNATE_JDBC_ERROR, Level.WARN, "{}", DRIVER_MESSAGE);
            assertThat(driver.getFormattedMessage()).isEqualTo(DATABASE_MESSAGE_WITHHELD);
        }

        /**
         * Row (h) with the real argument shape: Spring Modulith logs through SLF4J with the listener's {@code Method}
         * and the exception's message as two arguments. The copy names the listener's class and method (the fourth kind
         * of {@link SafeText}) and holds {@code [message withheld]}; the rendered line holds no value.
         */
        @Test
        void theFailedListenerLineWithItsRealArgumentsNamesTheListenerAndWithholdsTheMessage() throws Exception {
            Method listener = ListenerShape.class.getDeclaredMethod("on", String.class);
            String message = "ERROR: duplicate key value violates unique constraint  Detail: (" + rulesValues() + ")";

            ILoggingEvent copy = handOn(
                    LogTextRules.MODULITH_INTERCEPTOR,
                    Level.INFO,
                    "Invocation of listener {} failed with message {}. Leaving event publication uncompleted.",
                    listener,
                    message);

            assertThat(copy.getFormattedMessage())
                    .isEqualTo("Invocation of listener " + ListenerShape.class.getName() + ".on failed with message "
                            + WITHHELD);
            assertNoValue(copy.getFormattedMessage());
            ScrubbingEncoder encoder = new ScrubbingEncoder("%level %logger %m%n");
            encoder.setContext(context);
            encoder.setCharset(StandardCharsets.UTF_8);
            encoder.start();
            String rendered = new String(encoder.encode(copy), StandardCharsets.UTF_8);
            assertThat(rendered).contains(ListenerShape.class.getName() + ".on failed with message " + WITHHELD);
            assertNoValue(rendered);
        }

        /** An application logger is outside every row: its text reaches the encoder as it is (scrubbed there). */
        @Test
        void anApplicationLoggersTextIsUntouched() {
            assertThat(handOn(APPLICATION_LOGGER, Level.WARN, DRIVER_MESSAGE).getFormattedMessage())
                    .isEqualTo(DRIVER_MESSAGE);
            assertThat(handOn(APPLICATION_LOGGER, Level.WARN, REFRESH_LINE).getFormattedMessage())
                    .isEqualTo(REFRESH_LINE);
        }

        /**
         * A Tomcat container logger whose name holds an identifier (a servlet named like one): the row applies, keyed
         * on the original name, and the copy's name is the scrubbed one.
         */
        @Test
        void theRowIsKeyedOnTheOriginalNameAndTheCopysNameIsScrubbed() {
            String logger = "org.apache.catalina.core.ContainerBase.[Tomcat].[localhost].[/].[" + ACCESSION + "]";
            ILoggingEvent copy = handOn(logger, Level.ERROR, SERVLET_LINE);
            assertThat(copy.getFormattedMessage()).isEqualTo(SERVLET_LINE_CUT);
            assertThat(copy.getLoggerName())
                    .isEqualTo("org.apache.catalina.core.ContainerBase.[Tomcat].[localhost].[/].["
                            + IdentifierScrubber.ACCESSION_NUMBER + "]");
        }

        /** What the encoder writes for a row's line: the fixed text, and no value at all. */
        @Test
        void theRenderedLineHoldsNoValue() {
            ScrubbingEncoder encoder = new ScrubbingEncoder("%level %logger %m%n");
            encoder.setContext(context);
            encoder.setCharset(StandardCharsets.UTF_8);
            encoder.start();

            for (String[] line : List.of(
                    new String[] {LogTextRules.HIBERNATE_JDBC_ERROR, DRIVER_MESSAGE, DATABASE_MESSAGE_WITHHELD},
                    new String[] {TOMCAT_LOGGER, SERVLET_LINE, SERVLET_LINE_CUT},
                    new String[] {CONTEXT_LOGGER, REFRESH_LINE, "BeanCreationException " + WITHHELD})) {
                String rendered =
                        new String(encoder.encode(handOn(line[0], Level.WARN, line[1])), StandardCharsets.UTF_8);
                assertThat(rendered).as(line[0]).contains(line[2]);
                assertNoValue(rendered);
            }
        }
    }
}
