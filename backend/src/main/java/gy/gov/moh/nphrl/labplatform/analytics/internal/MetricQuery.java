package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.shared.Problems;
import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.web.ErrorResponseException;

/**
 * The validated parameters of {@code GET /api/v1/metrics/{metric}} (plan S2.5). Parameters arrive as text and are
 * checked here, so every problem is a 404 (unknown metric) or a 400 with field errors and fixed messages, never the
 * submitted value.
 *
 * @param metric the metric
 * @param department department code (resolved and checked by the service)
 * @param test test code, or null for every test of the department
 * @param period the current and previous windows
 * @param groupBy the grouping of the series, or null for a single value
 * @param comparePrevious true to compare with the previous period of the same length
 * @param lot the QC lot of {@code qc.precision}, or null for every numeric lot of the department (or test)
 */
record MetricQuery(
        Metric metric,
        String department,
        String test,
        ReportingPeriod period,
        Grouping groupBy,
        boolean comparePrevious,
        UUID lot) {

    static final String METRIC_NOT_FOUND = "Metric not found.";

    /** Longer codes are never looked up (column and CHECK limits). */
    static final int MAX_CODE_LENGTH = 64;

    MetricQuery {
        Objects.requireNonNull(metric, "metric");
        Objects.requireNonNull(department, "department");
        Objects.requireNonNull(period, "period");
    }

    /**
     * @param today today in Guyana (for the presets)
     * @throws ErrorResponseException 404 for an unknown metric; 400 with {@code errors: [{field, message}]}
     */
    static MetricQuery parse(
            String metricName,
            String department,
            String test,
            String range,
            String from,
            String to,
            String groupBy,
            String compare,
            String lot,
            LocalDate today) {
        Metric metric = Metric.fromName(metricName).orElseThrow(() -> Problems.notFound(METRIC_NOT_FOUND));
        List<FieldError> errors = new ArrayList<>();
        if (department == null || department.isBlank()) {
            errors.add(new FieldError("department", "is required"));
        } else if (department.length() > MAX_CODE_LENGTH) {
            errors.add(new FieldError("department", "is too long"));
        }
        String testCode = test == null || test.isBlank() ? null : test;
        if (testCode != null && testCode.length() > MAX_CODE_LENGTH) {
            errors.add(new FieldError("test", "is too long"));
        }
        ReportingPeriod period = ReportingPeriod.parse(range, from, to, today, errors);
        Grouping grouping = grouping(metric, groupBy, errors);
        boolean comparePrevious = compare(metric, compare, errors);
        UUID lotId = lot(metric, lot, errors);
        if (!errors.isEmpty()) {
            throw Problems.invalid(errors);
        }
        return new MetricQuery(metric, department, testCode, period, grouping, comparePrevious, lotId);
    }

    /** The same metric request for one dashboard entry (configuration already validated at startup). */
    static MetricQuery forDashboard(
            Metric metric, String department, String test, ReportingPeriod period, Grouping groupBy, boolean compare) {
        List<FieldError> errors = new ArrayList<>();
        if (groupBy != null && !metric.supports(groupBy)) {
            errors.add(new FieldError("groupBy", "is not available for this metric"));
        }
        if (compare && !metric.comparable()) {
            errors.add(new FieldError("compare", "is available for results metrics only"));
        }
        if (!errors.isEmpty()) {
            throw new IllegalStateException("A dashboard entry asks for something its metric cannot do.");
        }
        return new MetricQuery(metric, department, test, period, groupBy, compare, null);
    }

    private static Grouping grouping(Metric metric, String groupBy, List<FieldError> errors) {
        if (groupBy == null || groupBy.isBlank()) {
            return null;
        }
        Grouping grouping = Grouping.fromCode(groupBy).orElse(null);
        if (grouping == null) {
            errors.add(new FieldError("groupBy", "must be day, week, region or test"));
            return null;
        }
        if (!metric.supports(grouping)) {
            errors.add(new FieldError("groupBy", "is not available for this metric"));
            return null;
        }
        return grouping;
    }

    private static boolean compare(Metric metric, String compare, List<FieldError> errors) {
        if (compare == null || compare.isBlank()) {
            return false;
        }
        if (!compare.equals("previous")) {
            errors.add(new FieldError("compare", "must be previous"));
            return false;
        }
        if (!metric.comparable()) {
            errors.add(new FieldError("compare", "is available for results metrics only"));
            return false;
        }
        return true;
    }

    private static UUID lot(Metric metric, String lot, List<FieldError> errors) {
        if (lot == null || lot.isBlank()) {
            return null;
        }
        if (metric != Metric.QC_PRECISION) {
            errors.add(new FieldError("lot", "is available for qc.precision only"));
            return null;
        }
        if (lot.length() != 36) {
            errors.add(new FieldError("lot", "must be a QC lot id"));
            return null;
        }
        try {
            return UUID.fromString(lot);
        } catch (IllegalArgumentException notAUuid) {
            errors.add(new FieldError("lot", "must be a QC lot id"));
            return null;
        }
    }

    /**
     * The canonical text of every input but the department and the scope, for the cache key (the cache adds the
     * departments and the caller's scope itself).
     */
    String cacheParameters(String resolvedTests) {
        return "metric=" + metric.metricName()
                + ";test=" + (test == null ? "" : test)
                + ";tests=" + resolvedTests
                + ";preset=" + (period.preset() == null ? "" : period.preset())
                + ";first=" + period.windows().current().firstDay()
                + ";last=" + period.windows().current().lastDay()
                + ";groupBy=" + (groupBy == null ? "" : groupBy.code())
                + ";compare=" + comparePrevious;
    }
}
