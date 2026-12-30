package gy.gov.moh.nphrl.labplatform.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.shared.internal.InstallationGuard;
import gy.gov.moh.nphrl.labplatform.shared.internal.InstallationRefusedException;
import gy.gov.moh.nphrl.labplatform.shared.internal.InstallationRefusedException.Reason;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.CommandLinePropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

/**
 * The refusals as an operator reads them (main-application plan, section 5d, steps M4.31b to M4.33g; review round 1): real
 * {@link SpringApplication} starts of the guard and the bean alone, with the real {@code application.yaml}, no database
 * and no web server. That a refused start of the whole application leaves the database untouched is
 * {@link InstallationRefusedStartIT}'s.
 *
 * <p>The texts are taken from the refusal's reasons, which {@link InstallationDataTest} writes out. They are not
 * repeated here because they name the profiles whose files import the developer's environment file, and
 * {@code DotEnvStandInScanTest} counts a blank profile argument as a start of every such profile its file names in a
 * string literal. No start here is one of those profiles.
 */
@ExtendWith(OutputCaptureExtension.class)
class InstallationGuardStartTest {

    private static final String MARKER = "SENTINEL-installation-4c";
    private static final String VARIABLE = "LABPLATFORM_DATA_INSTALLATION";

    @Configuration(proxyBeanMethods = false)
    @Import({InstallationGuard.class, InstallationData.class})
    static class GuardOnly {}

    @Test
    void aStartThatStatesNothingIsRefused(CapturedOutput output) {
        Throwable failure = catchThrowable(
                () -> application().run("--spring.profiles.active=").close());

        assertReported(failure, output, Reason.NOT_STATED);
    }

    @ParameterizedTest
    @CsvSource({
        "ci, real, SYNTHETIC_PROFILE_CONTRADICTED",
        "prod, synthetic, PROD_CONTRADICTED",
        "'', synthetic, SYNTHETIC_OUTSIDE_TESTS"
    })
    void aSettingThatContradictsTheProfilesIsRefused(
            String profile, String setting, Reason reason, CapturedOutput output) {
        Throwable failure = catchThrowable(() -> application()
                .run("--spring.profiles.active=" + profile, "--labplatform.data.installation=" + setting)
                .close());

        assertReported(failure, output, reason);
    }

    @Test
    void aMalformedValueIsRefusedAndNeverPrinted(CapturedOutput output) {
        Throwable failure = catchThrowable(() -> application()
                .run("--spring.profiles.active=", "--labplatform.data.installation=" + MARKER)
                .close());

        assertReported(failure, output, Reason.MALFORMED);
        assertThat(output.getAll()).doesNotContain(MARKER);
    }

    /**
     * A value that names a setting nobody gives: Spring cannot resolve it and says so with the value's own text, which
     * neither the refusal nor the report may repeat.
     */
    @Test
    void aValueThatCannotBeResolvedIsRefusedAsMalformedAndNeverPrinted(CapturedOutput output) {
        Throwable failure = catchThrowable(() -> application()
                .run("--spring.profiles.active=", "--labplatform.data.installation=${" + MARKER + "}")
                .close());

        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            assertThat(String.valueOf(cause.getMessage()))
                    .as("a message of the failure")
                    .doesNotContain(MARKER);
        }
        assertThat(output.getAll()).doesNotContain(MARKER);
        assertReported(failure, output, Reason.MALFORMED);
    }

    // ---- the setting as an environment variable ----

    @Test
    void theEnvironmentVariableFormIsRead() {
        try (ConfigurableApplicationContext context =
                applicationWithTheVariables(Map.of(VARIABLE, "real")).run("--spring.profiles.active=")) {
            assertThat(context.getBean(InstallationData.class).provenance()).isSameAs(Provenance.REAL);
        }
    }

    // ---- more than one statement (step M4.33e) ----

    /** The fault the step closes: the variable hides the file's word, and the profile is a synthetic one by mistake. */
    @Test
    void aMountedFileAndAVariableThatDisagreeAreRefusedAndTheFolderIsNeverPrinted(
            @TempDir Path folder, CapturedOutput output) throws IOException {
        Path mounted = Files.createDirectory(folder.resolve(MARKER));
        Files.writeString(mounted.resolve("application.yaml"), "labplatform.data.installation: real\n");

        Throwable failure = catchThrowable(() -> applicationWithTheVariables(Map.of(VARIABLE, "synthetic"))
                .run("--spring.profiles.active=ci", additionalLocation(mounted))
                .close());

        assertReported(failure, output, Reason.SOURCES_DISAGREE);
        assertThat(output.getAll()).doesNotContain(MARKER);
    }

    /** The argument would win, and its word alone would start this installation as a real one. */
    @Test
    void aVariableAndAnArgumentThatDisagreeAreRefused(CapturedOutput output) {
        Throwable failure = catchThrowable(() -> applicationWithTheVariables(Map.of(VARIABLE, "synthetic"))
                .run("--spring.profiles.active=", "--labplatform.data.installation=real")
                .close());

        assertReported(failure, output, Reason.SOURCES_DISAGREE);
    }

    @Test
    void aVariableAndAnArgumentThatAgreeStart() {
        try (ConfigurableApplicationContext context = applicationWithTheVariables(Map.of(VARIABLE, "real"))
                .run("--spring.profiles.active=", "--labplatform.data.installation=real")) {
            assertThat(context.getBean(InstallationData.class).provenance()).isSameAs(Provenance.REAL);
        }
    }

    /** Spring Boot passes this key over in a file; whoever wrote it there would believe it was stated. */
    @Test
    void theVariablesSpellingAsAKeyInAFileStatesTheSetting(@TempDir Path folder, CapturedOutput output)
            throws IOException {
        Files.writeString(folder.resolve("application.properties"), VARIABLE + "=real\n");

        Throwable failure = catchThrowable(() -> application()
                .run("--spring.profiles.active=ci", additionalLocation(folder))
                .close());

        assertReported(failure, output, Reason.SYNTHETIC_PROFILE_CONTRADICTED);
    }

    /** One source, two spellings: the first in its order is the one that would win. */
    @Test
    void twoSpellingsAmongTheVariablesThatDisagreeAreRefused(CapturedOutput output) {
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put(VARIABLE, "synthetic");
        variables.put("labplatform_data_installation", "real");

        Throwable failure = catchThrowable(() -> applicationWithTheVariables(variables)
                .run("--spring.profiles.active=ci")
                .close());

        assertReported(failure, output, Reason.SOURCES_DISAGREE);
    }

    // ---- the kinds of source (step M4.33f) ----

    /** Every kind a deployment gives settings by, in one start: Spring Boot's own first source is known among them. */
    @Test
    void aStartWithEveryPlainKindOfSourceIsReadAndStarts(@TempDir Path folder) throws IOException {
        Path mounted = Files.createDirectory(folder.resolve("mounted"));
        Files.writeString(mounted.resolve("application.yaml"), "labplatform.data.installation: real\n");
        Path secrets = Files.createDirectory(folder.resolve("made-up"));
        Files.writeString(secrets.resolve("JWT_SECRET"), "fake-test-only-made-up-value-0000000000000000");
        SpringApplication application = application();
        application.setDefaultProperties(Map.of("zz.default", "x"));

        try (ConfigurableApplicationContext context = application.run(
                "--spring.profiles.active=",
                additionalLocation(mounted),
                "--spring.application.json={\"zz\":{\"json\":\"x\"}}",
                "--LABPLATFORM_SECRETS_DIR=" + secrets.toString().replace('\\', '/') + "/")) {
            assertThat(context.getEnvironment().getPropertySources())
                    .extracting(source -> source.getClass().getSimpleName())
                    .contains(
                            "ConfigurationPropertySourcesPropertySource",
                            "RandomValuePropertySource",
                            "SimpleCommandLinePropertySource",
                            "JsonPropertySource",
                            "ConfigTreePropertySource",
                            "OriginTrackedMapPropertySource",
                            "DefaultPropertiesPropertySource");
            assertThat(context.getBean(InstallationData.class).provenance()).isSameAs(Provenance.REAL);
        }
    }

    /** The source hides the word, and its name, which could hold a path, is neither printed nor in the failure. */
    @Test
    void aSourceOfAnUnknownKindIsRefusedAndNeverNamed(CapturedOutput output) {
        SpringApplication application = application();
        application.addInitializers(context -> context.getEnvironment()
                .getPropertySources()
                .addLast(new PropertySource<>(MARKER, "real") {
                    @Override
                    public Object getProperty(String name) {
                        return VARIABLE.equals(name) ? getSource() : null;
                    }
                }));

        Throwable failure = catchThrowable(
                () -> application.run("--spring.profiles.active=ci").close());

        assertReported(failure, output, Reason.UNKNOWN_SOURCE);
        assertThat(output.getAll()).doesNotContain(MARKER);
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            assertThat(String.valueOf(cause.getMessage()))
                    .as("a message of the failure")
                    .doesNotContain(MARKER);
        }
    }

    /**
     * An argument without {@code --} that does not hold the setting's name is left alone. And the fact a named limit of
     * {@code ReviewedSources} rests on: such arguments are answered under the library's own name for them, which is where
     * the reading asks for them, and under neither spelling of the setting, so none can stand before the option.
     * Shown for the source as Spring Boot makes it and the application's own start hooks leave it; code that renames it
     * later, or in a source of its own, is not shown.
     */
    @Test
    void anArgumentWithoutDashesNeverStandsForTheSetting() {
        try (ConfigurableApplicationContext context =
                application().run("--spring.profiles.active=", "--labplatform.data.installation=real", "synthetic")) {
            PropertySource<?> commandLine = context.getEnvironment()
                    .getPropertySources()
                    .get(CommandLinePropertySource.COMMAND_LINE_PROPERTY_SOURCE_NAME);
            assertThat(commandLine).isNotNull();
            assertThat(commandLine.getProperty(CommandLinePropertySource.DEFAULT_NON_OPTION_ARGS_PROPERTY_NAME))
                    .isEqualTo("synthetic");
            assertThat(commandLine.getProperty("labplatform.data.installation")).isEqualTo("real");
            assertThat(commandLine.getProperty(VARIABLE)).isNull();
            assertThat(context.getBean(InstallationData.class).provenance()).isSameAs(Provenance.REAL);
        }
    }

    // ---- JSON settings: read by Spring Boot's own processor, from a system property and an argument ----

    /** The system property's text is never opened, since the argument's comes first; its word would be hidden. */
    @Test
    void aSecondJsonSettingIsRefusedAndNeverPrinted(CapturedOutput output) {
        Throwable failure = withTheSystemProperty(
                "{\"labplatform\":{\"data\":{\"installation\":\"real\"}},\"zz\":\"" + MARKER + "\"}",
                () -> application()
                        .run("--spring.profiles.active=ci", "--spring.application.json={\"zz\":{\"json\":\"x\"}}")
                        .close());

        assertReported(failure, output, Reason.JSON_GIVEN_TWICE);
        assertThat(output.getAll()).doesNotContain(MARKER);
    }

    /** One text is opened, and its word is judged like any other. */
    @Test
    void theOneJsonSettingIsRead(CapturedOutput output) {
        Throwable failure = withTheSystemProperty(
                "{\"labplatform\":{\"data\":{\"installation\":\"real\"}}}",
                () -> application().run("--spring.profiles.active=ci").close());

        assertReported(failure, output, Reason.SYNTHETIC_PROFILE_CONTRADICTED);
    }

    /** What {@code start} throws with the JSON setting given as a system property, which is taken back whatever happens. */
    private static Throwable withTheSystemProperty(String json, ThrowingCallable start) {
        String name = "spring.application.json";
        String before = System.getProperty(name);
        System.setProperty(name, json);
        try {
            return catchThrowable(start);
        } finally {
            if (before == null) {
                System.clearProperty(name);
            } else {
                System.setProperty(name, before);
            }
        }
    }

    /** Both are typing mistakes Spring drops in silence; under a wrong synthetic profile the word would be lost. */
    @ParameterizedTest
    @ValueSource(strings = {"labplatform.data.installation=real", "-Dlabplatform.data.installation=real"})
    void theSettingTypedWithoutDashesIsRefusedAndNeverPrinted(String argument, CapturedOutput output) {
        Throwable failure = catchThrowable(() -> application()
                .run("--spring.profiles.active=ci", argument, MARKER)
                .close());

        assertReported(failure, output, Reason.MALFORMED);
        assertThat(output.getAll()).doesNotContain(argument).doesNotContain(MARKER);
    }

    /** No variable of this process says anything here: the prefix alone refuses, since it could hide a word. */
    @Test
    void aStartWithAnEnvironmentPrefixIsRefused(CapturedOutput output) {
        SpringApplication application = application();
        application.setEnvironmentPrefix("my");

        Throwable failure = catchThrowable(
                () -> application.run("--spring.profiles.active=ci").close());

        assertReported(failure, output, Reason.UNKNOWN_SOURCE);
    }

    private static String additionalLocation(Path folder) {
        return "--spring.config.additional-location=" + folder.toUri();
    }

    /**
     * A start whose environment variables are {@code variables} alone. A process cannot change its own
     * variables, so an initializer puts a source of the same name and of the parent type of the one Spring Boot made in
     * that one's place: the reading of the variable's name and its rank among the sources are real, that the process hands
     * its variables to Spring is not shown.
     */
    private static SpringApplication applicationWithTheVariables(Map<String, Object> variables) {
        SpringApplication application = application();
        String source = StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;
        application.addInitializers(context -> context.getEnvironment()
                .getPropertySources()
                .replace(source, new SystemEnvironmentPropertySource(source, variables)));
        return application;
    }

    private static SpringApplication application() {
        SpringApplication application = new SpringApplication(GuardOnly.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setRegisterShutdownHook(false);
        return application;
    }

    /** The start failed with the refusal, and Spring Boot's report prints its description and its action. */
    private static void assertReported(Throwable failure, CapturedOutput output, Reason reason) {
        InstallationRefusedException expected = new InstallationRefusedException(reason);
        assertThat(failure).as("the start was refused").isNotNull();
        assertThat(output.getAll().lines().toList())
                .contains("APPLICATION FAILED TO START")
                .containsSequence("Description:", "", expected.description(), "", "Action:", "", expected.action());
    }
}
