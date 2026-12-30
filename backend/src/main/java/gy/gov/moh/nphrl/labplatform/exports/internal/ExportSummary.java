package gy.gov.moh.nphrl.labplatform.exports.internal;

import gy.gov.moh.nphrl.labplatform.analytics.ReportingPeriods.Period;
import gy.gov.moh.nphrl.labplatform.analytics.ResultSummary;
import gy.gov.moh.nphrl.labplatform.analytics.WilsonInterval;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.TestLabel;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The <i>Summary</i> sheet of an Excel export (plan S3.1): what was exported and the period's figures, computed from the
 * exported rows themselves ({@link ResultSummary}), so the summary always agrees with the <i>Data</i> sheet. Undefined
 * figures (no tests) are written as {@value #NO_TESTS}, never as 0. It states its population ({@value #POPULATION}) and
 * that turnaround times come from released results only (as the {@code results.tat_*} metrics). No identifier is part
 * of it.
 *
 * @param heading department, period and generation time
 * @param rows number of data rows
 * @param figures the figures of those rows
 * @param positivityTests the label of every test with a positivity rule (every test of {@code figures.positivity()})
 * @param exportedTests the tests the file holds rows of: a retired test (S2.15) gets its positivity lines only when it is
 *     one of them; every other test always gets them
 */
record ExportSummary(
        Heading heading,
        long rows,
        ResultSummary figures,
        Map<UUID, TestLabel> positivityTests,
        Set<UUID> exportedTests) {

    static final String NO_TESTS = "No tests";

    static final String SYNTHETIC_NOTICE = "Synthetic data, not for clinical use";

    static final String LOW_CONFIDENCE_NOTE = "Fewer than 30 results: the interval is wide.";

    /** The population of every export (plan S3.1, amended): the results the dashboard counts for the period. */
    static final String POPULATION = "All results received in this period, released or not";

    static final String TURNAROUND_NOTE =
            "Released results only, as on the dashboard; results not yet released have no turnaround time.";

    static final ZoneId GUYANA = ZoneId.of("America/Guyana");

    ExportSummary {
        Objects.requireNonNull(heading, "heading");
        Objects.requireNonNull(figures, "figures");
        positivityTests = new LinkedHashMap<>(positivityTests);
        exportedTests = Set.copyOf(exportedTests);
    }

    /**
     * What an export covers.
     *
     * @param departmentCode department code (file name)
     * @param departmentName department name
     * @param period the period
     * @param generatedAt when the file was generated
     */
    record Heading(String departmentCode, String departmentName, Period period, Instant generatedAt) {

        Heading {
            Objects.requireNonNull(departmentCode, "departmentCode");
            Objects.requireNonNull(departmentName, "departmentName");
            Objects.requireNonNull(period, "period");
            Objects.requireNonNull(generatedAt, "generatedAt");
        }

        LocalDate firstDay() {
            return period.window().firstDay();
        }

        LocalDate lastDay() {
            return period.window().lastDay();
        }

        /** Generation time in Guyana, to the second. */
        LocalDateTime generatedAtGuyana() {
            return LocalDateTime.ofInstant(generatedAt.truncatedTo(ChronoUnit.SECONDS), GUYANA);
        }
    }

    /** How a summary value is written. */
    enum Kind {
        /** Text (formula-guarded). */
        TEXT,
        /** A whole number. */
        COUNT,
        /** A fraction in [0, 1], shown as a percentage. */
        PERCENT,
        /** Hours, shown with 1 decimal. */
        HOURS,
        /** A Guyana calendar day. */
        DATE,
        /** A Guyana date and time. */
        DATE_TIME
    }

    /**
     * One line of the summary: a label and a value of {@code kind}, or {@value #NO_TESTS} (as text) when undefined.
     *
     * @param value {@link String}, {@link Long}, {@link Double}, {@link LocalDate} or {@link LocalDateTime}; null for a
     *     line with a label only
     */
    record Line(String label, Kind kind, Object value) {}

    /** The heading lines, then the figures, in sheet order. */
    List<Line> lines() {
        List<Line> lines = new ArrayList<>();
        lines.add(new Line("Department", Kind.TEXT, heading.departmentName()));
        lines.add(new Line("Department code", Kind.TEXT, heading.departmentCode()));
        lines.add(new Line("First day (Guyana)", Kind.DATE, heading.firstDay()));
        lines.add(new Line("Last day (Guyana)", Kind.DATE, heading.lastDay()));
        lines.add(new Line("Days", Kind.COUNT, heading.period().window().days()));
        lines.add(new Line("Generated at (Guyana time)", Kind.DATE_TIME, heading.generatedAtGuyana()));
        lines.add(new Line("Results included", Kind.TEXT, POPULATION));
        lines.add(new Line("Rows", Kind.COUNT, rows));
        lines.add(new Line("Tests completed", Kind.COUNT, figures.volume()));
        lines.add(rate("Abnormal results", figures.abnormal()));
        lines.add(new Line(
                "Abnormal results, number", Kind.COUNT, figures.abnormal().positives()));
        lines.add(hours("Median turnaround time (hours)", figures.turnaround().medianMinutes()));
        lines.add(hours(
                "90th percentile turnaround time (hours)", figures.turnaround().p90Minutes()));
        lines.add(new Line(
                "Turnaround time, results counted",
                Kind.COUNT,
                figures.turnaround().n()));
        lines.add(new Line(
                "Turnaround time, results not yet released (left out)",
                Kind.COUNT,
                figures.turnaround().unreleased()));
        lines.add(new Line("Turnaround time, note", Kind.TEXT, TURNAROUND_NOTE));
        figures.positivity().forEach((test, rate) -> {
            TestLabel label = positivityTests.get(test);
            if (label == null) {
                // A figure without a label is a configuration bug: never write a file that hides it.
                throw new IllegalStateException("A positivity figure of a test without a label.");
            }
            if (label.retired() && !exportedTests.contains(test)) {
                // S2.15: a retired test without rows in this file is not a current figure.
                return;
            }
            String name = label.name();
            lines.add(rate("Positivity, " + name, rate));
            lines.add(bound("Positivity, " + name + ", 95% interval, lower", rate, rate.lower()));
            lines.add(bound("Positivity, " + name + ", 95% interval, upper", rate, rate.upper()));
            lines.add(new Line("Positivity, " + name + ", positive results", Kind.COUNT, rate.positives()));
            lines.add(new Line("Positivity, " + name + ", results counted", Kind.COUNT, rate.n()));
            if (rate.lowConfidence()) {
                lines.add(new Line("Positivity, " + name + ", note", Kind.TEXT, LOW_CONFIDENCE_NOTE));
            }
        });
        return lines;
    }

    private static Line rate(String label, WilsonInterval rate) {
        return bound(label, rate, rate.rate());
    }

    private static Line bound(String label, WilsonInterval rate, Double value) {
        return rate.suppressed() || value == null
                ? new Line(label, Kind.TEXT, NO_TESTS)
                : new Line(label, Kind.PERCENT, value);
    }

    private static Line hours(String label, Double minutes) {
        return minutes == null ? new Line(label, Kind.TEXT, NO_TESTS) : new Line(label, Kind.HOURS, minutes / 60);
    }
}
