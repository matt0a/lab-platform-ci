package gy.gov.moh.nphrl.labplatform.jobs.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.LabPlatformApplication;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;

/**
 * Shared by the two start-up tests of the purge's switch (Amendment 18; review of M2-U3, round 1):
 * {@code PurgeSwitchStartupIT} (refused starts of {@code dev} and {@code demo}, through the stand-in for their
 * configuration files) and {@code PurgeSwitchDeploymentStartupIT} (refused starts with no profile, with {@code ci,test}
 * and with no profile under lazy initialisation; and one allowed start in exactly {@code ci} under lazy
 * initialisation, which does not use {@link #refusal} or {@link #assertRefused}). It builds the application, runs a
 * start that must be refused, and checks the refusal; it starts nothing itself and names no profile: each test writes
 * its own profile argument directly in its {@code run(...)} call, where {@code DotEnvStandInScanTest} reads it.
 */
final class PurgeSwitchStarts {

    private PurgeSwitchStarts() {}

    /** The application, without a shutdown hook, keeping the environment of its start in {@code environment}. */
    static SpringApplication application(AtomicReference<ConfigurableEnvironment> environment) {
        SpringApplication application = new SpringApplication(LabPlatformApplication.class);
        application.setRegisterShutdownHook(false);
        // A refused start returns no context, so its environment is kept here for the checks on it.
        application.addInitializers(context -> environment.set(context.getEnvironment()));
        return application;
    }

    /**
     * Runs a start that must be refused and returns its failure. If the start succeeds after all (as it would under a
     * planted fault), the context is closed first and the test then fails: no started application is left running.
     */
    static Throwable refusal(Supplier<ConfigurableApplicationContext> start) {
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

    /**
     * The guard's refusal is in the cause chain; the captured output holds Spring Boot's report, its description line
     * followed by {@link PurgeSwitchGuard#SWITCH_REFUSED} and its action line followed by
     * {@link PurgeSwitchGuard#SWITCH_REFUSED_ACTION}; and no WARN of an allowed start was logged.
     */
    static void assertRefused(Throwable failure, String logged) {
        assertThat(failure).as("the start failed").isNotNull();
        List<Throwable> causes = new ArrayList<>();
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            causes.add(cause);
        }
        assertThat(causes).anyMatch(PurgeSwitchRefusedException.class::isInstance);

        List<String> lines = logged.lines().toList();
        assertThat(lines).contains("APPLICATION FAILED TO START");
        assertThat(lines)
                .as("the report's description and action")
                .containsSequence(
                        "Description:",
                        "",
                        PurgeSwitchGuard.SWITCH_REFUSED,
                        "",
                        "Action:",
                        "",
                        PurgeSwitchGuard.SWITCH_REFUSED_ACTION);
        assertThat(logged).doesNotContain(PurgeSwitchGuard.PURGE_SWITCHED_OFF_WARNING);
    }
}
