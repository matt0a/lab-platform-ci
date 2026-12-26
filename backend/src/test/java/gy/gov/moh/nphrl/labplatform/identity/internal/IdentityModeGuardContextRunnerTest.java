package gy.gov.moh.nphrl.labplatform.identity.internal;

import static gy.gov.moh.nphrl.labplatform.identity.internal.IdentityModeGuardTest.SENTINEL;
import static gy.gov.moh.nphrl.labplatform.identity.internal.IdentityModeGuardTest.assertRefused;
import static gy.gov.moh.nphrl.labplatform.identity.internal.IdentityModeGuardTest.everythingSaidAbout;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * The identity mode's guard in the {@code dev} and {@code demo} profiles (main-application plan M3.9, section 5a (a)):
 * {@code local} is allowed in both, and {@code oidc} in {@code dev} with {@code SEED_USER_PASSWORD} is refused. These
 * profiles' files import the developer's environment file, so the cases run in context runners, which load no
 * configuration files ({@code DotEnvStandInScanTest} allows a profile literal in a statement that begins with
 * {@code new ApplicationContextRunner}): the same guard and conditions as {@link IdentityModeGuardTest}'s real starts,
 * in a refreshed context. Kept apart from that class so that its starts with an empty profile setting are not counted
 * as starts of these profiles (see its Javadoc).
 */
class IdentityModeGuardContextRunnerTest {

    @Test
    void localIsAllowedInDevAndDemo() {
        new ApplicationContextRunner()
                .withUserConfiguration(IdentityModeGuardTest.GuardOnly.class)
                .withPropertyValues("spring.profiles.active=dev", "labplatform.identity.mode=local")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getEnvironment().getActiveProfiles()).containsExactly("dev");
                    assertThat(context).hasSingleBean(PasswordEncoder.class);
                });
        new ApplicationContextRunner()
                .withUserConfiguration(IdentityModeGuardTest.GuardOnly.class)
                .withPropertyValues("spring.profiles.active=demo", "labplatform.identity.mode=local")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getEnvironment().getActiveProfiles()).containsExactly("demo");
                    assertThat(context).hasSingleBean(PasswordEncoder.class);
                });
    }

    @Test
    void oidcInDevWithASeedPasswordIsRefused() {
        new ApplicationContextRunner()
                .withUserConfiguration(IdentityModeGuardTest.GuardOnly.class)
                .withPropertyValues(
                        "spring.profiles.active=dev",
                        "labplatform.identity.mode=oidc",
                        "labplatform.seed.user-password=" + SENTINEL,
                        "labplatform.identity.oidc.issuer-uri=https://idp.invalid/realms/synthetic",
                        "labplatform.identity.oidc.client-id=lab-platform-synthetic",
                        "labplatform.identity.oidc.public-origin=https://labs.invalid",
                        "labplatform.identity.oidc.fresh-authentication-verification=SYNTHETIC-CHECKLIST-ITEM",
                        "labplatform.identity.oidc.logout-style=none")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertRefused(context.getStartupFailure(), IdentityModeException.SEED_PASSWORD_IN_OIDC);
                    assertThat(everythingSaidAbout(context.getStartupFailure())).doesNotContain(SENTINEL);
                });
        // The positive control: the same dev context without the seed password starts in oidc mode.
        new ApplicationContextRunner()
                .withUserConfiguration(IdentityModeGuardTest.GuardOnly.class)
                .withPropertyValues(
                        "spring.profiles.active=dev",
                        "labplatform.identity.mode=oidc",
                        "labplatform.identity.oidc.issuer-uri=https://idp.invalid/realms/synthetic",
                        "labplatform.identity.oidc.client-id=lab-platform-synthetic",
                        "labplatform.identity.oidc.public-origin=https://labs.invalid",
                        "labplatform.identity.oidc.fresh-authentication-verification=SYNTHETIC-CHECKLIST-ITEM",
                        "labplatform.identity.oidc.logout-style=none")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(PasswordEncoder.class);
                });
    }
}
