package gy.gov.moh.nphrl.labplatform.shared;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.LabPlatformApplication;
import gy.gov.moh.nphrl.labplatform.shared.internal.InstallationRefusedException;
import gy.gov.moh.nphrl.labplatform.shared.internal.InstallationRefusedException.Reason;
import gy.gov.moh.nphrl.labplatform.testsupport.IdentityModeArguments;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * A refused start of the whole application leaves the database untouched (main-application plan, section 5d, step
 * M4.31b): started with no profile and nothing that says what the installation holds, every other setting valid, it is
 * refused with the reason printed, and the database afterwards holds no table at all, Flyway's history among them;
 * lazy initialisation changes nothing. The control is the same start with the setting: it migrates.
 *
 * <p>Each start has an empty database of its own in one PostgreSQL 17 container. The file names no profile in a string
 * literal, so {@code DotEnvStandInScanTest} counts its blank profile argument for none.
 */
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class InstallationRefusedStartIT {

    private static final String JWT_SECRET = "fake-test-only-installation-refused-jwt-secret-000";
    private static final String SETTING_ARGUMENT = "--labplatform.data.installation=";

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aStartThatStatesNothingIsRefusedBeforeTheDatabaseIsTouched(boolean lazy, CapturedOutput output) {
        String url = emptyDatabase("refused_" + lazy);
        List<String> withoutTheSetting = IdentityModeArguments.OIDC_WITH_PLACEHOLDERS.stream()
                .filter(argument -> !argument.startsWith(SETTING_ARGUMENT))
                .toList();
        assertThat(withoutTheSetting)
                .as("the shared arguments state the installation once, and only that is left out")
                .hasSize(IdentityModeArguments.OIDC_WITH_PLACEHOLDERS.size() - 1);
        int start = output.getAll().length();

        boolean started = false;
        try (ConfigurableApplicationContext context = start(url, lazy, withoutTheSetting)) {
            started = true;
        } catch (RuntimeException refused) {
            // The report below says which refusal it was.
        }

        // The tables first: with the guard missing, their names are what shows how far the start came.
        assertThat(tables(url)).as("tables after the refused start").isEmpty();
        assertThat(started).as("the application started").isFalse();
        InstallationRefusedException expected = new InstallationRefusedException(Reason.NOT_STATED);
        assertThat(output.getAll().substring(start).lines().toList())
                .contains("APPLICATION FAILED TO START")
                .containsSequence("Description:", "", expected.description(), "", "Action:", "", expected.action());
    }

    /** The control: the same start with the setting, which the shared arguments already hold. */
    @Test
    void theSameStartWithTheSettingGetsPastTheGuardAndMigrates() {
        String url = emptyDatabase("stated");
        assertThat(tables(url)).as("the database starts empty").isEmpty();

        try (ConfigurableApplicationContext context = start(url, false, IdentityModeArguments.OIDC_WITH_PLACEHOLDERS)) {
            assertThat(context.getEnvironment().getActiveProfiles()).isEmpty();
            assertThat(context.getBean(InstallationData.class).provenance()).isSameAs(Provenance.REAL);
        }
        assertThat(tables(url)).contains("flyway_schema_history", "sample");
    }

    private static ConfigurableApplicationContext start(String url, boolean lazy, List<String> identityMode) {
        SpringApplication application = new SpringApplication(LabPlatformApplication.class);
        application.setRegisterShutdownHook(false);
        List<String> arguments = new ArrayList<>();
        arguments.add("--spring.profiles.active=");
        arguments.addAll(List.of(
                "--spring.main.lazy-initialization=" + lazy,
                "--spring.datasource.url=" + url,
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.docker.compose.enabled=false",
                "--server.port=0",
                "--labplatform.jobs.worker.enabled=false",
                "--labplatform.security.jwt-secret=" + JWT_SECRET));
        arguments.addAll(identityMode);
        return application.run(arguments.toArray(String[]::new));
    }

    /** Creates an empty database in the container and gives its address. */
    private static String emptyDatabase(String name) {
        jdbc(POSTGRES.getJdbcUrl()).sql("CREATE DATABASE " + name).update();
        return POSTGRES.getJdbcUrl().replace("/" + POSTGRES.getDatabaseName(), "/" + name);
    }

    /** Every table of the database outside PostgreSQL's own schemas. */
    private static List<String> tables(String url) {
        return jdbc(url)
                .sql("SELECT table_name FROM information_schema.tables"
                        + " WHERE table_schema NOT IN ('pg_catalog', 'information_schema') ORDER BY table_name")
                .query(String.class)
                .list();
    }

    private static JdbcClient jdbc(String url) {
        return JdbcClient.create(new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword()));
    }
}
