package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison.Window;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * The negative-duration warning (S2.5 review, privacy 4): written once per department and period, never on every
 * request or cache miss, with counts, the department id and the days only.
 */
@ExtendWith(OutputCaptureExtension.class)
class NegativeDurationLogTest {

    private static final UUID SEROLOGY = UUID.fromString("01900000-0000-7000-8000-000000000102");
    private static final UUID HAEM_CHEM = UUID.fromString("01900000-0000-7000-8000-000000000101");
    private static final Window NOVEMBER = Window.of(LocalDate.parse("2026-11-01"), LocalDate.parse("2026-11-30"));

    private final NegativeDurationLog log = new NegativeDurationLog();

    @Test
    void aDepartmentAndPeriodIsLoggedOnce(CapturedOutput output) {
        assertThat(log.report(SEROLOGY, NOVEMBER, 3)).isTrue();
        for (int i = 0; i < 50; i++) {
            assertThat(log.report(SEROLOGY, NOVEMBER, 3)).as("repeat %d", i).isFalse();
        }

        assertThat(output.getAll().split("released before they were received", -1))
                .hasSize(2);
        assertThat(output.getAll())
                .contains("3 result(s)")
                .contains(SEROLOGY.toString())
                .contains("2026-11-01");
    }

    @Test
    void anotherPeriodOrDepartmentIsLoggedAndNothingIsLoggedForNone() {
        assertThat(log.report(SEROLOGY, NOVEMBER, 1)).isTrue();
        assertThat(log.report(SEROLOGY, Window.of(LocalDate.parse("2026-11-02"), LocalDate.parse("2026-11-30")), 1))
                .isTrue();
        assertThat(log.report(HAEM_CHEM, NOVEMBER, 1)).isTrue();
        assertThat(log.report(HAEM_CHEM, Window.of(LocalDate.parse("2026-10-01"), LocalDate.parse("2026-10-31")), 0))
                .as("no negative durations: nothing to log")
                .isFalse();
    }
}
