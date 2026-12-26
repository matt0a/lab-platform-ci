package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The gate's setting as read at start (main-application plan 5c (i), S5.10a): {@code true} or {@code false} in any
 * letter case; anything else stops the start with one fixed text that names the setting and never repeats the value.
 * The gate's answers per profile are the five {@code ImportGate…IT} classes' ({@link ImportGateCase}); the start's
 * refusal and the YAML words at context level are {@link ImportGateContextTest}'s.
 */
class ImportGateTest {

    @Test
    void trueAndFalseAreReadInAnyLetterCase() {
        assertThat(ImportGate.parse("true")).isTrue();
        assertThat(ImportGate.parse("TRUE")).isTrue();
        assertThat(ImportGate.parse("false")).isFalse();
        assertThat(ImportGate.parse("False")).isFalse();
    }

    @Test
    void anyOtherValueIsRefusedWithAFixedTextThatNamesTheSetting() {
        for (String value : Arrays.asList("yes", "1", "on", "", " true", "maybe", null)) {
            assertThatThrownBy(() -> ImportGate.parse(value))
                    .as(String.valueOf(value))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage(ImportGate.REFUSED);
        }
        assertThat(ImportGate.REFUSED)
                .startsWith("labplatform.imports.open-outside-synthetic-profiles must be true or false");
        assertThat(List.of("yes", "maybe")).noneMatch(ImportGate.REFUSED::contains);
    }
}
