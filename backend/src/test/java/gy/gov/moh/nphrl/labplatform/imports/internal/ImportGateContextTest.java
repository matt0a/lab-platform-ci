package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ByteArrayResource;

/**
 * The gate's setting at context level (main-application plan 5c (i), S5.10a): the start itself, with the settings record
 * ({@link ImportsConfiguration}) and {@link ImportGate} only, no profile active (so outside the synthetic profiles, and
 * the gate open only by the setting).
 *
 * <ul>
 *   <li>A value that is neither {@code true} nor {@code false} stops the start; the root cause's message is
 *       {@link ImportGate#REFUSED}, and nothing the failure says holds the value (code review of unit S5-U4a, round 1,
 *       suggestion 6).
 *   <li>In a YAML file, the unquoted words {@code on}, {@code yes}, {@code off} and {@code no} are read as booleans by
 *       the YAML loader (YAML 1.1) before the setting is bound, so they open or close the gate as {@code true} and
 *       {@code false} do, and do not stop the start; quoted, they are text and stop it (privacy review of unit S5-U4a,
 *       note 4: what {@code ENVIRONMENT.md} now says).
 * </ul>
 */
class ImportGateContextTest {

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(ImportsConfiguration.class, ImportGate.class);

    @Test
    void aValueThatIsNeitherTrueNorFalseStopsTheStartWithTheFixedTextAndNotTheValue() {
        runner.withPropertyValues(ImportGate.SETTING + "=maybe").run(context -> {
            assertThat(context).hasFailed();
            Throwable failure = context.getStartupFailure();
            assertThat(rootCause(failure))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage(ImportGate.REFUSED);
            assertThat(everythingSaidAbout(failure))
                    .as("the failure's messages and stack trace")
                    .contains(ImportGate.REFUSED)
                    .doesNotContain("maybe");
        });
    }

    /** The positive controls: {@code true}, {@code false} and no value start, and the gate says what they say. */
    @Test
    void trueFalseAndNoValueStartAndTheGateFollowsThem() {
        runner.withPropertyValues(ImportGate.SETTING + "=true")
                .run(context ->
                        assertThat(context.getBean(ImportGate.class).open()).isTrue());
        runner.withPropertyValues(ImportGate.SETTING + "=FALSE")
                .run(context ->
                        assertThat(context.getBean(ImportGate.class).open()).isFalse());
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ImportGate.class).open())
                    .as("the default: closed outside the synthetic profiles")
                    .isFalse();
        });
    }

    @ParameterizedTest
    @CsvSource({"on, true", "yes, true", "ON, true", "off, false", "no, false", "true, true", "false, false"})
    void inAYamlFileTheWordsOnYesOffAndNoAreBooleansBeforeTheSettingIsRead(String word, boolean open) {
        yaml(word).run(context -> {
            assertThat(context).as(word).hasNotFailed();
            assertThat(context.getBean(ImportGate.class).open()).as(word).isEqualTo(open);
        });
    }

    @Test
    void inAYamlFileAQuotedWordIsTextAndStopsTheStart() {
        yaml("\"on\"").run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure())).hasMessage(ImportGate.REFUSED);
        });
    }

    /** Outside YAML (a property as an environment variable or a property file passes it): the word as written. */
    @Test
    void theSameWordsPassedAsWrittenStopTheStart() {
        for (String word : List.of("on", "yes", "off", "no")) {
            runner.withPropertyValues(ImportGate.SETTING + "=" + word).run(context -> {
                assertThat(context).as(word).hasFailed();
                assertThat(rootCause(context.getStartupFailure())).as(word).hasMessage(ImportGate.REFUSED);
            });
        }
    }

    /** The runner with one YAML property source that sets the gate's setting to {@code value} as written. */
    private ApplicationContextRunner yaml(String value) {
        String text = "labplatform:\n  imports:\n    open-outside-synthetic-profiles: " + value + "\n";
        List<PropertySource<?>> sources;
        try {
            sources = new YamlPropertySourceLoader()
                    .load("gate-yaml", new ByteArrayResource(text.getBytes(StandardCharsets.UTF_8)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        assertThat(sources).hasSize(1);
        return runner.withInitializer(
                context -> context.getEnvironment().getPropertySources().addFirst(sources.getFirst()));
    }

    private static Throwable rootCause(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause;
    }

    /** Every message, class name and stack frame of the failure and its causes, as one text. */
    private static String everythingSaidAbout(Throwable failure) {
        StringWriter text = new StringWriter();
        failure.printStackTrace(new PrintWriter(text));
        return text.toString();
    }
}
