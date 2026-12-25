package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.StandardEnvironment;

/**
 * The JWT secret is required at startup (plan §2.1: a missing {@code JWT_SECRET} in dev/demo fails with a
 * clear message) and its value must never appear in startup diagnostics, including when it is rejected.
 *
 * <p>Each case runs a real {@link SpringApplication} startup of the identity configuration with the real
 * {@code application.yaml} ({@code labplatform.security.jwt-secret: ${JWT_SECRET:}}). The OS environment and
 * system properties are removed (so a developer's shell or the test profile cannot supply a value) and
 * {@code JWT_SECRET} is provided as a property instead, the way {@code .env} provides it in dev/demo.
 *
 * <p>Lazy initialisation does not postpone the check (plan Amendment 21, step M2.8b): with
 * {@code spring.main.lazy-initialization=true} a too-short and a missing secret still stop the start with the same
 * report and nothing of the value, and a valid secret starts with the check's bean created (the positive control).
 * Each of the two means that keep {@link IdentityConfiguration} eager is pinned on its own.
 */
@ExtendWith(OutputCaptureExtension.class)
class JwtPropertiesTest {

    /** Synthetic, too short "secret" that must not show up in any log line or exception. */
    private static final String SENTINEL = "SENTINEL-abc123";

    private static final String VALID_FAKE_SECRET = "fake-test-only-jwt-secret-for-unit-tests-0000000000";

    /** This test's own temporary directory; its secrets directory is a folder under it that is never created. */
    @TempDir
    static Path OWN_DIRECTORY;

    @Test
    void tooShortSecretFailsStartupWithoutRevealingIt(CapturedOutput output) {
        Throwable failure = catchThrowable(() -> start(Map.of("JWT_SECRET", SENTINEL)));

        assertThat(failure).isNotNull();
        assertThat(findCause(failure)).isNotNull().hasMessageContaining("JWT_SECRET is too short");
        assertThat(everythingSaidAbout(failure)).doesNotContain(SENTINEL);

        FailureAnalysis analysis = new InvalidJwtSecretFailureAnalyzer().analyze(failure);
        assertThat(analysis).isNotNull();
        assertThat(analysis.getDescription()).contains("too short").doesNotContain(SENTINEL);
        assertThat(analysis.getAction()).contains("env.example").doesNotContain(SENTINEL);

        assertThat(output.getAll())
                .contains("APPLICATION FAILED TO START")
                .contains("JWT_SECRET is too short")
                .doesNotContain(SENTINEL);
    }

    @Test
    void missingSecretFailsStartupWithAClearMessage(CapturedOutput output) {
        Throwable failure = catchThrowable(() -> start(Map.of()));

        assertThat(findCause(failure)).isNotNull().hasMessageContaining("JWT_SECRET is not set");
        assertThat(output.getAll())
                .contains("APPLICATION FAILED TO START")
                .contains("JWT_SECRET is not set")
                .contains("env.example");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void blankSecretCountsAsMissing(String blank) {
        Throwable failure = catchThrowable(() -> start(Map.of("JWT_SECRET", blank)));

        assertThat(findCause(failure)).isNotNull().hasMessageContaining("JWT_SECRET is not set");
    }

    @Test
    void validSecretStartsAndIsBound(CapturedOutput output) {
        try (ConfigurableApplicationContext context = start(Map.of("JWT_SECRET", VALID_FAKE_SECRET))) {
            assertThat(context.getBean(JwtProperties.class).jwtSecret()).isEqualTo(VALID_FAKE_SECRET);
            // Decision D13: 8-hour tokens by default (application.yaml and the record default agree).
            assertThat(context.getBean(JwtProperties.class).accessTokenTtl()).isEqualTo(Duration.ofHours(8));
        }
        assertThat(output.getAll()).doesNotContain(VALID_FAKE_SECRET);
    }

    @Test
    void toStringNeverRevealsTheSecret() {
        assertThat(new JwtProperties(VALID_FAKE_SECRET, Duration.ofHours(8)).toString())
                .doesNotContain(VALID_FAKE_SECRET);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "change-me-generate-with-openssl-rand-base64-48",
                "SENTINEL-CHANGE-ME-0000000000000000000000000000000",
                "please-Replace-With-a-real-random-value-000000000000"
            })
    void placeholderSecretFailsStartupWithoutRevealingIt(String placeholder, CapturedOutput output) {
        Throwable failure = catchThrowable(() -> start(Map.of("JWT_SECRET", placeholder)));

        assertThat(findCause(failure)).isNotNull().hasMessageContaining("JWT_SECRET is still a placeholder");
        assertThat(everythingSaidAbout(failure)).doesNotContain(placeholder);
        assertThat(output.getAll())
                .contains("JWT_SECRET is still a placeholder")
                .doesNotContain(placeholder);
    }

    @Test
    void tokenLifetimeIsConfigurable() {
        try (ConfigurableApplicationContext context =
                start(Map.of("JWT_SECRET", VALID_FAKE_SECRET, "labplatform.security.access-token-ttl", "PT2H"))) {
            assertThat(context.getBean(JwtProperties.class).accessTokenTtl()).isEqualTo(Duration.ofHours(2));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"PT0S", "-PT1H", "PT12H1S", "PT24H"})
    void tokenLifetimeOutsideOneSecondToTwelveHoursFailsStartup(String ttl) {
        Throwable failure = catchThrowable(
                () -> start(Map.of("JWT_SECRET", VALID_FAKE_SECRET, "labplatform.security.access-token-ttl", ttl)));

        assertThat(causeChain(failure))
                .anySatisfy(cause -> assertThat(cause)
                        .hasMessageContaining("access-token-ttl must be a positive duration of at most 12 hours"));
    }

    @Test
    void twelveHoursIsTheLongestAllowedTokenLifetime() {
        try (ConfigurableApplicationContext context =
                start(Map.of("JWT_SECRET", VALID_FAKE_SECRET, "labplatform.security.access-token-ttl", "PT12H"))) {
            assertThat(context.getBean(JwtProperties.class).accessTokenTtl()).isEqualTo(Duration.ofHours(12));
        }
    }

    /**
     * Codex round 2 on M2-U1, finding 3: removing the system properties also removes the test run's own setting of
     * {@code LABPLATFORM_SECRETS_DIR}, so {@link #start} names a directory of its own that does not exist. No start in
     * this test can read a real secrets directory such as {@code /run/secrets/}.
     */
    @Test
    void everyStartReadsOnlyAnAbsentSecretsDirectoryOfItsOwn() {
        try (ConfigurableApplicationContext context = start(Map.of("JWT_SECRET", VALID_FAKE_SECRET))) {
            String directory = context.getEnvironment().getProperty("LABPLATFORM_SECRETS_DIR");
            assertThat(directory).as("the secrets directory of the start").isNotNull();
            assertThat(Path.of(directory))
                    .as("under this test's own temporary directory")
                    .startsWithRaw(OWN_DIRECTORY);
            assertThat(Path.of(directory)).doesNotExist();
        }
    }

    @Test
    void devProfileWithoutJwtSecretRefusesToStart() {
        // Plan S1.5 acceptance: the app refuses to start in dev without JWT_SECRET (no .env is read here).
        new ApplicationContextRunner()
                .withUserConfiguration(IdentityConfiguration.class)
                .withPropertyValues("spring.profiles.active=dev", "labplatform.security.jwt-secret=")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(findCause(context.getStartupFailure()))
                            .isNotNull()
                            .hasMessageContaining("JWT_SECRET is not set");
                });
    }

    // ---- lazy initialisation (plan Amendment 21, step M2.8b) ----

    private static final String LAZY_INITIALISATION = "spring.main.lazy-initialization";

    @Test
    void tooShortSecretFailsALazyStartupWithoutRevealingIt(CapturedOutput output) {
        int start = output.getAll().length();

        Throwable failure = refusedStart(Map.of("JWT_SECRET", SENTINEL, LAZY_INITIALISATION, "true"));

        assertThat(findCause(failure)).isNotNull().hasMessageContaining("JWT_SECRET is too short");
        assertThat(everythingSaidAbout(failure)).doesNotContain(SENTINEL);
        assertThat(output.getAll().substring(start))
                .contains("APPLICATION FAILED TO START")
                .contains("JWT_SECRET is too short")
                .doesNotContain(SENTINEL);
    }

    @Test
    void missingSecretFailsALazyStartupWithAClearMessage(CapturedOutput output) {
        int start = output.getAll().length();

        Throwable failure = refusedStart(Map.of(LAZY_INITIALISATION, "true"));

        assertThat(findCause(failure)).isNotNull().hasMessageContaining("JWT_SECRET is not set");
        assertThat(output.getAll().substring(start))
                .contains("APPLICATION FAILED TO START")
                .contains("JWT_SECRET is not set")
                .contains("env.example");
    }

    /**
     * The positive control: a valid secret under lazy initialisation starts, and the bean that checks it was created
     * (its singleton exists; a bean definition alone, which a lazy bean that was never created also has, would not do).
     */
    @Test
    void aValidSecretStartsLazilyWithTheCheckRun(CapturedOutput output) {
        try (ConfigurableApplicationContext context =
                start(Map.of("JWT_SECRET", VALID_FAKE_SECRET, LAZY_INITIALISATION, "true"))) {
            String[] names = context.getBeanNamesForType(IdentityConfiguration.class);
            assertThat(names).as("the check's bean definition").hasSize(1);
            assertThat(context.getBeanFactory().containsSingleton(names[0]))
                    .as("the check's bean was created, not only defined")
                    .isTrue();
        }
        assertThat(output.getAll()).doesNotContain(VALID_FAKE_SECRET);
    }

    /** The first means: a bean definition whose laziness is set is left alone by Spring Boot's lazy initialisation. */
    @Test
    void theCheckIsNeverLazy() {
        Lazy lazy = IdentityConfiguration.class.getAnnotation(Lazy.class);
        assertThat(lazy).as("@Lazy on the check's class").isNotNull();
        assertThat(lazy.value()).as("@Lazy(false)").isFalse();
    }

    /** The second means: Spring Boot keeps every bean of this type eager under lazy initialisation. */
    @Test
    void theCheckIsASmartInitializingSingleton() {
        assertThat(SmartInitializingSingleton.class.isAssignableFrom(IdentityConfiguration.class))
                .as("IdentityConfiguration implements SmartInitializingSingleton")
                .isTrue();
    }

    /**
     * An allowed-callback smoke check: the callback on a valid configuration throws nothing. It would pass with an
     * empty callback too, and no case can tell the two apart without a seam made only for the test: the class holds
     * only the properties record, which cannot change after the constructor (Amendment 21, suggestion 4).
     */
    @Test
    void theCallbackOnAValidConfigurationThrowsNothing() {
        IdentityConfiguration configuration =
                new IdentityConfiguration(new JwtProperties(VALID_FAKE_SECRET, Duration.ofHours(8)));

        assertThatCode(configuration::afterSingletonsInstantiated).doesNotThrowAnyException();
    }

    /**
     * Runs a start that must be refused and returns its failure. If it starts after all, the context is closed first
     * and the test then fails, so no started application is left behind.
     */
    private static Throwable refusedStart(Map<String, Object> variables) {
        ConfigurableApplicationContext started = null;
        try {
            started = start(variables);
        } catch (Throwable failure) {
            return failure;
        } finally {
            if (started != null) {
                started.close();
            }
        }
        throw new AssertionError("the start was not refused");
    }

    private static ConfigurableApplicationContext start(Map<String, Object> variables) {
        StandardEnvironment environment = new StandardEnvironment();
        MutablePropertySources sources = environment.getPropertySources();
        sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        sources.addFirst(new MapPropertySource("dotEnvLikeVariables", new HashMap<>(variables)));
        // Removing the system properties removed the test run's LABPLATFORM_SECRETS_DIR too: name a directory of this
        // test's own that does not exist, so no real secrets directory is read (Codex round 2 on M2-U1, finding 3).
        sources.addLast(new MapPropertySource(
                "absentSecretsDirectory",
                Map.of(
                        "LABPLATFORM_SECRETS_DIR",
                        OWN_DIRECTORY.resolve("no-secrets-directory").toString().replace('\\', '/') + "/")));

        SpringApplication application = new SpringApplication(IdentityConfiguration.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setEnvironment(environment);
        application.setRegisterShutdownHook(false);
        return application.run();
    }

    private static InvalidJwtSecretException findCause(Throwable failure) {
        for (Throwable t : causeChain(failure)) {
            if (t instanceof InvalidJwtSecretException invalid) {
                return invalid;
            }
        }
        return null;
    }

    /** Messages and {@code toString()} of the whole cause chain, including suppressed exceptions. */
    private static String everythingSaidAbout(Throwable failure) {
        StringBuilder text = new StringBuilder();
        for (Throwable t : causeChain(failure)) {
            text.append(t).append('\n').append(t.getMessage()).append('\n');
            text.append(t.getLocalizedMessage()).append('\n');
        }
        return text.toString();
    }

    private static List<Throwable> causeChain(Throwable failure) {
        List<Throwable> chain = new ArrayList<>();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        collect(failure, chain, seen);
        return chain;
    }

    private static void collect(Throwable t, List<Throwable> chain, Set<Throwable> seen) {
        if (t == null || !seen.add(t)) {
            return;
        }
        chain.add(t);
        for (Throwable suppressed : t.getSuppressed()) {
            collect(suppressed, chain, seen);
        }
        collect(t.getCause(), chain, seen);
    }
}
