package gy.gov.moh.nphrl.labplatform.accessioning;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/** Accession numbers {@code NPHRL-YYMMDD-NNNN} by Guyana day (plan S1.8, synthetic-data skill). */
class AccessionNumbersTest {

    @Test
    void formatsTheDayAndAFourDigitSequence() {
        assertThat(AccessionNumbers.format(LocalDate.of(2026, 11, 16), 42)).isEqualTo("NPHRL-261116-0042");
        assertThat(AccessionNumbers.format(LocalDate.of(2026, 1, 2), 9999)).isEqualTo("NPHRL-260102-9999");
    }

    @Test
    void refusesSequencesAndDaysOutsideTheFormat() {
        assertThatThrownBy(() -> AccessionNumbers.format(LocalDate.of(2026, 11, 16), 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AccessionNumbers.format(LocalDate.of(2026, 11, 16), 10_000))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AccessionNumbers.format(LocalDate.of(2100, 1, 1), 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theDayIsTheGuyanaCalendarDay() {
        // Guyana is UTC-4 all year (no daylight saving).
        assertThat(AccessionNumbers.guyanaDay(Instant.parse("2026-11-17T03:59:59Z")))
                .isEqualTo("2026-11-16");
        assertThat(AccessionNumbers.guyanaDay(Instant.parse("2026-11-17T04:00:00Z")))
                .isEqualTo("2026-11-17");
        assertThat(AccessionNumbers.guyanaDay(Instant.parse("2026-06-30T23:00:00Z")))
                .isEqualTo("2026-06-30");
    }

    @Test
    void parsesTheDayOfWellFormedNumbersWithARealDate() {
        assertThat(AccessionNumbers.dayOf("NPHRL-261116-0042")).contains(LocalDate.of(2026, 11, 16));
        assertThat(AccessionNumbers.dayOf("NPHRL-240229-0001")).contains(LocalDate.of(2024, 2, 29));
        assertThat(AccessionNumbers.dayOf("NPHRL-250229-0001"))
                .as("not a leap year")
                .isEmpty();
        assertThat(AccessionNumbers.dayOf("NPHRL-261332-0001")).isEmpty();
        assertThat(AccessionNumbers.dayOf("NPHRL-26111-0001")).isEmpty();
        assertThat(AccessionNumbers.dayOf("nphrl-261116-0042")).isEmpty();
        assertThat(AccessionNumbers.dayOf(null)).isEmpty();
    }

    @Test
    void parsesTheSequenceOfWellFormedNumbers() {
        assertThat(AccessionNumbers.sequenceOf("NPHRL-261116-0042")).hasValue(42);
        assertThat(AccessionNumbers.sequenceOf("NPHRL-261116-0000")).hasValue(0);
        assertThat(AccessionNumbers.sequenceOf("NPHRL-261116-42")).isEmpty();
        assertThat(AccessionNumbers.sequenceOf(null)).isEmpty();
    }

    @Test
    void wellFormedChecksOnlyTheShape() {
        assertThat(AccessionNumbers.isWellFormed("NPHRL-261399-0001")).isTrue();
        assertThat(AccessionNumbers.isWellFormed("NPHRL-261116-042")).isFalse();
        assertThat(AccessionNumbers.isWellFormed(" NPHRL-261116-0042")).isFalse();
        assertThat(AccessionNumbers.isWellFormed(null)).isFalse();
    }
}
