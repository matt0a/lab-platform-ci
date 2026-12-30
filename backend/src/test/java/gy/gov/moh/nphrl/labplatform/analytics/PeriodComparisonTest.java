package gy.gov.moh.nphrl.labplatform.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.Test;

/** Period comparison against vectors C1–C5 and the window check of {@code lab-qc-statistics/test-vectors.md}. */
class PeriodComparisonTest {

    private static final Offset<Double> VECTOR = within(1e-6);

    @Test
    void c1Increase() {
        PeriodComparison change = PeriodComparison.ofValues(120.0, 100.0);

        assertThat(change.kind()).isEqualTo(PeriodComparison.Kind.VALUE);
        assertThat(change.current()).isEqualTo(120.0);
        assertThat(change.previous()).isEqualTo(100.0);
        assertThat(change.absoluteChange()).isCloseTo(20.0, VECTOR);
        assertThat(change.percentChange()).isCloseTo(20.0, VECTOR);
        assertThat(change.percentagePointChange()).isNull();
    }

    @Test
    void c2Decrease() {
        PeriodComparison change = PeriodComparison.ofCounts(80, 100);

        assertThat(change.absoluteChange()).isCloseTo(-20.0, VECTOR);
        assertThat(change.percentChange()).isCloseTo(-20.0, VECTOR);
    }

    @Test
    void c3NothingInThePreviousPeriodHasNoPercentChange() {
        PeriodComparison change = PeriodComparison.ofCounts(5, 0);

        assertThat(change.absoluteChange()).isCloseTo(5.0, VECTOR);
        assertThat(change.percentChange()).isNull();
    }

    @Test
    void c4ZeroAndZero() {
        PeriodComparison change = PeriodComparison.ofCounts(0, 0);

        assertThat(change.absoluteChange()).isEqualTo(0.0);
        assertThat(change.percentChange()).isNull();
    }

    @Test
    void c5RatesChangeInPercentagePoints() {
        PeriodComparison change = PeriodComparison.ofRates(0.314, 0.272);

        assertThat(change.kind()).isEqualTo(PeriodComparison.Kind.RATE);
        assertThat(change.current()).isEqualTo(0.314);
        assertThat(change.previous()).isEqualTo(0.272);
        assertThat(change.percentagePointChange()).isCloseTo(4.2, VECTOR);
        assertThat(change.absoluteChange()).isCloseTo(0.042, VECTOR);
        assertThat(change.percentChange()).isNull();
    }

    @Test
    void rateChangeFromAZeroRateIsStillShownInPoints() {
        assertThat(PeriodComparison.ofRates(0.05, 0.0).percentagePointChange()).isCloseTo(5.0, VECTOR);
    }

    /** Codex S2.1 round 1: the percent change must not be lost when current − previous overflows a double. */
    @Test
    void percentChangeSurvivesAnOverflowingDifference() {
        PeriodComparison opposite = PeriodComparison.ofValues(1e308, -1e308);
        assertThat(opposite.absoluteChange()).isNull(); // 2e308 is not a double
        assertThat(opposite.percentChange()).isEqualTo(-200.0);

        PeriodComparison reversed = PeriodComparison.ofValues(-1e308, 1e308);
        assertThat(reversed.absoluteChange()).isNull();
        assertThat(reversed.percentChange()).isEqualTo(-200.0);

        PeriodComparison extremes = PeriodComparison.ofValues(Double.MAX_VALUE, -Double.MAX_VALUE);
        assertThat(extremes.absoluteChange()).isNull();
        assertThat(extremes.percentChange()).isEqualTo(-200.0);
    }

    @Test
    void extremeValuePairsHaveExactChanges() {
        double max = Double.MAX_VALUE;
        double tiny = Double.MIN_VALUE;

        PeriodComparison halved = PeriodComparison.ofValues(max, max / 2);
        assertThat(halved.absoluteChange()).isEqualTo(max / 2);
        assertThat(halved.percentChange()).isEqualTo(100.0);

        PeriodComparison fromMax = PeriodComparison.ofValues(0.0, max);
        assertThat(fromMax.absoluteChange()).isEqualTo(-max);
        assertThat(fromMax.percentChange()).isEqualTo(-100.0);

        PeriodComparison subnormal = PeriodComparison.ofValues(tiny, -tiny);
        assertThat(subnormal.absoluteChange()).isEqualTo(2 * tiny);
        assertThat(subnormal.percentChange()).isEqualTo(-200.0);

        PeriodComparison tripled = PeriodComparison.ofValues(3 * tiny, tiny);
        assertThat(tripled.absoluteChange()).isEqualTo(2 * tiny);
        assertThat(tripled.percentChange()).isEqualTo(200.0);

        // The true percent change (about 1.8e310) is not a double: null, never Infinity.
        PeriodComparison tooLarge = PeriodComparison.ofValues(max, 1.0);
        assertThat(tooLarge.absoluteChange()).isEqualTo(max);
        assertThat(tooLarge.percentChange()).isNull();
    }

    @Test
    void countsUseExactLongArithmetic() {
        PeriodComparison nearlyEqual = PeriodComparison.ofCounts(Long.MAX_VALUE, Long.MAX_VALUE - 1);
        // Both counts round to the same double (2^63); the change must still be +1, i.e. 100 / (2^63 − 2) percent.
        assertThat(nearlyEqual.absoluteChange()).isEqualTo(1.0);
        assertThat(nearlyEqual.percentChange()).isEqualTo(100.0 / 9_223_372_036_854_775_806.0);

        PeriodComparison toZero = PeriodComparison.ofCounts(0, Long.MAX_VALUE);
        assertThat(toZero.absoluteChange()).isEqualTo(-9.223372036854775807e18);
        assertThat(toZero.percentChange()).isEqualTo(-100.0);

        PeriodComparison fromOne = PeriodComparison.ofCounts(Long.MAX_VALUE, 1);
        assertThat(fromOne.absoluteChange()).isEqualTo(9.223372036854775806e18);
        assertThat(fromOne.percentChange()).isEqualTo(9.223372036854775806e20);
    }

    @Test
    void ratesAtTheExtremesHaveExactPointChanges() {
        PeriodComparison up = PeriodComparison.ofRates(1.0, 0.0);
        assertThat(up.absoluteChange()).isEqualTo(1.0);
        assertThat(up.percentagePointChange()).isEqualTo(100.0);
        assertThat(up.percentChange()).isNull();

        PeriodComparison down = PeriodComparison.ofRates(0.0, 1.0);
        assertThat(down.absoluteChange()).isEqualTo(-1.0);
        assertThat(down.percentagePointChange()).isEqualTo(-100.0);

        PeriodComparison subnormal = PeriodComparison.ofRates(Double.MIN_VALUE, 0.0);
        assertThat(subnormal.absoluteChange()).isEqualTo(Double.MIN_VALUE);
        assertThat(subnormal.percentagePointChange()).isEqualTo(Double.MIN_VALUE * 100);
    }

    @Test
    void aMissingSideGivesNoChange() {
        PeriodComparison noPrevious = PeriodComparison.ofRates(0.3, null);
        PeriodComparison noCurrent = PeriodComparison.ofValues(null, 4.0);

        assertThat(noPrevious.previous()).isNull();
        assertThat(noPrevious.absoluteChange()).isNull();
        assertThat(noPrevious.percentagePointChange()).isNull();
        assertThat(noCurrent.absoluteChange()).isNull();
        assertThat(noCurrent.percentChange()).isNull();
    }

    @Test
    void ratesOutsideZeroToOneAreRejected() {
        assertThatThrownBy(() -> PeriodComparison.ofRates(31.4, 27.2)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PeriodComparison.ofRates(-0.1, 0.2)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PeriodComparison.ofValues(Double.NaN, 1.0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** Window check: 30 Guyana days ending 16 Nov 2026 inclusive, and the 30 days before. */
    @Test
    void windowCheck() {
        PeriodComparison.Windows windows = PeriodComparison.lastDays(30, LocalDate.of(2026, 11, 16));

        assertThat(windows.current().firstDay()).isEqualTo(LocalDate.of(2026, 10, 18));
        assertThat(windows.current().lastDay()).isEqualTo(LocalDate.of(2026, 11, 16));
        assertThat(windows.current().from()).isEqualTo(Instant.parse("2026-10-18T04:00:00Z"));
        assertThat(windows.current().to()).isEqualTo(Instant.parse("2026-11-17T04:00:00Z"));
        assertThat(windows.current().days()).isEqualTo(30);

        assertThat(windows.previous().firstDay()).isEqualTo(LocalDate.of(2026, 9, 18));
        assertThat(windows.previous().lastDay()).isEqualTo(LocalDate.of(2026, 10, 17));
        assertThat(windows.previous().from()).isEqualTo(Instant.parse("2026-09-18T04:00:00Z"));
        assertThat(windows.previous().to()).isEqualTo(Instant.parse("2026-10-18T04:00:00Z"));
        assertThat(windows.previous().days()).isEqualTo(30);
    }

    /** "Today" is the Guyana date: 02:00Z on 17 Nov is still 16 Nov (22:00) in Guyana. */
    @Test
    void todayIsTheGuyanaCalendarDay() {
        Clock lateEvening = Clock.fixed(Instant.parse("2026-11-17T02:00:00Z"), ZoneOffset.UTC);

        PeriodComparison.Windows windows = PeriodComparison.lastDays(30, lateEvening);

        assertThat(windows.current().lastDay()).isEqualTo(LocalDate.of(2026, 11, 16));
        assertThat(windows.current().to()).isEqualTo(Instant.parse("2026-11-17T04:00:00Z"));
    }

    @Test
    void customRangeComparesWithTheSameNumberOfDaysBefore() {
        PeriodComparison.Windows windows =
                PeriodComparison.between(LocalDate.of(2026, 7, 1), LocalDate.of(2026, 9, 30));

        assertThat(windows.current().days()).isEqualTo(92);
        assertThat(windows.previous().lastDay()).isEqualTo(LocalDate.of(2026, 6, 30));
        assertThat(windows.previous().firstDay()).isEqualTo(LocalDate.of(2026, 3, 31));
        assertThat(windows.previous().to()).isEqualTo(windows.current().from());
        assertThat(windows.current().from()).isEqualTo(Instant.parse("2026-07-01T04:00:00Z"));
    }

    @Test
    void singleDayWindow() {
        PeriodComparison.Windows windows = PeriodComparison.lastDays(1, LocalDate.of(2026, 11, 16));

        assertThat(windows.current().from()).isEqualTo(Instant.parse("2026-11-16T04:00:00Z"));
        assertThat(windows.current().to()).isEqualTo(Instant.parse("2026-11-17T04:00:00Z"));
        assertThat(windows.previous().firstDay()).isEqualTo(LocalDate.of(2026, 11, 15));
    }

    @Test
    void rejectsEmptyOrBackwardsWindows() {
        assertThatThrownBy(() -> PeriodComparison.lastDays(0, LocalDate.of(2026, 11, 16)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PeriodComparison.between(LocalDate.of(2026, 11, 16), LocalDate.of(2026, 11, 15)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PeriodComparison.lastDays(30, (LocalDate) null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
