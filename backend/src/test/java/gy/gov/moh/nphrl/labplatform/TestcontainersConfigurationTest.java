package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** The opt-in PostgreSQL settings of the throwaway test stack (plan S2.11): unset, nothing changes. */
class TestcontainersConfigurationTest {

    @Test
    void withoutExtraSettingsTheCommandIsTheUsualOne() {
        assertThat(TestcontainersConfiguration.command(""))
                .containsExactly("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");
    }

    @Test
    void anExtraSettingReplacesTheDefaultOfTheSameNameAndOthersAreAdded() {
        assertThat(TestcontainersConfiguration.command(" log_error_verbosity=default , jit=off,log_min_messages=log"))
                .containsExactly(
                        "postgres",
                        "-c",
                        "fsync=off",
                        "-c",
                        "log_error_verbosity=default",
                        "-c",
                        "jit=off",
                        "-c",
                        "log_min_messages=log");
    }

    @Test
    void theImageIsPostgres17UnlessAnotherPostgres17TagIsAskedFor() {
        assertThat(TestcontainersConfiguration.image(null)).isEqualTo("postgres:17");
        assertThat(TestcontainersConfiguration.image(" ")).isEqualTo("postgres:17");
        assertThat(TestcontainersConfiguration.image("postgres:17.6")).isEqualTo("postgres:17.6");
        assertThat(TestcontainersConfiguration.image("postgres:17-bookworm")).isEqualTo("postgres:17-bookworm");
    }

    @Test
    void anyOtherImageIsRefusedNamingTheProperty() {
        for (String refused : new String[] {"postgres:16", "postgres:latest", "postgres:170", "mysql:17", "postgres"}) {
            assertThatThrownBy(() -> TestcontainersConfiguration.image(refused))
                    .as(refused)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("labplatform.test.postgres.image");
        }
    }

    @Test
    void aSettingWithoutANameIsRefused() {
        assertThatThrownBy(() -> TestcontainersConfiguration.command("jit"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("expected name=value");
        assertThatThrownBy(() -> TestcontainersConfiguration.command("=off"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
