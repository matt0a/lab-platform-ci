package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Profiles;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * The user seeder runs only in the dev, demo and ci profiles, never in the default or test profiles (plan step
 * S1.5), and never beside prod (privacy review of A27-U0, note 3). Evaluates the seeder's real {@link Profile} annotation; {@code DevUserSeederStartupIT} proves it with
 * real startups for ci, test and default (dev and demo would read the developer's {@code .env}).
 *
 * <p>Main-application plan M3.9: the seeder, and every other local-password bean, also needs the {@code local}
 * identity mode ({@link ConditionalOnLocalIdentityMode}).
 */
class DevUserSeederProfileTest {

    @ParameterizedTest
    @ValueSource(strings = {"dev", "demo", "ci", "dev,other", "demo,ci"})
    void activeInDevDemoAndCi(String profiles) {
        assertThat(seederActiveWith(profiles)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"", "default", "test", "dev,test", "ci,test", "prod", "other", "prod,dev", "prod,ci", "demo,prod"
            })
    void inactiveInDefaultTestAndOtherProfiles(String profiles) {
        assertThat(seederActiveWith(profiles)).isFalse();
    }

    /**
     * M3.9: the seeder and the other local-password beans carry the local-mode condition, which matches exactly
     * {@code labplatform.identity.mode=local} and nothing when the mode is missing. Evaluated for real on the password
     * encoder's configuration: present with {@code local}, absent with {@code oidc} and with no mode.
     */
    @Test
    void theSeederAndEveryLocalPasswordBeanNeedTheLocalMode() {
        for (Class<?> type : List.of(
                DevUserSeeder.class,
                LocalSignInConfiguration.class,
                LoginService.class,
                AuthController.class,
                PasswordCheckGate.class,
                LoginAttemptLimiter.class,
                LoginRequestReader.class)) {
            assertThat(type.isAnnotationPresent(ConditionalOnLocalIdentityMode.class))
                    .as(type.getSimpleName())
                    .isTrue();
        }
        ConditionalOnProperty condition =
                ConditionalOnLocalIdentityMode.class.getAnnotation(ConditionalOnProperty.class);
        assertThat(condition.prefix()).isEqualTo("labplatform.identity");
        assertThat(condition.name()).containsExactly("mode");
        assertThat(condition.havingValue()).isEqualTo("local");
        assertThat(condition.matchIfMissing()).isFalse();

        new ApplicationContextRunner()
                .withUserConfiguration(LocalSignInConfiguration.class)
                .withPropertyValues("labplatform.identity.mode=local")
                .run(context -> assertThat(context).hasSingleBean(PasswordEncoder.class));
        new ApplicationContextRunner()
                .withUserConfiguration(LocalSignInConfiguration.class)
                .withPropertyValues("labplatform.identity.mode=oidc")
                .run(context -> assertThat(context).doesNotHaveBean(PasswordEncoder.class));
        new ApplicationContextRunner()
                .withUserConfiguration(LocalSignInConfiguration.class)
                .run(context -> assertThat(context).doesNotHaveBean(PasswordEncoder.class));
    }

    private static boolean seederActiveWith(String profiles) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profiles.isEmpty() ? new String[0] : profiles.split(","));
        String[] expressions = DevUserSeeder.class.getAnnotation(Profile.class).value();
        assertThat(List.of(expressions)).containsExactly(DevUserSeeder.PROFILES);
        return environment.acceptsProfiles(Profiles.of(expressions));
    }
}
