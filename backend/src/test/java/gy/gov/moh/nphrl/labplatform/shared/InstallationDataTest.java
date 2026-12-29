package gy.gov.moh.nphrl.labplatform.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.shared.internal.InstallationRefusedException;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.env.Environment;
import org.springframework.mock.env.MockEnvironment;

/**
 * What an installation is and which starts are refused (main-application plan, section 5d, step M4.31), on a plain
 * environment. The refusals' texts are written out here, not read from the constants they pin. Profiles are given as a
 * comma-separated list, empty for none; a setting of {@code null} is an absent one.
 */
class InstallationDataTest {

    private static final String MALFORMED = "labplatform.data.installation must be exactly real or synthetic.";
    private static final String MALFORMED_ACTION = "Correct the setting.";

    private static final String PROD_CONTRADICTED =
            "The prod profile makes this a real installation, but labplatform.data.installation says synthetic.";
    private static final String PROD_CONTRADICTED_ACTION =
            "If this installation holds real data, remove the setting or make it real. If its data is made up, start it"
                    + " with the dev, demo or ci profile and without prod.";

    private static final String SYNTHETIC_PROFILE_CONTRADICTED =
            "The dev, demo or ci profile makes this a synthetic installation, but labplatform.data.installation says"
                    + " real.";
    private static final String SYNTHETIC_PROFILE_CONTRADICTED_ACTION =
            "If this installation holds real data, start it with the prod profile and without dev, demo or ci. Remove"
                    + " the setting only if all its data is made up.";

    private static final String SYNTHETIC_OUTSIDE_TESTS =
            "labplatform.data.installation=synthetic is accepted only in tests.";
    private static final String SYNTHETIC_OUTSIDE_TESTS_ACTION =
            "For made-up data, start with the dev, demo or ci profile; for real data, start with the prod profile.";

    private static final String NOT_STATED =
            "This installation has not stated whether it holds real or synthetic data.";
    private static final String NOT_STATED_ACTION =
            "For real data, start with the prod profile or set labplatform.data.installation to real; for made-up data,"
                    + " start with the dev, demo or ci profile.";

    // ---- what the profiles decide ----

    @Test
    void prodIsReal() {
        assertThat(provenance("prod", null)).isSameAs(Provenance.REAL);
    }

    @ParameterizedTest
    @ValueSource(strings = {"prod,dev", "prod,ci"})
    void prodBesideASyntheticProfileIsReal(String profiles) {
        assertThat(provenance(profiles, null)).isSameAs(Provenance.REAL);
    }

    @ParameterizedTest
    @CsvSource({"dev,", "demo,", "ci,", "dev,synthetic", "demo,synthetic", "ci,synthetic"})
    void devDemoAndCiAreSyntheticWithOrWithoutTheSettingThatAgrees(String profile, String setting) {
        assertThat(provenance(profile, setting)).isSameAs(Provenance.SYNTHETIC);
    }

    /** As {@code spring.profiles.default=prod} with no active profile. */
    @Test
    void prodAsTheDefaultProfileIsReal() {
        MockEnvironment environment = new MockEnvironment();
        environment.setDefaultProfiles("prod");

        assertThat(new InstallationData(environment).provenance()).isSameAs(Provenance.REAL);
    }

    // ---- what the setting decides ----

    @Test
    void testTakesTheWordReal() {
        assertThat(provenance("test", "real")).isSameAs(Provenance.REAL);
    }

    @Test
    void testTakesTheWordSynthetic() {
        assertThat(provenance("test", "synthetic")).isSameAs(Provenance.SYNTHETIC);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "prod"})
    void theWordRealIsRealWithNoProfileAndWithProd(String profiles) {
        assertThat(provenance(profiles, "real")).isSameAs(Provenance.REAL);
    }

    // ---- what is refused ----

    @Test
    void syntheticWithNoProfileIsRefused() {
        assertRefused("", "synthetic", SYNTHETIC_OUTSIDE_TESTS, SYNTHETIC_OUTSIDE_TESTS_ACTION);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "test", "staging"})
    void nothingStatedIsRefused(String profiles) {
        assertRefused(profiles, null, NOT_STATED, NOT_STATED_ACTION);
    }

    static Stream<Arguments> malformed() {
        return Stream.of("", "prod", "ci")
                .flatMap(profiles ->
                        Stream.of("Real", " real", "true", "").map(setting -> Arguments.of(profiles, setting)));
    }

    @ParameterizedTest(name = "[{0}] with [{1}]")
    @MethodSource("malformed")
    void anythingButTheTwoWordsIsRefusedWhateverTheProfile(String profiles, String setting) {
        assertRefused(profiles, setting, MALFORMED, MALFORMED_ACTION);
    }

    @ParameterizedTest
    @ValueSource(strings = {"prod", "prod,ci,test"})
    void syntheticContradictsProd(String profiles) {
        assertRefused(profiles, "synthetic", PROD_CONTRADICTED, PROD_CONTRADICTED_ACTION);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ci", "dev,test"})
    void realContradictsASyntheticProfile(String profiles) {
        assertRefused(profiles, "real", SYNTHETIC_PROFILE_CONTRADICTED, SYNTHETIC_PROFILE_CONTRADICTED_ACTION);
    }

    // ---- the import ----

    static Stream<Arguments> installationsWithoutTest() {
        List<String> settings = Arrays.asList(null, "real", "synthetic");
        return Stream.of("", "prod", "dev", "demo", "ci", "prod,ci", "staging")
                .flatMap(profiles -> settings.stream().map(setting -> Arguments.of(profiles, setting)));
    }

    /**
     * The import still decides a load's flag from the profiles alone. In every installation that runs without the
     * {@code test} profile the two agree, or the installation does not start.
     */
    @ParameterizedTest(name = "[{0}] with [{1}]")
    @MethodSource("installationsWithoutTest")
    void aStartedInstallationAgreesWithTheImport(String profiles, String setting) {
        Environment environment = environment(profiles, setting);
        Provenance decided;
        try {
            decided = new InstallationData(environment).provenance();
        } catch (InstallationRefusedException refused) {
            return; // It does not start, so it loads nothing.
        }
        assertThat(decided).isSameAs(SyntheticProfiles.provenance(environment));
    }

    // ---- helpers ----

    private static Provenance provenance(String profiles, String setting) {
        return new InstallationData(environment(profiles, setting)).provenance();
    }

    private static Environment environment(String profiles, String setting) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profiles.isEmpty() ? new String[0] : profiles.split(","));
        if (setting != null) {
            environment.setProperty("labplatform.data.installation", setting);
        }
        return environment;
    }

    private static void assertRefused(String profiles, String setting, String description, String action) {
        Throwable refusal = catchThrowable(() -> new InstallationData(environment(profiles, setting)));

        assertThat(refusal).isInstanceOfSatisfying(InstallationRefusedException.class, refused -> {
            assertThat(refused.description()).isEqualTo(description);
            assertThat(refused.action()).isEqualTo(action);
            assertThat(refused).hasMessage(description).hasNoCause();
        });
    }
}
