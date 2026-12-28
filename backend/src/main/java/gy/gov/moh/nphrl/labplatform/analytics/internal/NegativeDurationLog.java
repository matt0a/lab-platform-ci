package gy.gov.moh.nphrl.labplatform.analytics.internal;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison.Window;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The warning about results released before they were received ({@code lab-qc-statistics}: such durations are data
 * errors, left out of the turnaround time and counted, "log the count without identifiers"). Logged once per
 * department and period (S2.5 review), not on every request or cache miss: the same department and Guyana days are
 * not logged again for a day. Counts, the department id and the days only, never an identifier.
 */
@Component
class NegativeDurationLog {

    private static final Logger log = LoggerFactory.getLogger(NegativeDurationLog.class);

    /** How long a reported department and period stay quiet. */
    static final Duration QUIET_FOR = Duration.ofDays(1);

    private static final long MAXIMUM_REMEMBERED = 10_000;

    private final Cache<Reported, Boolean> reported = Caffeine.newBuilder()
            .expireAfterWrite(QUIET_FOR)
            .maximumSize(MAXIMUM_REMEMBERED)
            .build();

    /**
     * Logs {@code count} negative durations of {@code department} in {@code window}, unless already logged.
     *
     * @return true if a warning was written now
     */
    boolean report(UUID department, Window window, long count) {
        Objects.requireNonNull(department, "department");
        Objects.requireNonNull(window, "window");
        if (count <= 0) {
            return false;
        }
        Reported key = new Reported(department, window.firstDay(), window.lastDay());
        if (reported.asMap().putIfAbsent(key, Boolean.TRUE) != null) {
            return false;
        }
        log.warn(
                "Turnaround time: {} result(s) released before they were received were left out (department {}, {} to"
                        + " {}).",
                count,
                department,
                window.firstDay(),
                window.lastDay());
        return true;
    }

    private record Reported(UUID department, LocalDate firstDay, LocalDate lastDay) {}
}
