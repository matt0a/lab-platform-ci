package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Profiles;
import org.springframework.mock.env.MockEnvironment;

/**
 * The user seeder runs only in the dev, demo and ci profiles, never in the default or test profiles (plan step
 * S1.5), and never beside prod (privacy review of A27-U0, note 3). Evaluates the seeder's real {@link Profile} annotation; {@code DevUserSeederStartupIT} proves it with
 * real startups for ci, test and default (dev and demo would read the developer's {@code .env}).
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

    private static boolean seederActiveWith(String profiles) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profiles.isEmpty() ? new String[0] : profiles.split(","));
        String[] expressions = DevUserSeeder.class.getAnnotation(Profile.class).value();
        assertThat(List.of(expressions)).containsExactly(DevUserSeeder.PROFILES);
        return environment.acceptsProfiles(Profiles.of(expressions));
    }
}
