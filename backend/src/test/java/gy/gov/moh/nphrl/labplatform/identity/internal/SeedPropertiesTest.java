package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.diagnostics.FailureAnalysis;

/** The seed password is checked with fixed messages that never contain the value (sentinel tests). */
class SeedPropertiesTest {

    /** Synthetic, too short "password" that must not appear in any message. */
    private static final String SENTINEL = "SENTINEL-x9";

    @Test
    void tooShortPasswordIsRejectedWithoutRevealingIt() {
        InvalidSeedPasswordException failure = catchThrowableOfType(
                InvalidSeedPasswordException.class, () -> new SeedProperties(SENTINEL).requireUsablePassword());

        assertThat(failure).hasMessageContaining("SEED_USER_PASSWORD is too short");
        assertThat(failure.toString()).doesNotContain(SENTINEL);
        assertThat(failure.getMessage()).doesNotContain(SENTINEL);

        FailureAnalysis analysis = new InvalidSeedPasswordFailureAnalyzer().analyze(failure);
        assertThat(analysis.getDescription()).contains("too short").doesNotContain(SENTINEL);
        assertThat(analysis.getAction()).contains("env.example").doesNotContain(SENTINEL);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void blankPasswordCountsAsMissing(String blank) {
        assertThat(catchThrowableOfType(
                        InvalidSeedPasswordException.class, () -> new SeedProperties(blank).requireUsablePassword()))
                .hasMessageContaining("SEED_USER_PASSWORD is not set");
    }

    @Test
    void missingPasswordIsRejected() {
        assertThat(catchThrowableOfType(
                        InvalidSeedPasswordException.class, () -> new SeedProperties(null).requireUsablePassword()))
                .hasMessageContaining("SEED_USER_PASSWORD is not set");
    }

    @Test
    void passwordLongerThanBcryptAcceptsIsRejectedWithoutRevealingIt() {
        String tooLong = "SENTINEL-" + "y".repeat(80);

        InvalidSeedPasswordException failure = catchThrowableOfType(
                InvalidSeedPasswordException.class, () -> new SeedProperties(tooLong).requireUsablePassword());

        assertThat(failure).hasMessageContaining("too long");
        assertThat(failure.getMessage()).doesNotContain("SENTINEL");
    }

    @Test
    void twelveCharactersAreEnough() {
        assertThat(new SeedProperties("abcdefghijkl").requireUsablePassword()).isEqualTo("abcdefghijkl");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void blankPasswordIsNotSet(String blank) {
        assertThat(new SeedProperties(blank).isPasswordSet()).isFalse();
        assertThat(new SeedProperties(null).isPasswordSet()).isFalse();
    }

    @Test
    void anySuppliedValueIsSetEvenIfUnusable() {
        // Set but too short: the seeder then validates it and fails startup instead of skipping the check.
        assertThat(new SeedProperties(SENTINEL).isPasswordSet()).isTrue();
        assertThat(new SeedProperties("abcdefghijkl").isPasswordSet()).isTrue();
    }

    @Test
    void toStringNeverRevealsThePassword() {
        assertThat(new SeedProperties("fake-test-only-seed-password").toString())
                .doesNotContain("fake-test-only-seed-password");
    }
}
