package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.PropertySource;

/**
 * Tests must never read the developer's {@code .env} (plan §2.1): the build activates the {@code test}
 * profile for Surefire and Failsafe, and only the dev/demo profiles import {@code .env}.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class TestProfileEnvironmentTests {

    @Autowired
    private ConfigurableEnvironment environment;

    @Test
    void onlyTheTestProfileIsActive() {
        assertThat(environment.getActiveProfiles()).containsExactly("test");
    }

    /**
     * Plan M2.1: the only configuration import is the base file's secrets directory (a config tree), never a
     * {@code .env} or other file. Every property source that sets the import holds exactly that value (the raw text,
     * so a developer's {@code LABPLATFORM_SECRETS_DIR} does not change the assertion), and the resolved import is still a
     * config tree, without {@code .env} and without a {@code file:} location. The value is
     * {@link ProfileFilesWithoutDotEnv#SECRETS_DIRECTORY_IMPORT}; {@code ProfileConfigFilesTest} pins it in the file.
     */
    @Test
    void noPropertySourceComesFromDotEnv() {
        assertThat(environment.getPropertySources().stream().map(PropertySource::getName))
                .isNotEmpty()
                .noneMatch(name -> name.toLowerCase(Locale.ROOT).contains(".env"));

        String importKey = "spring.config.import";
        List<String> rawImports = environment.getPropertySources().stream()
                .filter(source -> source.containsProperty(importKey))
                .map(source -> String.valueOf(source.getProperty(importKey)))
                .toList();
        assertThat(rawImports).isNotEmpty().allMatch(ProfileFilesWithoutDotEnv.SECRETS_DIRECTORY_IMPORT::equals);
        assertThat(environment.getProperty(importKey))
                .startsWith("optional:configtree:")
                .doesNotContainIgnoringCase(".env")
                .doesNotContainIgnoringCase("file:");
        // The run-time check of the dev and demo starts applies the same rule, and passes on this real environment.
        assertThat(ProfileFilesWithoutDotEnv.fromDotEnv(environment)).isEmpty();
    }

    @Test
    void dockerComposeSupportIsOff() {
        assertThat(environment.getProperty("spring.docker.compose.enabled", Boolean.class))
                .isFalse();
    }

    @Test
    void jwtSecretIsTheFakeTestValue() {
        assertThat(environment.getProperty("labplatform.security.jwt-secret")).startsWith("fake-test-only-");
    }

    @Test
    void seedPasswordIsNotSetAndTheSeederIsInactive() {
        // The test profile never seeds users (plan S1.5); with no .env the password resolves to empty.
        assertThat(environment.getProperty("labplatform.seed.user-password")).isEmpty();
        assertThat(environment.getActiveProfiles()).doesNotContain("dev", "demo", "ci");
    }
}
