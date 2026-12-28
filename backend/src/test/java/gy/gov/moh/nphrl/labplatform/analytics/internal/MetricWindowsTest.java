package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.DayOfWeek;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/**
 * The fixture windows of the metric tests ({@link MetricsApiSupport#nextWindow()}, S2.15a review): Mondays handed out
 * in order, each with its own weeks and the same number of free weeks before it, never overlapping, and never close to
 * today; a request that would come within a year of today fails with a clear message and reserves nothing. Runs in its
 * own JVM (unit tests), so the windows it takes are not those of the integration tests.
 */
class MetricWindowsTest {

    @Test
    void windowsAreMondaysInOrderAndNeverOverlapIncludingTheirPreviousPeriods() {
        LocalDate first = MetricsApiSupport.nextWindow();
        LocalDate longer = MetricsApiSupport.nextWindow(10);
        LocalDate next = MetricsApiSupport.nextWindow();

        for (LocalDate day : new LocalDate[] {first, longer, next}) {
            assertThat(day.getDayOfWeek()).isEqualTo(DayOfWeek.MONDAY);
            assertThat(day).isAfterOrEqualTo(MetricsApiSupport.FIRST_WINDOW_WEEK);
        }
        int weeks = MetricsApiSupport.DEFAULT_WINDOW_WEEKS;
        // Each window's previous period starts where the window before it ends.
        assertThat(longer.minusWeeks(10)).isAfterOrEqualTo(first.plusWeeks(weeks));
        assertThat(next.minusWeeks(weeks)).isAfterOrEqualTo(longer.plusWeeks(10));
        assertThat(next.plusWeeks(weeks))
                .isBefore(LocalDate.now(MetricsApiSupport.GUYANA).minusDays(MetricsApiSupport.DAYS_CLEAR_OF_TODAY));
    }

    @Test
    void aWindowThatWouldReachTodayFailsClearlyAndReservesNothing() {
        LocalDate before = MetricsApiSupport.nextWindow();

        assertThatThrownBy(() -> MetricsApiSupport.nextWindow(100_000))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("The metric test windows ran out")
                .hasMessageContaining("366 days of today");
        assertThat(MetricsApiSupport.nextWindow())
                .as("the refused request reserved no weeks")
                .isEqualTo(before.plusWeeks(2L * MetricsApiSupport.DEFAULT_WINDOW_WEEKS));
        assertThatThrownBy(() -> MetricsApiSupport.nextWindow(0)).isInstanceOf(IllegalArgumentException.class);
    }
}
