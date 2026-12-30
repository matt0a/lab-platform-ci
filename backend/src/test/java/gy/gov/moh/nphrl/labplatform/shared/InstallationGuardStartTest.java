package gy.gov.moh.nphrl.labplatform.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.shared.internal.InstallationGuard;
import gy.gov.moh.nphrl.labplatform.shared.internal.InstallationRefusedException;
import gy.gov.moh.nphrl.labplatform.shared.internal.InstallationRefusedException.Reason;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

/**
 * The five refusals as an operator reads them (main-application plan, section 5d, step M4.31b): real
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
                applicationWithTheVariable("real").run("--spring.profiles.active=")) {
            assertThat(context.getBean(InstallationData.class).provenance()).isSameAs(Provenance.REAL);
        }
    }

    /** The variable's word alone would refuse this start (no profile), so the argument's is the one that counted. */
    @Test
    void anArgumentOutranksTheEnvironmentVariable() {
        try (ConfigurableApplicationContext context = applicationWithTheVariable("synthetic")
                .run("--spring.profiles.active=", "--labplatform.data.installation=real")) {
            assertThat(context.getBean(InstallationData.class).provenance()).isSameAs(Provenance.REAL);
        }
    }

    /**
     * A start whose environment variables are {@code LABPLATFORM_DATA_INSTALLATION} alone. A process cannot change its own
     * variables, so an initializer puts a source of the same name and of the parent type of the one Spring Boot made in
     * that one's place: the reading of the variable's name and its rank among the sources are real, that the process hands
     * its variables to Spring is not shown.
     */
    private static SpringApplication applicationWithTheVariable(String value) {
        SpringApplication application = application();
        String source = StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;
        application.addInitializers(context -> context.getEnvironment()
                .getPropertySources()
                .replace(
                        source,
                        new SystemEnvironmentPropertySource(source, Map.of("LABPLATFORM_DATA_INSTALLATION", value))));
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
