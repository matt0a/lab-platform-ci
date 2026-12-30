package gy.gov.moh.nphrl.labplatform.seed.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory;
import gy.gov.moh.nphrl.labplatform.shared.BoundedLockWaits;
import gy.gov.moh.nphrl.labplatform.shared.EntryProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.LazyInitializationBeanFactoryPostProcessor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Flag, profile and anchor gating of the synthetic seed (plan S1.9/S1.10):
 *
 * <ul>
 *   <li>without {@code labplatform.seed.enabled=true} no seed bean exists at all;
 *   <li>with it, the runner refuses at construction (so startup fails before the server serves) unless the dev, demo
 *       or ci profile is active and prod is not;
 *   <li>{@code reset} is allowed only in dev and ci (throwaway databases), never in demo;
 *   <li>the anchor defaults to today in America/Guyana (injectable clock) and can be set explicitly;
 *   <li>the demo profile requires an explicit anchor (its database is never reset, so "today" would freeze on the
 *       day the data was first loaded);
 *   <li>an anchor that is not an ISO date is refused with a fixed message that does not repeat the value;
 *   <li>an anchor after today in Guyana is refused in every profile (S2.14: a seed runs on or after its anchor day);
 *   <li>lazy initialisation does not postpone the refusals (plan Amendment 21, step M2.8b): with Spring Boot's
 *       lazy-initialisation post-processor added to the context, as {@code SpringApplication} adds it for
 *       {@code spring.main.lazy-initialization=true}, the refusals still fail the context, and an allowed seed's
 *       runner is still created with the other singletons. Each of the two means is pinned on its own. These contexts
 *       never publish {@code ApplicationReadyEvent}, so with both means removed the runner would never be created
 *       here and the refused cases would pass silently: that is what the lazy cases catch.
 * </ul>
 */
class SyntheticSeedGatingTest {

    /** 2026-12-01 02:00 UTC is still 30 November (22:00) in Guyana. */
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-01T02:00:00Z"), ZoneOffset.UTC);

    private static final LocalDate GUYANA_TODAY = LocalDate.parse("2026-11-30");

    private final ApplicationContextRunner contexts = new ApplicationContextRunner()
            .withBean(JdbcClient.class, () -> mock(JdbcClient.class))
            .withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class))
            .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
            .withBean(QcConfigDirectory.class, () -> mock(QcConfigDirectory.class))
            .withBean(Clock.class, () -> CLOCK)
            .withBean(BoundedLockWaits.class, () -> mock(BoundedLockWaits.class))
            .withBean(EntryProperties.class, () -> new EntryProperties(null))
            .withUserConfiguration(SyntheticSeedRunner.class, SyntheticSeeder.class, SeedJdbc.class, QcSeed.class);

    /** Lazy initialisation as {@code SpringApplication} applies it for {@code spring.main.lazy-initialization=true}. */
    private static ApplicationContextRunner lazily(ApplicationContextRunner runner) {
        return runner.withInitializer(
                context -> context.addBeanFactoryPostProcessor(new LazyInitializationBeanFactoryPostProcessor()));
    }

    private static ApplicationContextRunner inProfiles(ApplicationContextRunner runner, String... profiles) {
        return runner.withInitializer(context -> context.getEnvironment().setActiveProfiles(profiles));
    }

    // ---- the flag ----

    @Test
    void withoutTheFlagNoSeedBeanExists() {
        inProfiles(contexts, "dev")
                .run(context -> assertThat(context)
                        .hasNotFailed()
                        .doesNotHaveBean(SyntheticSeedRunner.class)
                        .doesNotHaveBean(SyntheticSeeder.class)
                        .doesNotHaveBean(SeedJdbc.class)
                        .doesNotHaveBean(QcSeed.class));
    }

    @Test
    void withTheFlagFalseNoSeedBeanExists() {
        inProfiles(contexts, "dev")
                .withPropertyValues("labplatform.seed.enabled=false", "labplatform.seed.reset=true")
                .run(context -> assertThat(context)
                        .hasNotFailed()
                        .doesNotHaveBean(SyntheticSeedRunner.class)
                        .doesNotHaveBean(SyntheticSeeder.class)
                        .doesNotHaveBean(SeedJdbc.class)
                        .doesNotHaveBean(QcSeed.class));
    }

    @Test
    void withTheFlagInTheCiProfileTheSeedBeansExist() {
        inProfiles(contexts, "ci")
                .withPropertyValues("labplatform.seed.enabled=true")
                .run(context -> {
                    assertThat(context)
                            .hasNotFailed()
                            .hasSingleBean(SyntheticSeedRunner.class)
                            .hasSingleBean(SyntheticSeeder.class)
                            .hasSingleBean(SeedJdbc.class)
                            .hasSingleBean(QcSeed.class);
                    SyntheticSeedProperties properties = context.getBean(SyntheticSeedProperties.class);
                    assertThat(properties.anchor()).isNull();
                    assertThat(properties.reset()).isFalse();
                    assertThat(context.getBean(SyntheticSeedRunner.class).anchor())
                            .isEqualTo(GUYANA_TODAY);
                });
    }

    @Test
    void theAnchorAndResetCanBeSet() {
        inProfiles(contexts, "dev")
                .withPropertyValues(
                        "labplatform.seed.enabled=true",
                        "labplatform.seed.anchor=2026-11-27",
                        "labplatform.seed.reset=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SyntheticSeedProperties properties = context.getBean(SyntheticSeedProperties.class);
                    assertThat(properties.anchor()).isEqualTo("2026-11-27");
                    assertThat(properties.reset()).isTrue();
                    assertThat(context.getBean(SyntheticSeedRunner.class).anchor())
                            .isEqualTo(LocalDate.parse("2026-11-27"));
                });
    }

    // ---- profiles: refused at construction, so the context (and startup) fails ----

    @Test
    void theContextFailsWithTheFlagOutsideTheSeedProfiles() {
        inProfiles(contexts, "test")
                .withPropertyValues("labplatform.seed.enabled=true")
                .run(context -> assertThat(context)
                        .hasFailed()
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(SeedRefusedException.class)
                        .hasMessage(SyntheticSeedRunner.WRONG_PROFILE));
    }

    @Test
    void theContextFailsWithResetInTheDemoProfile() {
        inProfiles(contexts, "demo")
                .withPropertyValues("labplatform.seed.enabled=true", "labplatform.seed.reset=true")
                .run(context -> assertThat(context)
                        .hasFailed()
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(SeedRefusedException.class)
                        .hasMessage(SyntheticSeedRunner.RESET_REFUSED));
    }

    // ---- lazy initialisation does not postpone the refusals ----

    @Test
    void underLazyInitialisationTheContextStillFailsWithTheFlagOutsideTheSeedProfiles() {
        lazily(inProfiles(contexts, "test"))
                .withPropertyValues("labplatform.seed.enabled=true")
                .run(context -> assertThat(context)
                        .hasFailed()
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(SeedRefusedException.class)
                        .hasMessage(SyntheticSeedRunner.WRONG_PROFILE));
    }

    @Test
    void underLazyInitialisationTheContextStillFailsInTheDemoProfileWithoutAnAnchor() {
        lazily(inProfiles(contexts, "demo"))
                .withPropertyValues("labplatform.seed.enabled=true")
                .run(context -> assertThat(context)
                        .hasFailed()
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(SeedRefusedException.class)
                        .hasMessage(SyntheticSeedRunner.DEMO_ANCHOR_REQUIRED));
    }

    /**
     * The positive control: an allowed seed under lazy initialisation; the runner's singleton exists once the context
     * is refreshed (a bean definition alone, which a lazy bean that was never created also has, would not do).
     */
    @Test
    void underLazyInitialisationAnAllowedSeedsRunnerIsStillCreatedDuringSingletonPreInstantiation() {
        lazily(inProfiles(contexts, "ci"))
                .withPropertyValues("labplatform.seed.enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    String[] names = context.getBeanNamesForType(SyntheticSeedRunner.class);
                    assertThat(names).as("the runner's bean definition").hasSize(1);
                    assertThat(context.getSourceApplicationContext()
                                    .getBeanFactory()
                                    .containsSingleton(names[0]))
                            .as("the runner was created, not only defined")
                            .isTrue();
                });
    }

    /**
     * The callback runs the checks again, not nothing (Amendment 21, suggestion 4): the runner holds the environment
     * itself and the callback reads it afresh, so an environment whose active profiles change after the constructor
     * (through {@code ConfigurableEnvironment.setActiveProfiles}, no seam of the class) is refused by the callback. An
     * empty callback would fail this test.
     */
    @Test
    void theCallbackChecksTheProfileAgainAndRefusesOneThatNoLongerAllowsTheSeed() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("dev");
        SyntheticSeedRunner runner = new SyntheticSeedRunner(
                mock(SyntheticSeeder.class),
                new SyntheticSeedProperties(true, "2026-11-16", false),
                environment,
                CLOCK);

        assertThatCode(runner::afterSingletonsInstantiated).doesNotThrowAnyException();
        environment.setActiveProfiles("prod");
        assertThatThrownBy(runner::afterSingletonsInstantiated)
                .isInstanceOf(SeedRefusedException.class)
                .hasMessage(SyntheticSeedRunner.WRONG_PROFILE);
    }

    /** The first means: a bean definition whose laziness is set is left alone by Spring Boot's lazy initialisation. */
    @Test
    void theRunnerIsNeverLazy() {
        Lazy lazy = SyntheticSeedRunner.class.getAnnotation(Lazy.class);
        assertThat(lazy).as("@Lazy on the runner").isNotNull();
        assertThat(lazy.value()).as("@Lazy(false)").isFalse();
    }

    /** The second means: Spring Boot keeps every bean of this type eager under lazy initialisation. */
    @Test
    void theRunnerIsASmartInitializingSingleton() {
        assertThat(SmartInitializingSingleton.class.isAssignableFrom(SyntheticSeedRunner.class))
                .as("SyntheticSeedRunner implements SmartInitializingSingleton")
                .isTrue();
    }

    // ---- demo needs a fixed anchor (a demo database is never reset, so "today" would freeze on the load day) ----

    @Test
    void theContextFailsInTheDemoProfileWithoutAnAnchor() {
        inProfiles(contexts, "demo")
                .withPropertyValues("labplatform.seed.enabled=true")
                .run(context -> assertThat(context)
                        .hasFailed()
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(SeedRefusedException.class)
                        .hasMessage("The demo profile needs a fixed demo date. Set labplatform.seed.anchor=YYYY-MM-DD"
                                + " (the demo day) before loading demo data."));
    }

    @Test
    void theContextFailsInTheDemoProfileWithABlankAnchor() {
        inProfiles(contexts, "demo")
                .withPropertyValues("labplatform.seed.enabled=true", "labplatform.seed.anchor=   ")
                .run(context -> assertThat(context)
                        .hasFailed()
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(SeedRefusedException.class)
                        .hasMessage(SyntheticSeedRunner.DEMO_ANCHOR_REQUIRED));
    }

    @Test
    void theDemoProfileSeedsOnItsExplicitAnchor() {
        inProfiles(contexts, "demo")
                .withPropertyValues("labplatform.seed.enabled=true", "labplatform.seed.anchor=2026-11-27")
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(SyntheticSeedRunner.class);
                    assertThat(context.getBean(SyntheticSeedRunner.class).anchor())
                            .isEqualTo(LocalDate.parse("2026-11-27"));
                });
    }

    @Test
    void theDemoProfileWithoutTheFlagNeedsNoAnchor() {
        inProfiles(contexts, "demo")
                .run(context -> assertThat(context)
                        .hasNotFailed()
                        .doesNotHaveBean(SyntheticSeedRunner.class)
                        .doesNotHaveBean(SyntheticSeeder.class));
        inProfiles(contexts, "demo")
                .withPropertyValues("labplatform.seed.enabled=false")
                .run(context -> assertThat(context)
                        .hasNotFailed()
                        .doesNotHaveBean(SyntheticSeedRunner.class)
                        .doesNotHaveBean(SyntheticSeeder.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"dev", "ci", "test,ci"})
    void devAndCiWithoutAnAnchorStillSeedUpToTodayInGuyana(String profiles) {
        inProfiles(contexts, profiles.split(","))
                .withPropertyValues("labplatform.seed.enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(SyntheticSeedRunner.class).anchor())
                            .isEqualTo(GUYANA_TODAY);
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"dev", "ci", "demo"})
    void theContextFailsOnAnAnchorThatIsNotAnIsoDateWithoutEchoingIt(String profile) {
        String invalid = "03/12/2026-secret-token";
        inProfiles(contexts, profile)
                .withPropertyValues("labplatform.seed.enabled=true", "labplatform.seed.anchor=" + invalid)
                .run(context -> {
                    assertThat(context)
                            .hasFailed()
                            .getFailure()
                            .rootCause()
                            .isInstanceOf(SeedRefusedException.class)
                            .hasMessage("labplatform.seed.anchor is not a date in the form YYYY-MM-DD.");
                    for (Throwable cause = context.getStartupFailure(); cause != null; cause = cause.getCause()) {
                        assertThat(String.valueOf(cause.getMessage())).doesNotContain(invalid);
                        assertThat(String.valueOf(cause)).doesNotContain(invalid);
                    }
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"dev", "demo", "ci", "test,ci"})
    void seedsInTheDevDemoAndCiProfiles(String profiles) {
        SyntheticSeeder seeder = mock(SyntheticSeeder.class);

        runner(seeder, profiles, "2026-11-16", false).run();

        verify(seeder).run(LocalDate.parse("2026-11-16"), false);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "test", "prod", "default", "dev,prod", "ci,prod"})
    void refusesInEveryOtherProfile(String profiles) {
        SyntheticSeeder seeder = mock(SyntheticSeeder.class);

        assertThatThrownBy(() -> runner(seeder, profiles, null, false))
                .isInstanceOf(SeedRefusedException.class)
                .hasMessage("The synthetic seed runs only in the dev, demo or ci profile.");
        verifyNoInteractions(seeder);
    }

    @ParameterizedTest
    @ValueSource(strings = {"dev", "ci", "test,ci"})
    void resetsOnlyInTheThrowawayDevAndCiProfiles(String profiles) {
        SyntheticSeeder seeder = mock(SyntheticSeeder.class);

        runner(seeder, profiles, "2026-11-16", true).run();

        verify(seeder).run(LocalDate.parse("2026-11-16"), true);
    }

    @ParameterizedTest
    @ValueSource(strings = {"demo", "demo,ci", "demo,dev"})
    void refusesResetInTheDemoProfile(String profiles) {
        SyntheticSeeder seeder = mock(SyntheticSeeder.class);

        assertThatThrownBy(() -> runner(seeder, profiles, "2026-11-16", true))
                .isInstanceOf(SeedRefusedException.class)
                .hasMessage("Resetting the synthetic seed is allowed only in the dev and ci profiles, never in demo.");
        verifyNoInteractions(seeder);
    }

    // ---- anchor ----

    @ParameterizedTest
    @ValueSource(strings = {"dev", "ci", "test,ci"})
    void theAnchorDefaultsToTodayInGuyanaInDevAndCi(String profiles) {
        SyntheticSeeder seeder = mock(SyntheticSeeder.class);

        runner(seeder, profiles, null, false).run();

        // The clock says 1 December in UTC; it is still 30 November in Guyana.
        verify(seeder).run(GUYANA_TODAY, false);
    }

    @Test
    void anExplicitAnchorWinsOverTheClock() {
        SyntheticSeeder seeder = mock(SyntheticSeeder.class);

        runner(seeder, "ci", "2026-11-16", false).run();

        verify(seeder).run(LocalDate.parse("2026-11-16"), false);
    }

    @ParameterizedTest
    @ValueSource(strings = {"demo", "demo,ci", "demo,dev"})
    void refusesToSeedInTheDemoProfileWithoutAnAnchorAndNeverCallsTheSeeder(String profiles) {
        for (String anchor : new String[] {null, "", "  "}) {
            SyntheticSeeder seeder = mock(SyntheticSeeder.class);

            assertThatThrownBy(() -> runner(seeder, profiles, anchor, false))
                    .isInstanceOf(SeedRefusedException.class)
                    .hasMessage("The demo profile needs a fixed demo date. Set labplatform.seed.anchor=YYYY-MM-DD"
                            + " (the demo day) before loading demo data.");
            verifyNoInteractions(seeder);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"demo", "demo,ci", "demo,dev"})
    void theDemoProfileSeedsOnItsAnchorNotOnToday(String profiles) {
        SyntheticSeeder seeder = mock(SyntheticSeeder.class);

        runner(seeder, profiles, "2026-11-27", false).run();

        verify(seeder).run(LocalDate.parse("2026-11-27"), false);
    }

    @Test
    void aBlankAnchorMeansTodayOutsideDemo() {
        SyntheticSeeder seeder = mock(SyntheticSeeder.class);

        runner(seeder, "dev", "  ", false).run();

        verify(seeder).run(GUYANA_TODAY, false);
    }

    @Test
    void surroundingSpacesAroundAnIsoAnchorAreIgnored() {
        SyntheticSeeder seeder = mock(SyntheticSeeder.class);

        runner(seeder, "demo", " 2026-11-27 ", false).run();

        verify(seeder).run(LocalDate.parse("2026-11-27"), false);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"03/12/2026", "2026-12-3", "2026-13-01", "2026-02-30", "20261203", "tomorrow", "2026-12-03T00:00"
            })
    void refusesAnAnchorThatIsNotAnIsoDateWithoutRepeatingIt(String anchor) {
        for (String profiles : new String[] {"dev", "ci", "demo"}) {
            SyntheticSeeder seeder = mock(SyntheticSeeder.class);

            assertThatThrownBy(() -> runner(seeder, profiles, anchor, false))
                    .isInstanceOf(SeedRefusedException.class)
                    .hasMessage("labplatform.seed.anchor is not a date in the form YYYY-MM-DD.")
                    .hasNoCause()
                    .satisfies(refused -> assertThat(refused.toString()).doesNotContain(anchor));
            verifyNoInteractions(seeder);
        }
    }

    // ---- an anchor after today in Guyana (plan S2.14) ----

    /**
     * The clock says 1 December 02:00 UTC, still 30 November in Guyana: 1 December is tomorrow there and is refused,
     * although it is "today" in UTC. Nothing is seeded.
     */
    @ParameterizedTest
    @ValueSource(strings = {"dev", "demo", "ci", "test,ci"})
    void refusesAnAnchorAfterTodayInGuyanaAtStartup(String profiles) {
        for (String anchor : new String[] {"2026-12-01", "2027-01-15"}) {
            SyntheticSeeder seeder = mock(SyntheticSeeder.class);

            assertThatThrownBy(() -> runner(seeder, profiles, anchor, false))
                    .isInstanceOf(SeedRefusedException.class)
                    .hasMessage(SyntheticSeedRunner.FUTURE_ANCHOR)
                    .satisfies(refused -> assertThat(refused.toString()).doesNotContain(anchor));
            verifyNoInteractions(seeder);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"dev", "demo", "ci"})
    void theContextFailsOnAnAnchorAfterTodayInGuyana(String profile) {
        inProfiles(contexts, profile)
                .withPropertyValues("labplatform.seed.enabled=true", "labplatform.seed.anchor=2026-12-01")
                .run(context -> assertThat(context)
                        .hasFailed()
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(SeedRefusedException.class)
                        .hasMessage(SyntheticSeedRunner.FUTURE_ANCHOR));
    }

    @ParameterizedTest
    @ValueSource(strings = {"dev", "demo", "ci"})
    void todayInGuyanaIsAValidAnchor(String profiles) {
        SyntheticSeeder seeder = mock(SyntheticSeeder.class);

        runner(seeder, profiles, GUYANA_TODAY.toString(), false).run();

        verify(seeder).run(GUYANA_TODAY, false);
    }

    /** At Guyana midnight (04:00 UTC) the new day is today: the anchor 1 December is accepted from that instant. */
    @Test
    void theAnchorBecomesValidAtGuyanaMidnight() {
        Clock justBefore = Clock.fixed(Instant.parse("2026-12-01T03:59:59.999999999Z"), ZoneOffset.UTC);
        Clock midnight = Clock.fixed(Instant.parse("2026-12-01T04:00:00Z"), ZoneOffset.UTC);
        SyntheticSeeder seeder = mock(SyntheticSeeder.class);

        assertThatThrownBy(() -> runner(seeder, "demo", "2026-12-01", false, justBefore))
                .isInstanceOf(SeedRefusedException.class)
                .hasMessage(SyntheticSeedRunner.FUTURE_ANCHOR);
        runner(seeder, "demo", "2026-12-01", false, midnight).run();

        verify(seeder).run(LocalDate.parse("2026-12-01"), false);
    }

    private static SyntheticSeedRunner runner(SyntheticSeeder seeder, String profiles, String anchor, boolean reset) {
        return runner(seeder, profiles, anchor, reset, CLOCK);
    }

    private static SyntheticSeedRunner runner(
            SyntheticSeeder seeder, String profiles, String anchor, boolean reset, Clock clock) {
        MockEnvironment environment = new MockEnvironment();
        if (!profiles.isEmpty()) {
            environment.setActiveProfiles(profiles.split(","));
        }
        return new SyntheticSeedRunner(seeder, new SyntheticSeedProperties(true, anchor, reset), environment, clock);
    }
}
