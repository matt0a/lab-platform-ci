package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * The identity mode and its guard (main-application plan M3.9, section 5a (a)), through real {@link SpringApplication}
 * starts of the guard and the local-password configuration only (no database, no web server), with the real
 * {@code application.yaml} and the profile files: {@code ci} and {@code test} give {@code local}, which starts and
 * has a password encoder; {@code oidc} with its settings starts without one; a missing or unknown mode, {@code local}
 * without a profile or in another profile, {@code oidc} without each required setting and {@code oidc} with
 * {@code SEED_USER_PASSWORD} each stop the start with the analyzer's short report, never repeating a value.
 *
 * <p>The two cases of the profiles whose files import the developer's environment file are in
 * {@link IdentityModeGuardContextRunnerTest}, in context runners that load no configuration files. They live in their
 * own class because this one starts applications with an empty profile setting ({@code --spring.profiles.active=},
 * which outranks the test JVM's {@code test} profile), and {@code DotEnvStandInScanTest} cannot resolve such a value:
 * it counts an unresolved start as a start of every guarded profile the same file names in a string literal. This
 * class names none, and its starts load {@code ci}, {@code test}, {@code prod} or no profile. The full application's
 * {@code oidc} start (no seeder, the local sign-in path 404) is {@code DevUserSeederStartupIT}'s.
 */
@ExtendWith(OutputCaptureExtension.class)
class IdentityModeGuardTest {

    static final String SENTINEL = "SENTINEL-mode-7q";

    /** Placeholder provider settings (presence only in M3.9); the {@code .invalid} domain names nothing real. */
    private static final Map<String, Object> OIDC_SETTINGS = Map.of(
            "labplatform.identity.oidc.issuer-uri", "https://idp.invalid/realms/synthetic",
            "labplatform.identity.oidc.client-id", "lab-platform-synthetic",
            "labplatform.identity.oidc.public-origin", "https://labs.invalid",
            "labplatform.identity.oidc.fresh-authentication-verification", "SYNTHETIC-CHECKLIST-ITEM",
            "labplatform.identity.oidc.logout-style", "none");

    @Configuration(proxyBeanMethods = false)
    @Import({IdentityModeGuard.class, LocalSignInConfiguration.class})
    static class GuardOnly {}

    // ---- starts that succeed ----

    @Test
    void localStartsInTheCiAndTestProfilesWithAPasswordEncoder() {
        try (ConfigurableApplicationContext context = application().run("--spring.profiles.active=ci")) {
            assertThat(context.getEnvironment().getProperty(IdentityModeGuard.MODE))
                    .isEqualTo("local");
            assertThat(context.getBeanNamesForType(PasswordEncoder.class)).hasSize(1);
        }
        try (ConfigurableApplicationContext context = application().run("--spring.profiles.active=test")) {
            assertThat(context.getEnvironment().getProperty(IdentityModeGuard.MODE))
                    .isEqualTo("local");
            assertThat(context.getBeanNamesForType(PasswordEncoder.class)).hasSize(1);
        }
        try (ConfigurableApplicationContext context = application().run("--spring.profiles.active=ci,test")) {
            assertThat(context.getBeanNamesForType(PasswordEncoder.class)).hasSize(1);
        }
    }

    @Test
    void oidcStartsWithoutAProfileWithItsSettingsAndHasNoPasswordEncoder() {
        SpringApplication application = application();
        application.setDefaultProperties(new HashMap<>(OIDC_SETTINGS));
        try (ConfigurableApplicationContext context = application.run(
                "--spring.profiles.active=", "--labplatform.identity.mode=oidc", "--labplatform.seed.user-password=")) {
            assertThat(context.getEnvironment().getActiveProfiles()).isEmpty();
            assertThat(context.getBeanNamesForType(PasswordEncoder.class))
                    .as("no local-password bean in oidc mode")
                    .isEmpty();
        }
    }

    // ---- starts that stop ----

    @Test
    void aStartWithoutAModeStops(CapturedOutput output) {
        Throwable noProfile = catchThrowable(() -> application()
                .run("--spring.profiles.active=", "--labplatform.seed.user-password=")
                .close());
        assertRefused(noProfile, IdentityModeException.MISSING);

        Throwable blank = catchThrowable(() -> application()
                .run("--spring.profiles.active=ci", "--labplatform.identity.mode=")
                .close());
        assertRefused(blank, IdentityModeException.MISSING);
        assertThat(output.getAll())
                .contains("APPLICATION FAILED TO START")
                .contains(IdentityModeException.MISSING)
                .contains("backend/ENVIRONMENT.md");
    }

    @Test
    void anUnknownModeStopsWithoutRepeatingIt(CapturedOutput output) {
        for (String unknown : List.of(SENTINEL, "LOCAL", "Oidc", "saml")) {
            Throwable failure = catchThrowable(() -> application()
                    .run("--spring.profiles.active=ci", "--labplatform.identity.mode=" + unknown)
                    .close());
            assertRefused(failure, IdentityModeException.UNKNOWN);
            assertThat(everythingSaidAbout(failure)).doesNotContain(unknown);
        }
        assertThat(output.getAll()).contains(IdentityModeException.UNKNOWN).doesNotContain(SENTINEL);
    }

    @Test
    void localStopsWithoutAProfileAndInAnyOtherProfile() {
        Throwable noProfile = catchThrowable(() -> application()
                .run("--spring.profiles.active=", "--labplatform.identity.mode=local")
                .close());
        assertRefused(noProfile, IdentityModeException.LOCAL_OUTSIDE_SYNTHETIC_PROFILES);

        Throwable other = catchThrowable(() -> application()
                .run("--spring.profiles.active=prod", "--labplatform.identity.mode=local")
                .close());
        assertRefused(other, IdentityModeException.LOCAL_OUTSIDE_SYNTHETIC_PROFILES);

        Throwable mixed = catchThrowable(() -> application()
                .run("--spring.profiles.active=ci,prod", "--labplatform.identity.mode=local")
                .close());
        assertRefused(mixed, IdentityModeException.LOCAL_OUTSIDE_SYNTHETIC_PROFILES);
    }

    /** Each required setting left out on its own stops the start and is named; the others are not. */
    @Test
    void oidcStopsWithoutEachRequiredSettingNamingIt() {
        // Written out, so a setting dropped from the guard's list is seen (the loop below follows the list).
        assertThat(IdentityModeGuard.REQUIRED_OIDC_SETTINGS)
                .containsExactlyInAnyOrder(
                        "labplatform.identity.oidc.issuer-uri",
                        "labplatform.identity.oidc.client-id",
                        "labplatform.identity.oidc.public-origin",
                        "labplatform.identity.oidc.fresh-authentication-verification",
                        "labplatform.identity.oidc.logout-style");
        assertThat(OIDC_SETTINGS).containsOnlyKeys(IdentityModeGuard.REQUIRED_OIDC_SETTINGS);
        for (String left : IdentityModeGuard.REQUIRED_OIDC_SETTINGS) {
            Map<String, Object> settings = new HashMap<>(OIDC_SETTINGS);
            settings.remove(left);
            SpringApplication application = application();
            application.setDefaultProperties(settings);

            Throwable failure = catchThrowable(() -> application
                    .run(
                            "--spring.profiles.active=",
                            "--labplatform.identity.mode=oidc",
                            "--labplatform.seed.user-password=")
                    .close());

            assertRefused(failure, IdentityModeException.OIDC_SETTINGS_MISSING + left + ".");
        }
    }

    @Test
    void oidcStopsWithASeedPasswordAndNeverPrintsIt(CapturedOutput output) {
        SpringApplication application = application();
        application.setDefaultProperties(new HashMap<>(OIDC_SETTINGS));

        Throwable failure = catchThrowable(() -> application
                .run(
                        "--spring.profiles.active=",
                        "--labplatform.identity.mode=oidc",
                        "--labplatform.seed.user-password=" + SENTINEL)
                .close());

        assertRefused(failure, IdentityModeException.SEED_PASSWORD_IN_OIDC);
        assertThat(everythingSaidAbout(failure)).doesNotContain(SENTINEL);
        assertThat(output.getAll()).contains("APPLICATION FAILED TO START").doesNotContain(SENTINEL);
    }

    // ---- the rule for provider-enforced MFA ----

    @Test
    void providerEnforcedMfaNeedsItsPolicyReference() {
        SpringApplication without = application();
        Map<String, Object> settings = new HashMap<>(OIDC_SETTINGS);
        settings.put("labplatform.identity.oidc.mfa-check", "provider-enforced");
        without.setDefaultProperties(settings);
        Throwable failure = catchThrowable(() -> without.run(
                        "--spring.profiles.active=",
                        "--labplatform.identity.mode=oidc",
                        "--labplatform.seed.user-password=")
                .close());
        assertRefused(
                failure, IdentityModeException.OIDC_SETTINGS_MISSING + IdentityModeGuard.MFA_POLICY_VERIFICATION + ".");

        // The positive control: with the reference, the same start succeeds.
        SpringApplication with = application();
        settings.put(IdentityModeGuard.MFA_POLICY_VERIFICATION, "SYNTHETIC-CHECKLIST-ITEM");
        with.setDefaultProperties(settings);
        try (ConfigurableApplicationContext context = with.run(
                "--spring.profiles.active=", "--labplatform.identity.mode=oidc", "--labplatform.seed.user-password=")) {
            assertThat(context.getBeanNamesForType(PasswordEncoder.class)).isEmpty();
        }
    }

    // ---- helpers ----

    private static SpringApplication application() {
        SpringApplication application = new SpringApplication(GuardOnly.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setRegisterShutdownHook(false);
        return application;
    }

    /** The failure holds an {@link IdentityModeException} whose message starts with {@code expected}. */
    static void assertRefused(Throwable failure, String expected) {
        assertThat(failure).as("the start was refused").isNotNull();
        assertThat(causes(failure))
                .filteredOn(IdentityModeException.class::isInstance)
                .singleElement()
                .satisfies(cause ->
                        assertThat(cause.getMessage()).startsWith(expected).endsWith(IdentityModeException.ACTION));
    }

    private static List<Throwable> causes(Throwable failure) {
        List<Throwable> causes = new ArrayList<>();
        for (Throwable cause = failure; cause != null && !causes.contains(cause); cause = cause.getCause()) {
            causes.add(cause);
        }
        return causes;
    }

    /** Messages and {@code toString()} of the whole cause chain. */
    static String everythingSaidAbout(Throwable failure) {
        StringBuilder text = new StringBuilder();
        for (Throwable cause : causes(failure)) {
            text.append(cause).append('\n').append(cause.getMessage()).append('\n');
        }
        return text.toString();
    }
}
