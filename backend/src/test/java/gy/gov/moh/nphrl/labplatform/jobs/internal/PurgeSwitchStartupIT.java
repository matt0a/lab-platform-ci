package gy.gov.moh.nphrl.labplatform.jobs.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.ProfileFilesWithoutDotEnv;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.env.ConfigurableEnvironment;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * The purge's switch in real starts of the {@code dev} and {@code demo} profiles (main-application plan, Amendment 18,
 * D214), on a PostgreSQL 17 container of its own, closed after the class, as {@code QcBackfillStartupIT} does.
 *
 * <p>Each start passes {@code --labplatform.jobs.purge-cron=-}, fake test-only values for the token secret and the
 * seed password, and the worker off, and is refused: {@link PurgeSwitchRefusedException} in its cause chain, Spring
 * Boot's "APPLICATION FAILED TO START" report with the guard's fixed description and action, and never the WARN that
 * an allowed start logs ({@link PurgeSwitchStarts#assertRefused}). The starts with no profile and with {@code ci,test}
 * are {@code PurgeSwitchDeploymentStartupIT}'s, which names neither {@code dev} nor {@code demo}; the allowed starts,
 * exactly {@code test} and exactly {@code ci}, are {@code JobsStartupIT}'s and {@code SharedContextWorkerOffIT}'s.
 *
 * <p>The profile's own configuration files are used without their {@code .env} import
 * ({@link ProfileFilesWithoutDotEnv}), so no developer secret is ever read here (plan section 2.1), and the run-time
 * check confirms that nothing in the start's environment came from {@code .env}. {@code DotEnvStandInScanTest} counts
 * this file as one start of {@code dev} or {@code demo} (the profile comes from the parameter) with one compliant join.
 */
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class PurgeSwitchStartupIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");

    private static final String JWT_SECRET = "fake-test-only-purge-switch-startup-jwt-secret-0000000";
    private static final String SEED_PASSWORD = "fake-test-only-purge-switch-password";

    @ParameterizedTest
    @ValueSource(strings = {"dev", "demo"})
    void inDevOrDemoTheStartIsRefused(String profile, CapturedOutput output) {
        AtomicReference<ConfigurableEnvironment> environment = new AtomicReference<>();
        SpringApplication application = PurgeSwitchStarts.application(environment);
        ProfileFilesWithoutDotEnv.apply(application, profile);
        int start = output.getAll().length();

        Throwable failure = PurgeSwitchStarts.refusal(() -> application.run(
                "--spring.profiles.active=" + profile,
                "--labplatform.identity.mode=local",
                "--spring.config.name=" + ProfileFilesWithoutDotEnv.NO_CONFIG_FILES,
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.docker.compose.enabled=false",
                "--server.port=0",
                "--labplatform.jobs.worker.enabled=false",
                "--labplatform.security.jwt-secret=" + JWT_SECRET,
                "--labplatform.seed.user-password=" + SEED_PASSWORD,
                "--labplatform.jobs.purge-cron=-"));

        PurgeSwitchStarts.assertRefused(failure, output.getAll().substring(start));
        assertThat(environment.get()).as("the environment of the refused start").isNotNull();
        assertThat(environment.get().getActiveProfiles()).containsExactly(profile);
        // The run-time check beside DotEnvStandInScanTest: nothing in this start's environment came from .env.
        ProfileFilesWithoutDotEnv.assertNothingFromDotEnv(environment.get());
    }
}
