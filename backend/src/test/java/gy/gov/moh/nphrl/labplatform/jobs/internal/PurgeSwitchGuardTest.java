package gy.gov.moh.nphrl.labplatform.jobs.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Constructor;
import java.lang.reflect.Parameter;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Lazy;
import org.springframework.mock.env.MockEnvironment;

/**
 * The purge's switch (main-application plan, Amendment 18, D214): {@link PurgeSwitchGuard} with a
 * {@link MockEnvironment}, no context, output captured. A {@code MockEnvironment} holds no system properties, so the
 * {@code test} profile that Surefire sets does not reach it: each case names its own active profiles.
 *
 * <ul>
 *   <li>With {@code -}, exactly {@code {test}} and exactly {@code {ci}} start with one WARN line (the case moved here
 *       from {@code JobMaintenanceIT}, since the WARN moved), and every other set is refused with the fixed message
 *       and no WARN line: none, {@code dev}, {@code demo}, mixed sets, an explicit {@code default}, a made-up name, and
 *       {@code test} as the default profile only.
 *   <li>With the default cron or a valid cron that never fires, no set is refused and nothing is logged.
 *   <li>The guard also reads the schedule's own placeholder, not only the bound record.
 *   <li>The failure analyzer gives the fixed description and action, found through a bean-creation wrapper.
 *   <li>The guard cannot be skipped by lazy initialisation, by each of two means on its own (review of M2-U3, round 1):
 *       it is {@code @Lazy(false)}, and {@link JobMaintenance} takes it in its only constructor.
 *       {@code PurgeSwitchDeploymentStartupIT} shows the two together at a real start.
 * </ul>
 */
@ExtendWith(OutputCaptureExtension.class)
class PurgeSwitchGuardTest {

    /** A valid cron that fires only on 29 February: not refused (a documented warning, Amendment 18 (c)). */
    static final String NEVER_DURING_A_TEST_RUN = "0 0 0 29 2 *";

    /** The sets of active profiles that may switch the purge off. */
    static final List<String[]> ALLOWED = List.of(new String[] {"test"}, new String[] {"ci"});

    /** Every other set: refused with {@code -}. */
    static final List<String[]> REFUSED = List.of(
            new String[] {},
            new String[] {"dev"},
            new String[] {"demo"},
            new String[] {"dev", "test"},
            new String[] {"ci", "test"},
            new String[] {"test", "ci"},
            new String[] {"demo", "test"},
            new String[] {"ci", "dev"},
            new String[] {"default"},
            new String[] {"prod"});

    @Test
    void switchedOffInExactlyTestOrExactlyCiTheStartGoesOnWithOneWarnLine(CapturedOutput output) {
        for (String[] profiles : ALLOWED) {
            int start = output.getAll().length();

            assertThatCode(() -> new PurgeSwitchGuard(withPurgeCron("-"), environment(profiles)))
                    .as(String.join(",", profiles))
                    .doesNotThrowAnyException();

            List<String> announced = output.getAll()
                    .substring(start)
                    .lines()
                    .filter(line -> line.contains(PurgeSwitchGuard.PURGE_SWITCHED_OFF_WARNING))
                    .toList();
            assertThat(announced)
                    .as(String.join(",", profiles))
                    .singleElement()
                    .satisfies(line -> assertThat(line).contains("WARN"));
        }
    }

    @Test
    void switchedOffInAnyOtherSetOfProfilesTheStartIsRefusedWithoutAWarnLine(CapturedOutput output) {
        for (String[] profiles : REFUSED) {
            assertRefusedWithoutWarning(output, withPurgeCron("-"), environment(profiles), String.join(",", profiles));
        }
    }

    /** A profile that is only the default is not active: {@code test} as the default profile does not allow it. */
    @Test
    void testAsTheDefaultProfileOnlyIsRefused(CapturedOutput output) {
        MockEnvironment environment = testAsTheDefaultOnly();
        assertThat(environment.getActiveProfiles()).isEmpty();

        assertRefusedWithoutWarning(output, withPurgeCron("-"), environment, "test as the default only");
    }

    /**
     * Amendment 15's purge and the moved case of {@code JobMaintenanceIT}: a scheduled purge (the default cron, or a
     * valid cron that never fires) is neither refused nor announced, whatever the profiles.
     */
    @Test
    void aScheduledPurgeIsNeverRefusedAndLogsNothing(CapturedOutput output) {
        Map<String, MockEnvironment> everySet = new LinkedHashMap<>();
        for (String[] profiles : ALLOWED) {
            everySet.put(String.join(",", profiles), environment(profiles));
        }
        for (String[] profiles : REFUSED) {
            everySet.put(String.join(",", profiles), environment(profiles));
        }
        everySet.put("test as the default only", testAsTheDefaultOnly());
        for (String cron : new String[] {JobsProperties.DEFAULT_PURGE_CRON, NEVER_DURING_A_TEST_RUN}) {
            everySet.forEach((description, environment) -> {
                int start = output.getAll().length();

                assertThatCode(() -> new PurgeSwitchGuard(withPurgeCron(cron), environment))
                        .as("%s in %s", cron, description)
                        .doesNotThrowAnyException();

                assertThat(output.getAll().substring(start))
                        .as("%s in %s", cron, description)
                        .doesNotContain(PurgeSwitchGuard.PURGE_SWITCHED_OFF_WARNING);
            });
        }
    }

    /** The guard reads what the scheduler reads: the schedule's placeholder, not only the bound record. */
    @Test
    void thePlaceholderResolvedToOffIsRefusedEvenWithTheRecordAtItsDefault(CapturedOutput output) {
        MockEnvironment environment = environment(new String[] {"dev"});
        environment.setProperty("labplatform.jobs.purge-cron", "-");
        JobsProperties defaults = withPurgeCron(null);
        assertThat(defaults.purgeCron()).isEqualTo(JobsProperties.DEFAULT_PURGE_CRON);
        assertThat(environment.resolvePlaceholders(JobMaintenance.PURGE_SCHEDULE))
                .isEqualTo("-");

        assertRefusedWithoutWarning(output, defaults, environment, "placeholder in dev");
    }

    /** The schedule's placeholder is the setting with the record's default, as the scheduler reads it. */
    @Test
    void theScheduleIsTheSettingWithTheRecordsDefault() {
        assertThat(JobMaintenance.PURGE_SCHEDULE).isEqualTo("${labplatform.jobs.purge-cron:0 30 3 * * *}");
        assertThat(new MockEnvironment().resolvePlaceholders(JobMaintenance.PURGE_SCHEDULE))
                .isEqualTo(JobsProperties.DEFAULT_PURGE_CRON);
    }

    @Test
    void theFailureAnalyzerGivesTheFixedDescriptionAndActionFromTheCauseChain() {
        PurgeSwitchRefusedException refusal = new PurgeSwitchRefusedException();
        assertThat(refusal.getMessage())
                .isEqualTo(PurgeSwitchGuard.SWITCH_REFUSED + " " + PurgeSwitchGuard.SWITCH_REFUSED_ACTION);

        // As the context reports a refusal from a constructor: wrapped in a bean-creation exception.
        BeanCreationException failure =
                new BeanCreationException("purgeSwitchGuard", "Failed to instantiate the guard", refusal);
        FailureAnalysis analysis = new PurgeSwitchRefusedFailureAnalyzer().analyze(failure);

        assertThat(analysis).isNotNull();
        assertThat(analysis.getDescription()).isEqualTo(PurgeSwitchGuard.SWITCH_REFUSED);
        assertThat(analysis.getAction()).isEqualTo(PurgeSwitchGuard.SWITCH_REFUSED_ACTION);
        assertThat(analysis.getCause()).isSameAs(refusal);
        assertThat(analysis.getDescription()).doesNotContain(PurgeSwitchGuard.PURGE_SWITCHED_OFF_WARNING);
        assertThat(analysis.getAction()).doesNotContain(PurgeSwitchGuard.PURGE_SWITCHED_OFF_WARNING);
        assertThat(new PurgeSwitchRefusedFailureAnalyzer().analyze(new IllegalStateException("another failure")))
                .as("another failure is not this analyzer's")
                .isNull();
    }

    /**
     * The first means: a bean definition whose laziness is set is left alone by Spring Boot's lazy initialisation, so
     * the guard is created at every start.
     */
    @Test
    void theGuardIsNeverLazy() {
        Lazy lazy = PurgeSwitchGuard.class.getAnnotation(Lazy.class);
        assertThat(lazy).as("@Lazy on the guard").isNotNull();
        assertThat(lazy.value()).as("@Lazy(false)").isFalse();
    }

    /**
     * The second means: the purge cannot be built without the guard. {@code JobMaintenance} has a {@code @Scheduled}
     * method, so Spring Boot keeps it eager under lazy initialisation, and its one constructor takes the guard.
     */
    @Test
    void thePurgeTakesTheGuardInItsOnlyConstructor() {
        Constructor<?>[] constructors = JobMaintenance.class.getDeclaredConstructors();
        assertThat(constructors).hasSize(1);
        Parameter[] parameters = constructors[0].getParameters();
        List<Parameter> guards = Arrays.stream(parameters)
                .filter(parameter -> parameter.getType().equals(PurgeSwitchGuard.class))
                .toList();
        assertThat(guards).as("a PurgeSwitchGuard parameter").hasSize(1);
        // A lazy parameter would be a proxy: the guard would then not be created with the purge.
        assertThat(guards.getFirst().isAnnotationPresent(Lazy.class))
                .as("@Lazy on the parameter")
                .isFalse();
    }

    @Test
    void theTextsAreFixed() {
        assertThat(PurgeSwitchGuard.SWITCH_REFUSED)
                .isEqualTo("labplatform.jobs.purge-cron=- is allowed only in the test profile or the ci profile, each"
                        + " alone: done and given-up background jobs would be kept without limit.");
        assertThat(PurgeSwitchGuard.SWITCH_REFUSED_ACTION)
                .isEqualTo("Remove labplatform.jobs.purge-cron (LABPLATFORM_JOBS_PURGECRON) so that the purge runs"
                        + " daily at 03:30 Guyana time, or set it to another cron expression.");
        assertThat(PurgeSwitchGuard.PURGE_SWITCHED_OFF_WARNING)
                .isEqualTo("The daily purge of finished background jobs is switched off"
                        + " (labplatform.jobs.purge-cron=-)");
    }

    // ---- helpers ----

    private static void assertRefusedWithoutWarning(
            CapturedOutput output, JobsProperties properties, MockEnvironment environment, String description) {
        int start = output.getAll().length();

        assertThatThrownBy(() -> new PurgeSwitchGuard(properties, environment))
                .as(description)
                .isExactlyInstanceOf(PurgeSwitchRefusedException.class)
                .hasMessage(PurgeSwitchGuard.SWITCH_REFUSED + " " + PurgeSwitchGuard.SWITCH_REFUSED_ACTION);

        assertThat(output.getAll().substring(start))
                .as(description)
                .doesNotContain(PurgeSwitchGuard.PURGE_SWITCHED_OFF_WARNING);
    }

    /** No active profile, and {@code test} as the default profile only. */
    private static MockEnvironment testAsTheDefaultOnly() {
        MockEnvironment environment = new MockEnvironment();
        environment.setDefaultProfiles("test");
        return environment;
    }

    /** An environment whose active profiles are exactly {@code profiles}. */
    private static MockEnvironment environment(String[] profiles) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profiles);
        return environment;
    }

    /** The settings with every default but {@code purge-cron} ({@code null} for its default). */
    private static JobsProperties withPurgeCron(String cron) {
        return new JobsProperties(Duration.ofMinutes(5), 5, 10, null, null, null, null, cron);
    }
}
