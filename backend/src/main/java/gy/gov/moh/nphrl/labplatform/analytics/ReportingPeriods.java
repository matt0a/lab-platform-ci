package gy.gov.moh.nphrl.labplatform.analytics;

import gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison.Window;
import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * The reporting periods of the dashboards (plan S2.5), for other modules that must cover exactly the same days (the
 * exports of S3.1): a preset ({@code 7d}, {@code 30d}, {@code 60d}, {@code 90d}: the days ending today in Guyana;
 * {@code quarter}, {@code year}: from the first day of the current calendar quarter or year to today, S2.15) or a
 * custom range {@code from}–{@code to} of whole America/Guyana calendar days, inclusive, at most 366 days; with
 * neither, the last 30 days. The same parser and bounds as {@code GET /api/v1/metrics/{metric}}, so a period means the
 * same thing everywhere.
 *
 * <p>Implemented in {@code internal}; holds no data.
 */
public interface ReportingPeriods {

    /**
     * Parses the period parameters as the metric endpoints do, adding a field error ({@code range}, {@code from} or
     * {@code to}; fixed messages, never the submitted value) to {@code errors} for each problem, so the caller can
     * answer every invalid field of a request in one 400.
     *
     * @return the period, or null when an error was added
     */
    Period parse(String range, String from, String to, List<FieldError> errors);

    /** Now, from the application clock (for "generated at" times). */
    Instant now();

    /**
     * A parsed period.
     *
     * @param preset the preset used, or null for a custom range
     * @param window its Guyana days and the half-open UTC range {@code [from, to)} that selects by {@code received_at}
     */
    record Period(String preset, Window window) {

        public Period {
            Objects.requireNonNull(window, "window");
        }
    }
}
