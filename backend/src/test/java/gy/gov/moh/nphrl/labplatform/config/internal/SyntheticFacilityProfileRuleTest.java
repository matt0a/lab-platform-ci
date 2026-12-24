package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.mock.env.MockEnvironment;

/**
 * The profile rule for the synthetic seed's made-up facilities (D66, privacy review of S3b.8, round 2): the config
 * loader lets them exist only under dev, demo or ci, and never with prod, exactly as the seed itself may run.
 */
class SyntheticFacilityProfileRuleTest {

    static Stream<Arguments> profiles() {
        return Stream.of(
                Arguments.of(new String[] {}, false),
                Arguments.of(new String[] {"prod", "dev"}, false),
                Arguments.of(new String[] {"demo", "prod"}, false),
                Arguments.of(new String[] {"test"}, false),
                Arguments.of(new String[] {"ci"}, true),
                Arguments.of(new String[] {"dev"}, true),
                Arguments.of(new String[] {"demo"}, true));
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource("profiles")
    void syntheticFacilitiesAreAllowedOnlyUnderDevDemoOrCiWithoutProd(String[] active, boolean allowed) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(active);

        assertThat(ConfigLoader.syntheticFacilitiesAllowed(environment)).isEqualTo(allowed);
    }
}
