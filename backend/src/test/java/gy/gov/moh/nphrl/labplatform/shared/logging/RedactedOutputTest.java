package gy.gov.moh.nphrl.labplatform.shared.logging;

import static gy.gov.moh.nphrl.labplatform.shared.logging.RedactionHarness.leakValues;
import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.OutputStreamAppender;
import ch.qos.logback.core.joran.spi.JoranException;
import gy.gov.moh.nphrl.labplatform.shared.logging.RedactionHarness.Talkative;
import gy.gov.moh.nphrl.labplatform.shared.logging.SafeTextTest.Captured;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The rendered bytes (plan M2.6a): a real {@link PatternLayoutEncoder} with Spring Boot's default console pattern
 * (read from Spring Boot's own {@code defaults.xml}, with its conversion rules, {@code %wEx} among them), and the same
 * pattern with {@code %kvp} added, behind {@link RedactingAppender}. For every case the bytes hold none of the values,
 * each class name, a stack frame of each attached throwable, and {@code [message withheld}. All values are synthetic.
 */
class RedactedOutputTest {

    /** Spring Boot's console pattern, resolved by logback from defaults.xml into a context property. */
    private static final String DEFAULTS = """
            <configuration>
              <include resource="org/springframework/boot/logging/logback/defaults.xml"/>
              <property scope="context" name="TEST_CONSOLE_LOG_PATTERN" value="${CONSOLE_LOG_PATTERN}"/>
            </configuration>
            """;

    private static final String CLASS = RedactedOutputTest.class.getName();

    /** One logging case: what it logs, the class names it must show, the factory methods whose frames it must show. */
    record Case(String name, Consumer<Logger> log, List<String> classNames, List<String> frames) {
        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<Arguments> cases() {
        List<Case> cases = new ArrayList<>();
        cases.add(new Case(
                "cause and suppressed",
                logger -> logger.error("failed", topWithCauseAndSuppressed()),
                List.of(
                        IllegalStateException.class.getName(),
                        IllegalArgumentException.class.getName(),
                        UnsupportedOperationException.class.getName()),
                List.of("topWithCauseAndSuppressed", "makeCause", "makeSuppressed")));
        cases.add(new Case(
                "cyclic cause chain",
                logger -> logger.error("cyclic", cyclic()),
                List.of(IllegalStateException.class.getName(), IllegalArgumentException.class.getName()),
                List.of("cyclic", "makeCause")));
        cases.add(new Case(
                "toString holds the values",
                logger -> logger.error("talkative", makeTalkative()),
                List.of(Talkative.class.getName()),
                List.of("makeTalkative")));
        cases.add(new Case(
                "SQLException 23505",
                logger -> logger.error("insert failed", makeSql()),
                List.of(SQLException.class.getName(), "SQLSTATE 23505"),
                List.of("makeSql")));
        cases.add(new Case(
                "a throwable in the middle and one as last argument",
                logger -> logger.error("before {} after", makeMiddle(), makeLast()),
                List.of(NoSuchElementException.class.getName(), ArithmeticException.class.getName()),
                List.of("makeLast")));
        cases.add(new Case(
                "a throwing toString among the arguments",
                logger -> logger.error("value {}", throwingToString(), makeLast()),
                List.of(ArithmeticException.class.getName(), "value Throwing@"),
                List.of("makeLast")));
        cases.add(new Case(
                "a key-value pair with a throwable value",
                logger -> logger.atError()
                        .addKeyValue("failure", makeMiddle())
                        .setCause(makeLast())
                        .log("pairs"),
                List.of(ArithmeticException.class.getName()),
                List.of("makeLast")));
        return cases.stream().flatMap(c -> Stream.of(Arguments.of(c, false), Arguments.of(c, true)));
    }

    @ParameterizedTest(name = "{0}, with %kvp: {1}")
    @MethodSource("cases")
    void theRenderedBytesHoldNoValueAndKeepClassNamesAndFrames(Case testCase, boolean withKeyValuePairs) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (RedactionHarness harness =
                new RedactionHarness(context -> consoleLike(context, bytes, withKeyValuePairs))) {
            Captured captured = Captured.during(() -> testCase.log().accept(harness.logger));

            String rendered = bytes.toString(StandardCharsets.UTF_8);
            MarkerAssertions.lacks(rendered, SyntheticMarkers.LEAK_VALUES);
            MarkerAssertions.lacks(captured.out() + captured.err(), SyntheticMarkers.LEAK_VALUES);
            assertThat(captured.out() + captured.err()).doesNotContain("SLF4J(E)");
            assertThat(rendered).contains("[message withheld");
            for (String className : testCase.classNames()) {
                assertThat(rendered).contains(className);
            }
            for (String frame : testCase.frames()) {
                assertThat(rendered).contains("at " + CLASS + "." + frame + "(");
            }
            if (withKeyValuePairs && testCase.name().startsWith("a key-value pair")) {
                assertThat(rendered).contains("failure=\"" + NoSuchElementException.class.getName() + "\"");
            }
            // Not vacuous: the originals carry the values.
            assertThat(harness.lastOriginal().getThrowableProxy().getMessage() + " "
                            + harness.lastOriginal().getThrowableProxy().getOverridingMessage())
                    .contains(RedactionHarness.PATIENT_CODE);
        }
    }

    private static OutputStreamAppender<ILoggingEvent> consoleLike(
            LoggerContext context, ByteArrayOutputStream bytes, boolean withKeyValuePairs) {
        JoranConfigurator configurator = new JoranConfigurator();
        configurator.setContext(context);
        try {
            configurator.doConfigure(new ByteArrayInputStream(DEFAULTS.getBytes(StandardCharsets.UTF_8)));
        } catch (JoranException e) {
            throw new IllegalStateException(e);
        }
        String pattern = context.getProperty("TEST_CONSOLE_LOG_PATTERN");
        assertThat(pattern).contains("%m%n").contains("%wEx").contains("%clr(");
        PatternLayoutEncoder encoder = new PatternLayoutEncoder();
        encoder.setContext(context);
        encoder.setPattern(withKeyValuePairs ? pattern.replace("%m%n", "%m %kvp%n") : pattern);
        encoder.setCharset(StandardCharsets.UTF_8);
        encoder.start();
        OutputStreamAppender<ILoggingEvent> appender = new OutputStreamAppender<>();
        appender.setContext(context);
        appender.setName("CONSOLE_LIKE");
        appender.setEncoder(encoder);
        appender.setOutputStream(bytes);
        appender.start();
        return appender;
    }

    private static IllegalStateException topWithCauseAndSuppressed() {
        IllegalStateException top = new IllegalStateException("top " + leakValues(), makeCause());
        top.addSuppressed(makeSuppressed());
        return top;
    }

    private static IllegalArgumentException makeCause() {
        return new IllegalArgumentException("cause " + leakValues());
    }

    private static UnsupportedOperationException makeSuppressed() {
        return new UnsupportedOperationException("suppressed " + leakValues());
    }

    private static IllegalStateException cyclic() {
        IllegalStateException first = new IllegalStateException("first " + leakValues());
        IllegalArgumentException second = makeCause();
        first.initCause(second);
        second.initCause(first);
        return first;
    }

    private static Talkative makeTalkative() {
        return new Talkative();
    }

    private static SQLException makeSql() {
        return RedactionHarness.sql("23505");
    }

    private static NoSuchElementException makeMiddle() {
        return new NoSuchElementException("middle " + leakValues());
    }

    private static ArithmeticException makeLast() {
        return new ArithmeticException("last " + leakValues());
    }

    private static Object throwingToString() {
        return new SafeTextTest.Throwing();
    }
}
