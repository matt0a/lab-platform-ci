package gy.gov.moh.nphrl.labplatform.qc.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.LabPlatformApplication;
import gy.gov.moh.nphrl.labplatform.shared.logging.RedactedThrowableProxy;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * The QC backfill's switch under lazy initialisation (plan Amendment 21, step M2.8b), in two real starts of
 * the application on a PostgreSQL 17 container of its own, closed after the class, as {@code QcBackfillStartupIT}
 * does. Both pass {@code --spring.main.lazy-initialization=true} and {@code --labplatform.qc.backfill.enabled=false},
 * fake test-only values for the token secret and the seed password, and the worker off.
 *
 * <ul>
 *   <li><b>Refused before the port opens:</b> with no profile (what a deployment runs), the start fails with
 *       {@link QcBackfill#SWITCH_REFUSED} in its cause chain, and the web server never started. The output reports the
 *       failure ({@code Application run failed}) and names the refusal's class with its message withheld: the
 *       redacting appender (plan M2.6a) keeps no exception's message, the switch's fixed text included, and no failure
 *       analyzer reports this refusal (combination with the log-safety units, 15 Dec 2026).
 *   <li><b>The allowed start warns before the port opens:</b> in exactly {@code ci} the start is allowed; the
 *       backfill's singleton exists in the started context, and its constructor's WARN
 *       ({@link QcBackfill#SWITCHED_OFF_WARNING}) comes before the web server starts. The WARN appears exactly twice
 *       (the constructor's and the ready event's), so the callback adds none.
 * </ul>
 *
 * <p>What this test does not prove: that {@link QcBackfill}'s own two means ({@code @Lazy(false)} and
 * {@code SmartInitializingSingleton}) keep it eager. It stays green with both removed (planted fault Q3, 14 Dec 2026),
 * because in the application the actuator's health registry creates the bean at start through
 * {@code QcBackfillHealthIndicator}. The means are pinned by {@code QcBackfillStateTest}'s structural tests.
 *
 * <p>Kept apart from {@code QcBackfillStartupIT} on purpose: that file names {@code dev} and {@code demo}, so
 * {@code DotEnvStandInScanTest} would count a blank profile argument there as a start of those profiles. This file
 * names neither, so neither start here is one, and each profile argument is a literal written directly in its
 * {@code run(...)} call.
 */
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class QcBackfillLazyStartupIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");

    private static final String JWT_SECRET = "fake-test-only-qc-backfill-lazy-startup-jwt-secret-000";
    private static final String SEED_PASSWORD = "fake-test-only-qc-backfill-password";

    /** The web server's line once it listens; never in a start refused before the port opens. */
    private static final String SERVER_STARTED = "Tomcat started on port";

    @Test
    void withNoProfileTheLazyStartIsRefusedBeforeThePortOpens(CapturedOutput output) {
        int start = output.getAll().length();

        Throwable failure = refusal(() -> application()
                .run(
                        "--spring.profiles.active=",
                        "--spring.main.lazy-initialization=true",
                        "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "--spring.datasource.username=" + POSTGRES.getUsername(),
                        "--spring.datasource.password=" + POSTGRES.getPassword(),
                        "--spring.docker.compose.enabled=false",
                        "--server.port=0",
                        "--labplatform.jobs.worker.enabled=false",
                        "--labplatform.security.jwt-secret=" + JWT_SECRET,
                        // Main-application plan M3.9: with no profile the start states oidc, with placeholder
                        // provider settings (as testsupport.IdentityModeArguments, written out so that the profile
                        // literal stays a whole argument of this call) and an empty seed password, which oidc needs.
                        "--labplatform.identity.mode=oidc",
                        "--labplatform.seed.user-password=",
                        "--labplatform.identity.oidc.issuer-uri=https://idp.invalid/realms/synthetic",
                        "--labplatform.identity.oidc.client-id=lab-platform-synthetic",
                        "--labplatform.identity.oidc.public-origin=https://labs.invalid",
                        "--labplatform.identity.oidc.fresh-authentication-verification=SYNTHETIC-CHECKLIST-ITEM",
                        "--labplatform.identity.oidc.logout-style=none",
                        // M4.31b: with no profile the start states what the installation holds, or that is
                        // what refuses it.
                        "--labplatform.data.installation=real",
                        "--labplatform.qc.backfill.enabled=false"));

        List<String> messages = new ArrayList<>();
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            messages.add(String.valueOf(cause.getMessage()));
        }
        assertThat(messages).contains(QcBackfill.SWITCH_REFUSED);
        String logged = output.getAll().substring(start);
        // On a base with the redacting appender the refusal's text is withheld, as every exception's message is; the
        // report still names its class (the combination with the log-safety units, 15 Dec 2026).
        assertThat(logged)
                .contains("Application run failed")
                .contains(IllegalStateException.class.getName() + ": " + RedactedThrowableProxy.MESSAGE_WITHHELD)
                .doesNotContain(QcBackfill.SWITCH_REFUSED);
        assertThat(logged.contains(SERVER_STARTED))
                .as("the web server started before the refusal")
                .isFalse();
        assertThat(logged).doesNotContain(QcBackfill.SWITCHED_OFF_WARNING);
    }

    @Test
    void inExactlyCiTheLazyStartWarnsBeforeThePortOpens(CapturedOutput output) {
        int start = output.getAll().length();

        try (ConfigurableApplicationContext started = application()
                .run(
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
                        "--labplatform.qc.backfill.enabled=false")) {
            assertThat(started.getEnvironment().getActiveProfiles()).containsExactly("ci");
            String[] names = started.getBeanNamesForType(QcBackfill.class);
            assertThat(names).as("the backfill's bean definition").hasSize(1);
            assertThat(started.getBeanFactory().containsSingleton(names[0]))
                    .as("the backfill was created, not only defined")
                    .isTrue();
        }

        List<String> lines = output.getAll().substring(start).lines().toList();
        int firstWarning = indexOf(lines, QcBackfill.SWITCHED_OFF_WARNING);
        int serverStarted = indexOf(lines, SERVER_STARTED);
        assertThat(firstWarning).as("the constructor's WARN was logged").isNotNegative();
        assertThat(serverStarted).as("the web server started").isNotNegative();
        assertThat(firstWarning)
                .as("the constructor's WARN comes before the web server starts")
                .isLessThan(serverStarted);
        assertThat(lines.stream()
                        .filter(line -> line.contains(QcBackfill.SWITCHED_OFF_WARNING))
                        .count())
                .as("the WARN exactly twice: the constructor's and the ready event's; the callback adds none")
                .isEqualTo(2);
    }

    // ---- helpers ----

    private static SpringApplication application() {
        SpringApplication application = new SpringApplication(LabPlatformApplication.class);
        application.setRegisterShutdownHook(false);
        return application;
    }

    /**
     * Runs a start that must be refused and returns its failure. If it starts after all, the context is closed first
     * and the test then fails, so no started application is left behind.
     */
    private static Throwable refusal(Supplier<ConfigurableApplicationContext> start) {
        ConfigurableApplicationContext started = null;
        try {
            started = start.get();
        } catch (Throwable failure) {
            return failure;
        } finally {
            if (started != null) {
                started.close();
            }
        }
        throw new AssertionError("the start was not refused");
    }

    /** The index of the first line holding {@code text}, or -1. */
    private static int indexOf(List<String> lines, String text) {
        for (int index = 0; index < lines.size(); index++) {
            if (lines.get(index).contains(text)) {
                return index;
            }
        }
        return -1;
    }
}
