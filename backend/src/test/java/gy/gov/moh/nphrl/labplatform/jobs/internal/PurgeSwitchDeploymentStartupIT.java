package gy.gov.moh.nphrl.labplatform.jobs.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * The purge's switch in four real starts of the application (main-application plan, Amendment 18, D214; review of
 * M2-U3, round 1), on a PostgreSQL 17 container of its own, closed after the class. Every start passes
 * {@code --labplatform.jobs.purge-cron=-}, a fake test-only token secret, and the worker off; each states its identity
 * mode (main-application plan M3.9): the two starts with no profile state {@code oidc} with placeholder provider
 * settings and an empty seed password, the two others {@code local} with a fake test-only seed password.
 *
 * <ul>
 *   <li><b>Three refused starts</b>, each checked with {@link PurgeSwitchStarts#assertRefused} (the refusal in the
 *       cause chain, the "APPLICATION FAILED TO START" report with the fixed description and action, no WARN), with
 *       its environment kept and its active profiles asserted: no profile (what a deployment runs); {@code ci,test} (a
 *       mixed set, though each of its profiles alone would be allowed); and no profile with
 *       {@code --spring.main.lazy-initialization=true}, which does not switch the check off.
 *   <li><b>One allowed start</b>, the positive control for lazy initialisation: exactly {@code ci} with
 *       {@code --spring.main.lazy-initialization=true}. The application starts, the guard's singleton exists in the
 *       started context, and its one WARN is logged, so the guard is shown to have run there, not merely to be absent
 *       from a start that would have been refused for another reason.
 * </ul>
 *
 * <p>Kept apart from {@code PurgeSwitchStartupIT} on purpose: {@code DotEnvStandInScanTest} reads a blank profile
 * argument as unresolved and counts it for every profile with a {@code .env} import that its file names in any string
 * literal. This file names none, so none of its four starts is a start of those profiles, and none needs a stand-in.
 */
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class PurgeSwitchDeploymentStartupIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");

    private static final String JWT_SECRET = "fake-test-only-purge-switch-deployment-jwt-secret-000";
    private static final String SEED_PASSWORD = "fake-test-only-purge-switch-password";

    /** No active profile. The empty argument overrides the {@code test} profile that Failsafe sets. */
    @Test
    void withNoProfileTheStartIsRefused(CapturedOutput output) {
        AtomicReference<ConfigurableEnvironment> environment = new AtomicReference<>();
        SpringApplication application = PurgeSwitchStarts.application(environment);
        int start = output.getAll().length();

        Throwable failure = PurgeSwitchStarts.refusal(() -> application.run(
                "--spring.profiles.active=",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.docker.compose.enabled=false",
                "--server.port=0",
                "--labplatform.jobs.worker.enabled=false",
                "--labplatform.security.jwt-secret=" + JWT_SECRET,
                // Main-application plan M3.9: a start with no profile states oidc (local is refused there), with
                // placeholder provider settings and an empty seed password, so the purge's guard is what refuses it.
                "--labplatform.identity.mode=oidc",
                "--labplatform.seed.user-password=",
                "--labplatform.identity.oidc.issuer-uri=https://idp.invalid/realms/synthetic",
                "--labplatform.identity.oidc.client-id=lab-platform-synthetic",
                "--labplatform.identity.oidc.public-origin=https://labs.invalid",
                "--labplatform.identity.oidc.fresh-authentication-verification=SYNTHETIC-CHECKLIST-ITEM",
                "--labplatform.identity.oidc.logout-style=none",
                // M4.31b: a start with no profile states what the installation holds, or that is what refuses it.
                "--labplatform.data.installation=real",
                "--labplatform.jobs.purge-cron=-"));

        PurgeSwitchStarts.assertRefused(failure, output.getAll().substring(start));
        assertThat(environment.get()).as("the environment of the refused start").isNotNull();
        assertThat(environment.get().getActiveProfiles())
                .as("no active profile")
                .isEmpty();
    }

    @Test
    void withCiAndTestTogetherTheStartIsRefused(CapturedOutput output) {
        AtomicReference<ConfigurableEnvironment> environment = new AtomicReference<>();
        SpringApplication application = PurgeSwitchStarts.application(environment);
        int start = output.getAll().length();

        Throwable failure = PurgeSwitchStarts.refusal(() -> application.run(
                "--spring.profiles.active=ci,test",
                "--labplatform.identity.mode=local",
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
        assertThat(environment.get().getActiveProfiles()).containsExactlyInAnyOrder("ci", "test");
    }

    /** Lazy initialisation on: the guard still runs and refuses a start with no profile. */
    @Test
    void withNoProfileAndLazyInitialisationTheStartIsStillRefused(CapturedOutput output) {
        AtomicReference<ConfigurableEnvironment> environment = new AtomicReference<>();
        SpringApplication application = PurgeSwitchStarts.application(environment);
        int start = output.getAll().length();

        Throwable failure = PurgeSwitchStarts.refusal(() -> application.run(
                "--spring.profiles.active=",
                "--spring.main.lazy-initialization=true",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.docker.compose.enabled=false",
                "--server.port=0",
                "--labplatform.jobs.worker.enabled=false",
                "--labplatform.security.jwt-secret=" + JWT_SECRET,
                // M3.9: as the first case, oidc with placeholder settings and no seed password.
                "--labplatform.identity.mode=oidc",
                "--labplatform.seed.user-password=",
                "--labplatform.identity.oidc.issuer-uri=https://idp.invalid/realms/synthetic",
                "--labplatform.identity.oidc.client-id=lab-platform-synthetic",
                "--labplatform.identity.oidc.public-origin=https://labs.invalid",
                "--labplatform.identity.oidc.fresh-authentication-verification=SYNTHETIC-CHECKLIST-ITEM",
                "--labplatform.identity.oidc.logout-style=none",
                // M4.31b: a start with no profile states what the installation holds, or that is what refuses it.
                "--labplatform.data.installation=real",
                "--labplatform.jobs.purge-cron=-"));

        PurgeSwitchStarts.assertRefused(failure, output.getAll().substring(start));
        assertThat(environment.get()).as("the environment of the refused start").isNotNull();
        assertThat(environment.get().getActiveProfiles())
                .as("no active profile")
                .isEmpty();
        assertThat(environment.get().getProperty("spring.main.lazy-initialization"))
                .isEqualTo("true");
    }

    /**
     * The positive control: in exactly {@code ci}, with lazy initialisation on, the start is allowed and the guard was
     * created: its singleton is in the started context's bean factory (a bean definition alone, which a lazy bean that
     * was never created also has, would not do), and it logged its one WARN, which it does only from its constructor.
     */
    @Test
    void inExactlyCiWithLazyInitialisationTheGuardStillRunsAndWarns(CapturedOutput output) {
        AtomicReference<ConfigurableEnvironment> environment = new AtomicReference<>();
        SpringApplication application = PurgeSwitchStarts.application(environment);
        int start = output.getAll().length();

        try (ConfigurableApplicationContext started = application.run(
                "--spring.profiles.active=ci",
                "--labplatform.identity.mode=local",
                "--spring.main.lazy-initialization=true",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.docker.compose.enabled=false",
                "--server.port=0",
                "--labplatform.jobs.worker.enabled=false",
                "--labplatform.security.jwt-secret=" + JWT_SECRET,
                "--labplatform.seed.user-password=" + SEED_PASSWORD,
                "--labplatform.jobs.purge-cron=-")) {
            assertThat(started.getEnvironment().getActiveProfiles()).containsExactly("ci");
            String[] guards = started.getBeanNamesForType(PurgeSwitchGuard.class);
            assertThat(guards).as("the guard's bean definition").hasSize(1);
            assertThat(started.getBeanFactory().containsSingleton(guards[0]))
                    .as("the guard was created, not only defined")
                    .isTrue();
        }

        List<String> announced = output.getAll()
                .substring(start)
                .lines()
                .filter(line -> line.contains(PurgeSwitchGuard.PURGE_SWITCHED_OFF_WARNING))
                .toList();
        assertThat(announced).singleElement().satisfies(line -> assertThat(line).contains("WARN"));
    }
}
