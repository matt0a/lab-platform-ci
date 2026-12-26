package gy.gov.moh.nphrl.labplatform.retention.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import gy.gov.moh.nphrl.labplatform.retention.RetentionPeriods;
import gy.gov.moh.nphrl.labplatform.shared.RetentionPeriod;
import gy.gov.moh.nphrl.labplatform.shared.RetentionPurged;
import gy.gov.moh.nphrl.labplatform.shared.RetentionSource;
import gy.gov.moh.nphrl.labplatform.shared.RetentionTarget;
import gy.gov.moh.nphrl.labplatform.testsupport.MainOutput;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * The retention module's start (main-application plan, section 5d, part (g), "Where a target's period comes from"; step
 * M4.16a): real starts of a small application made of the retention module's own classes, a test-only target named
 * {@value #PLANTED}, a mocked {@link JdbcClient} (its advisory lock always granted) and a mocked transaction manager, so
 * no database is needed; Spring Boot's failure analyzers report a refused start as they do for the application.
 *
 * <ul>
 *   <li>With no period for {@value #PLANTED}, the start is refused with {@link RetentionJob#NO_PERIOD} (naming the
 *       target's code) in the "APPLICATION FAILED TO START" report.
 *   <li>The same application with a {@code @TestConfiguration} {@link RetentionPeriods} bean, {@code @Primary}, that
 *       supplies {@value #PLANTED}'s period and otherwise asks {@link RetentionProperties} starts; its job then purges
 *       that target and publishes its record, the {@link RetentionPurged} event. The transaction manager is mocked, so
 *       no audit row is written here: the row a test-only target's purge becomes, on the database and through the same
 *       seam, is {@code RetentionJobIT}'s ({@code eachTargetRemovesOnlyRowsOlderThanItsCutoffAndWritesOneRowAlsoWithZero}).
 *   <li>{@code labplatform.retention.projection-acks=P91D} is refused, and the start's whole output and every message
 *       of the failure's chain are free of the value.
 *   <li>{@code labplatform.retention.cron=-} with no active profile is refused by the switch guard, with its report.
 *   <li>A target whose name is not a kebab-case code, or is longer than 64 characters, is refused with the report
 *       naming its class and never the name; two targets with one name are refused with {@link RetentionJob#NAME_TWICE}.
 *   <li>Each case runs eagerly and under {@code spring.main.lazy-initialization=true}.
 *   <li>Main code has exactly one {@link RetentionPeriods} implementation, {@link RetentionProperties} (an ArchUnit
 *       line), and no main-code method returns that type (a lambda-made second one would need such a method).
 * </ul>
 *
 * <p>No profile name and no configuration name is given ({@code DotEnvStandInScanTest} allows neither here): the
 * {@code test} profile Failsafe sets stays active (the switch case alone empties it), and the configuration files load
 * as for every test start. Their retention settings are only {@code application-test.yaml}'s {@code cron: "-"}, which
 * every other start overrides with a schedule that never fires during a run ({@value #NEVER_DURING_A_TEST_RUN}; the
 * {@code test} profile exempts it from the rare-schedule refusal); the keeping times are the record's defaults unless a
 * case sets one.
 */
@ExtendWith(OutputCaptureExtension.class)
class RetentionStartIT {

    /** The test-only target's name. */
    static final String PLANTED = "planted-target";

    /** How many rows the planted target says it removed. */
    static final long PLANTED_ROWS = 3;

    /** A valid schedule that fires only on 29 February: never during a run. */
    static final String NEVER_DURING_A_TEST_RUN = "0 0 0 29 2 *";

    /** The value of the refused setting; it must appear nowhere in the output. */
    static final String REFUSED_VALUE = "P91D";

    // ==== The refused start: a target with no period ====

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aTargetWithoutAPeriodRefusesTheStart(boolean lazy, CapturedOutput output) {
        int start = output.getAll().length();

        Throwable failure = refusal(() -> run(lazy, RetentionOnly.class));

        assertThat(causes(failure)).anyMatch(RetentionStartRefusedException.class::isInstance);
        List<String> lines = output.getAll().substring(start).lines().toList();
        assertThat(lines).contains("APPLICATION FAILED TO START");
        assertThat(lines)
                .as("the report's description and action")
                .containsSequence(
                        "Description:",
                        "",
                        String.format(RetentionJob.NO_PERIOD, PLANTED),
                        "",
                        "Action:",
                        "",
                        RetentionJob.NO_PERIOD_ACTION);
    }

    // ==== The same start with the test seam ====

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theTestSeamSuppliesThePeriodAndTheJobPurgesTheTargetAndPublishesItsRecord(boolean lazy) {
        try (ConfigurableApplicationContext context = run(lazy, RetentionOnly.class, PlantedPeriod.class)) {
            PlantedTarget target = context.getBean(PlantedTarget.class);
            Published published = context.getBean(Published.class);

            List<RetentionJob.TargetRun> runs =
                    context.getBean(RetentionJob.class).run();

            assertThat(runs)
                    .containsExactly(new RetentionJob.TargetRun(PLANTED, RetentionJob.Outcome.PURGED, PLANTED_ROWS));
            assertThat(target.cutoffs).hasSize(1);
            assertThat(published.events).singleElement().satisfies(event -> {
                assertThat(event.target()).isEqualTo(PLANTED);
                assertThat(event.rows()).isEqualTo(PLANTED_ROWS);
                assertThat(event.origin()).isEqualTo(RetentionSource.RETENTION);
                assertThat(event.cutoff()).isEqualTo(target.cutoffs.getFirst());
                assertThat(Duration.between(event.cutoff(), event.occurredAt()))
                        .as("P7D in Guyana time, which has no daylight saving")
                        .isEqualTo(Duration.ofDays(7));
            });
        }
    }

    // ==== A value out of its limits ====

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aPeriodOutOfItsLimitsRefusesTheStartWithoutRepeatingTheValue(boolean lazy, CapturedOutput output) {
        int start = output.getAll().length();

        Throwable failure = refusal(() -> run(
                lazy,
                List.of("--labplatform.retention.projection-acks=" + REFUSED_VALUE),
                RetentionOnly.class,
                PlantedPeriod.class));

        String logged = output.getAll().substring(start);
        assertThat(logged).contains("APPLICATION FAILED TO START");
        assertThat(logged.contains(REFUSED_VALUE))
                .as("the value in the start's output")
                .isFalse();
        assertThat(logged).contains(RetentionProperties.INVALID_PROJECTION_ACKS);
        for (Throwable cause : causes(failure)) {
            assertThat(String.valueOf(cause.getMessage()).contains(REFUSED_VALUE))
                    .as("the value in a message of %s", cause.getClass().getSimpleName())
                    .isFalse();
        }
    }

    // ==== The switch through a real start (code review of unit M4-C1c, finding 6; privacy review, note 9) ====

    /**
     * {@code -} with no active profile (the empty argument overrides the {@code test} profile Failsafe sets), eagerly
     * and under lazy initialisation: the switch guard refuses the start, and the report carries its fixed description
     * and action. This also pins {@code ENVIRONMENT.md}'s claim that lazy initialisation does not postpone the check.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theSwitchWithNoProfileRefusesTheStart(boolean lazy, CapturedOutput output) {
        int start = output.getAll().length();

        Throwable failure = refusal(() -> start(
                List.of(
                        "--spring.profiles.active=",
                        "--labplatform.retention.cron=" + RetentionProperties.CRON_DISABLED,
                        "--spring.main.lazy-initialization=" + lazy),
                RetentionOnly.class,
                PlantedPeriod.class));

        assertThat(causes(failure)).anyMatch(RetentionStartRefusedException.class::isInstance);
        assertThat(output.getAll().substring(start).lines().toList())
                .containsSequence(
                        "Description:",
                        "",
                        RetentionSwitchGuard.SWITCH_REFUSED,
                        "",
                        "Action:",
                        "",
                        RetentionSwitchGuard.SWITCH_REFUSED_ACTION);
    }

    // ==== The start's refusals of a bad or doubled name (code review of unit M4-C1c, finding 2; decision D-3) ====

    /** A name that is not a kebab-case code: the report names the target's class, never the name. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aTargetWhoseNameIsNotACodeRefusesTheStartNamingItsClass(boolean lazy, CapturedOutput output) {
        assertNameRefused(
                lazy,
                output,
                BadlyNamed.class,
                String.format(RetentionJob.NAME_NOT_A_CODE, BadlyNamedTarget.class.getSimpleName()),
                BadlyNamedTarget.NAME);
    }

    /** A kebab-case name of 65 characters (the limit is 64): refused, the name not printed. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aTargetWhoseNameIsTooLongRefusesTheStart(boolean lazy, CapturedOutput output) {
        assertThat(LongNamedTarget.NAME).hasSize(65).matches("[a-z][a-z0-9]*(-[a-z0-9]+)*");
        assertNameRefused(
                lazy,
                output,
                LongNamed.class,
                String.format(RetentionJob.NAME_NOT_A_CODE, LongNamedTarget.class.getSimpleName()),
                LongNamedTarget.NAME);
    }

    /** Two targets with one name: refused with {@link RetentionJob#NAME_TWICE}, which names the code (a fixed one). */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void twoTargetsWithOneNameRefuseTheStart(boolean lazy, CapturedOutput output) {
        assertNameRefused(lazy, output, Twin.class, String.format(RetentionJob.NAME_TWICE, PLANTED), null);
    }

    // ==== One implementation in main code ====

    @Test
    void mainCodeHasExactlyOneRetentionPeriodsImplementation() {
        JavaClasses main = MainOutput.importAll();

        List<String> implementations = main.stream()
                .filter(type -> !type.isInterface() && type.isAssignableTo(RetentionPeriods.class))
                .map(JavaClass::getName)
                .toList();
        List<String> returning = main.stream()
                .flatMap(type -> type.getMethods().stream())
                .filter(method -> method.getRawReturnType().isEquivalentTo(RetentionPeriods.class))
                .map(method -> method.getFullName())
                .toList();

        assertThat(implementations).containsExactly(RetentionProperties.class.getName());
        assertThat(returning)
                .as("main-code methods that return a RetentionPeriods")
                .isEmpty();
    }

    // ==== The small application ====

    /** The retention module's own classes, the planted target and the two mocks; no database, no web server. */
    @TestConfiguration(proxyBeanMethods = false)
    @Import({RetentionConfiguration.class, RetentionSwitchGuard.class, RetentionJob.class})
    static class RetentionOnly {

        @Bean
        PlantedTarget plantedTarget() {
            return new PlantedTarget();
        }

        @Bean
        Published published() {
            return new Published();
        }

        /** Answers the advisory lock with "granted"; the job runs no other SQL. */
        @Bean
        JdbcClient jdbcClient() {
            JdbcClient jdbc = mock(JdbcClient.class);
            JdbcClient.StatementSpec statement = mock(JdbcClient.StatementSpec.class, RETURNS_SELF);
            @SuppressWarnings("unchecked")
            JdbcClient.MappedQuerySpec<Boolean> granted = mock(JdbcClient.MappedQuerySpec.class);
            when(jdbc.sql(anyString())).thenReturn(statement);
            doReturn(granted).when(statement).query(Boolean.class);
            when(granted.single()).thenReturn(Boolean.TRUE);
            return jdbc;
        }

        @Bean
        PlatformTransactionManager transactionManager() {
            return mock(PlatformTransactionManager.class);
        }
    }

    /** The test seam: {@value #PLANTED}'s period, every other name from the settings. */
    @TestConfiguration(proxyBeanMethods = false)
    static class PlantedPeriod {

        @Bean
        @Primary
        RetentionPeriods plantedPeriods(RetentionProperties properties) {
            return name ->
                    PLANTED.equals(name) ? Optional.of(RetentionPeriod.parse("P7D")) : properties.periodFor(name);
        }
    }

    /** A test-only target: records each cutoff it is given and says it removed {@link #PLANTED_ROWS}. */
    static final class PlantedTarget implements RetentionTarget {

        final List<Instant> cutoffs = new CopyOnWriteArrayList<>();

        @Override
        public String name() {
            return PLANTED;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            cutoffs.add(cutoff);
            return PLANTED_ROWS;
        }
    }

    /** Collects the {@link RetentionPurged} events the job publishes. */
    public static final class Published {

        final List<RetentionPurged> events = new CopyOnWriteArrayList<>();

        @EventListener
        public void on(RetentionPurged event) {
            events.add(event);
        }
    }

    /** A target named with upper case and an underscore: not a kebab-case code. */
    static final class BadlyNamedTarget implements RetentionTarget {

        static final String NAME = "Badly_Named_Marker";

        @Override
        public String name() {
            return NAME;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return 0;
        }
    }

    /** A target whose kebab-case name has 65 characters. */
    static final class LongNamedTarget implements RetentionTarget {

        static final String NAME = "long-" + "x".repeat(60);

        @Override
        public String name() {
            return NAME;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return 0;
        }
    }

    /** A second target named {@value #PLANTED}. */
    static final class TwinTarget implements RetentionTarget {

        @Override
        public String name() {
            return PLANTED;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return 0;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class BadlyNamed {

        @Bean
        BadlyNamedTarget badlyNamedTarget() {
            return new BadlyNamedTarget();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class LongNamed {

        @Bean
        LongNamedTarget longNamedTarget() {
            return new LongNamedTarget();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Twin {

        @Bean
        TwinTarget twinTarget() {
            return new TwinTarget();
        }
    }

    // ==== Helpers ====

    /**
     * Starts {@link RetentionOnly} with the seam and {@code extra}'s target, which the start must refuse with
     * {@code description} and {@link RetentionJob#NAME_ACTION}; {@code unprinted}, when given, appears nowhere in the
     * output or in a message of the failure's chain.
     */
    private static void assertNameRefused(
            boolean lazy, CapturedOutput output, Class<?> extra, String description, String unprinted) {
        int start = output.getAll().length();

        Throwable failure = refusal(() -> run(lazy, RetentionOnly.class, PlantedPeriod.class, extra));

        String logged = output.getAll().substring(start);
        assertThat(causes(failure)).anyMatch(RetentionStartRefusedException.class::isInstance);
        assertThat(logged.lines().toList())
                .containsSequence("Description:", "", description, "", "Action:", "", RetentionJob.NAME_ACTION);
        if (unprinted != null) {
            assertThat(logged.contains(unprinted)).as("the name in the output").isFalse();
            for (Throwable cause : causes(failure)) {
                assertThat(String.valueOf(cause.getMessage()).contains(unprinted))
                        .as("the name in a message of %s", cause.getClass().getSimpleName())
                        .isFalse();
            }
        }
    }

    private static ConfigurableApplicationContext run(boolean lazy, Class<?>... sources) {
        return run(lazy, List.of(), sources);
    }

    /** A start with the schedule that never fires during a run, lazily or not, and {@code extra} arguments. */
    private static ConfigurableApplicationContext run(boolean lazy, List<String> extra, Class<?>... sources) {
        List<String> arguments = new ArrayList<>(List.of(
                "--labplatform.retention.cron=" + NEVER_DURING_A_TEST_RUN,
                "--spring.main.lazy-initialization=" + lazy));
        arguments.addAll(extra);
        return start(arguments, sources);
    }

    /** A start with exactly these arguments (no schedule added: an argument given twice would be joined). */
    private static ConfigurableApplicationContext start(List<String> arguments, Class<?>... sources) {
        SpringApplication application = new SpringApplication(sources);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setRegisterShutdownHook(false);
        return application.run(arguments.toArray(String[]::new));
    }

    /** Runs a start that must be refused and returns its failure; a start that succeeds is closed and fails the test. */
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

    private static List<Throwable> causes(Throwable failure) {
        List<Throwable> causes = new ArrayList<>();
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            causes.add(cause);
        }
        return causes;
    }
}
