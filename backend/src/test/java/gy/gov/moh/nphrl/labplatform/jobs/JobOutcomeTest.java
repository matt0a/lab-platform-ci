package gy.gov.moh.nphrl.labplatform.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * How a job ended (plan M2.5a, Amendment 9): {@code done()} has no code; {@code doneWith} keeps its code; a code that
 * is not an upper-case constant of at most 64 characters is refused when the outcome is made, and the refusal never
 * repeats the value.
 */
class JobOutcomeTest {

    @Test
    void doneHasNoCode() {
        assertThat(JobOutcome.done().code()).isEmpty();
        assertThat(JobOutcome.done()).isEqualTo(JobOutcome.done());
    }

    @Test
    void doneWithKeepsItsCode() {
        JobOutcome outcome = JobOutcome.doneWith("NOTIFICATION_NOT_IN_DEPARTMENT");

        assertThat(outcome.code()).contains("NOTIFICATION_NOT_IN_DEPARTMENT");
        assertThat(outcome)
                .isEqualTo(JobOutcome.doneWith("NOTIFICATION_NOT_IN_DEPARTMENT"))
                .isNotEqualTo(JobOutcome.done())
                .isNotEqualTo(JobOutcome.doneWith("RECIPIENT_NO_LONGER_ELIGIBLE"));
        assertThat(JobOutcome.doneWith("A").code()).contains("A");
        assertThat(JobOutcome.doneWith("A" + "9".repeat(63)).code())
                .as("64 characters")
                .isPresent();
        assertThat(JobOutcome.doneWith("TEST_SKIPPED_2").code()).contains("TEST_SKIPPED_2");
    }

    @Test
    void aNullCodeIsRefused() {
        assertThatThrownBy(() -> JobOutcome.doneWith(null)).isInstanceOf(NullPointerException.class);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                " ",
                "   ",
                "test_skipped",
                "Test_Skipped",
                "TEST SKIPPED",
                "TEST-SKIPPED",
                "TEST/SKIPPED",
                "TEST.SKIPPED",
                "_TEST",
                "1TEST",
                "TEST\n",
                "P-7F3K9Q"
            })
    void aMalformedCodeIsRefusedWithoutRepeatingIt(String code) {
        Throwable thrown = catchThrowable(() -> JobOutcome.doneWith(code));

        assertThat(thrown).isInstanceOf(IllegalArgumentException.class);
        if (!code.isBlank()) {
            assertThat(thrown.getMessage()).doesNotContain(code.strip());
        }
    }

    @Test
    void aCodeLongerThanSixtyFourCharactersIsRefusedWithoutRepeatingIt() {
        String tooLong = "PLANTED" + "X".repeat(58);
        assertThat(tooLong).hasSize(65);

        Throwable thrown = catchThrowable(() -> JobOutcome.doneWith(tooLong));

        assertThat(thrown).isInstanceOf(IllegalArgumentException.class);
        assertThat(thrown.getMessage()).doesNotContain("PLANTED");
    }

    @Test
    void theTextFormNamesTheCodeOnly() {
        assertThat(JobOutcome.done()).hasToString("JobOutcome[done]");
        assertThat(JobOutcome.doneWith("TEST_SKIPPED")).hasToString("JobOutcome[done with TEST_SKIPPED]");
    }
}
