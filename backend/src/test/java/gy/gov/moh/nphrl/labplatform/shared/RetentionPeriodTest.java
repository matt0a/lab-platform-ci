package gy.gov.moh.nphrl.labplatform.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.time.Period;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@link RetentionPeriod} (main-application plan, section 5d, part (g); step M4.16a): {@code keep}, periods, the
 * refusals (each with the fixed text and never the value, and without the parser's exception as its cause), and the
 * comparison over a whole leap cycle that the settings' limits use.
 */
class RetentionPeriodTest {

    @Test
    void keepIsNeverPurgedAndHasNoLength() {
        RetentionPeriod keep = RetentionPeriod.parse("keep");

        assertThat(keep.keeps()).isTrue();
        assertThat(keep).isSameAs(RetentionPeriod.keep());
        assertThat(keep).hasToString("keep");
        assertThatThrownBy(keep::period).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void anIsoPeriodGreaterThanZeroIsAccepted() {
        assertThat(RetentionPeriod.parse("P7D").period()).isEqualTo(Period.ofDays(7));
        assertThat(RetentionPeriod.parse("P30D").period()).isEqualTo(Period.ofDays(30));
        assertThat(RetentionPeriod.parse("P2Y").period()).isEqualTo(Period.ofYears(2));
        assertThat(RetentionPeriod.parse("P1M").period()).isEqualTo(Period.ofMonths(1));
        assertThat(RetentionPeriod.parse("P2W").period()).isEqualTo(Period.ofDays(14));
        assertThat(RetentionPeriod.parse("P1Y2M3D").period()).isEqualTo(Period.of(1, 2, 3));
        assertThat(RetentionPeriod.parse("P7D").keeps()).isFalse();
        assertThat(RetentionPeriod.parse("P7D")).isEqualTo(RetentionPeriod.of(Period.ofDays(7)));
        assertThat(RetentionPeriod.parse("P7D")).hasToString("P7D");
    }

    @Test
    void everythingElseIsRefusedWithTheFixedTextAndNoValue() {
        // Each shaped so that a refusal repeating it would be noticed; none is a real setting.
        List<String> refused = List.of(
                "",
                " ",
                "KEEP",
                "Keep",
                " keep",
                "forever",
                "P0D",
                "P0Y0M0D",
                "-P7D",
                "P-7D",
                "P1M-3D",
                "PT1H",
                "P7DT1H",
                "7",
                "P",
                "P99999999999999999999D",
                "PX7D-marker");
        for (String text : refused) {
            Throwable thrown = catchThrowable(() -> RetentionPeriod.parse(text));

            assertThat(thrown).as("[%s]", text).isInstanceOf(IllegalArgumentException.class);
            assertThat(thrown.getMessage()).as("[%s]", text).isEqualTo(RetentionPeriod.INVALID);
            assertThat(thrown.getCause())
                    .as("[%s]: the parser's exception holds the text", text)
                    .isNull();
        }
        assertThat(catchThrowable(() -> RetentionPeriod.parse(null))).hasMessage(RetentionPeriod.INVALID);
        assertThatThrownBy(() -> RetentionPeriod.of(Period.ZERO)).hasMessage(RetentionPeriod.INVALID);
        assertThatThrownBy(() -> RetentionPeriod.of(Period.of(0, 1, -1))).hasMessage(RetentionPeriod.INVALID);
    }

    @Test
    void daysCompareByTheirLength() {
        RetentionPeriod sevenDays = RetentionPeriod.parse("P7D");

        assertThat(sevenDays.atLeast(Period.ofDays(1))).isTrue();
        assertThat(sevenDays.atLeast(Period.ofDays(7))).isTrue();
        assertThat(sevenDays.atLeast(Period.ofDays(8))).isFalse();
        assertThat(sevenDays.atMost(Period.ofDays(7))).isTrue();
        assertThat(sevenDays.atMost(Period.ofDays(6))).isFalse();
        assertThat(RetentionPeriod.parse("P90D").atMost(Period.ofDays(90))).isTrue();
        assertThat(RetentionPeriod.parse("P91D").atMost(Period.ofDays(90))).isFalse();
        assertThat(RetentionPeriod.parse("P1D").atLeast(Period.ofDays(1))).isTrue();
    }

    /** A month is 28 to 31 days: "at most 90 days" holds for a period only if it holds from every day of the cycle. */
    @Test
    void monthsAndYearsCompareFromEveryDayOfTheLeapCycle() {
        assertThat(RetentionPeriod.parse("P1M").atMost(Period.ofDays(90))).isTrue();
        assertThat(RetentionPeriod.parse("P2M").atMost(Period.ofDays(90)))
                .as("two months are 59 to 62 days")
                .isTrue();
        assertThat(RetentionPeriod.parse("P3M").atMost(Period.ofDays(90)))
                .as("three months can be 92 days")
                .isFalse();
        assertThat(RetentionPeriod.parse("P1M").atLeast(Period.ofDays(28))).isTrue();
        assertThat(RetentionPeriod.parse("P1M").atLeast(Period.ofDays(29)))
                .as("February has 28 days in three years of four")
                .isFalse();
        assertThat(RetentionPeriod.parse("P2Y").atLeast(Period.ofYears(2)))
                .as("a period equals itself from every day")
                .isTrue();
        assertThat(RetentionPeriod.parse("P2Y").atMost(Period.ofYears(2))).isTrue();
        assertThat(RetentionPeriod.parse("P730D").atLeast(Period.ofYears(2)))
                .as("two years include a 29 February from some days")
                .isFalse();
        assertThat(RetentionPeriod.parse("P10Y").atLeast(Period.ofYears(2))).isTrue();
    }

    @Test
    void keepIsAtLeastEveryPeriodAndAtMostNone() {
        assertThat(RetentionPeriod.keep().atLeast(Period.ofYears(10))).isTrue();
        assertThat(RetentionPeriod.keep().atMost(Period.ofYears(1000))).isFalse();
    }

    @Test
    void aPeriodBeyondTheCalendarIsLongerThanAnyLimit() {
        RetentionPeriod huge = RetentionPeriod.parse("P999999999Y");

        assertThat(huge.atMost(Period.ofDays(90))).isFalse();
        assertThat(huge.atLeast(Period.ofYears(10))).isTrue();
    }

    @Test
    void aLimitMustBeGreaterThanZero() {
        RetentionPeriod sevenDays = RetentionPeriod.parse("P7D");

        assertThatThrownBy(() -> sevenDays.atLeast(Period.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> sevenDays.atMost(Period.ofDays(-1))).isInstanceOf(IllegalArgumentException.class);
    }
}
