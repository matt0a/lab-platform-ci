package gy.gov.moh.nphrl.labplatform.privacy;

import java.util.Objects;

/**
 * The one narrow reader of shown numbers (plan (f), M4.8b), for drawing and for numeric spreadsheet cells only: each
 * method gives a shown value's number, or null when it is hidden or absent, so nothing drawn or written from it can
 * carry a hidden number. {@code PrivacyArchitectureTest} allows calls to it only from the classes on
 * {@code PLOT_VALUE_READERS}, each with its reason: {@code exports.internal.ChartLayout} (points, bars and the value
 * axis), {@code exports.internal.XlsxExportWriter} and {@code exports.internal.CultureXlsxWriter} (a shown figure as a
 * numeric cell). Every other class formats through {@link ShownText}.
 */
public final class PlotValues {

    private PlotValues() {}

    /** A shown count's number; null when hidden. */
    public static Long count(ShownCount count) {
        return Objects.requireNonNull(count, "count").value();
    }

    /** A shown rate as a proportion in [0, 1]; null when hidden, with no tests or too few. */
    public static Double rate(ShownRate rate) {
        return Objects.requireNonNull(rate, "rate").rate();
    }

    /** A shown rate's lower bound as a proportion; null when hidden or without a band. */
    public static Double lower(ShownRate rate) {
        return Objects.requireNonNull(rate, "rate").lower();
    }

    /** A shown rate's upper bound as a proportion; null when hidden or without a band. */
    public static Double upper(ShownRate rate) {
        return Objects.requireNonNull(rate, "rate").upper();
    }

    /** A shown turnaround in hours (its minutes divided by 60); null when hidden or without data. */
    public static Double hours(ShownMeasure minutes) {
        Double value = Objects.requireNonNull(minutes, "minutes").value();
        return value == null ? null : Numbers.toHours(value);
    }
}
