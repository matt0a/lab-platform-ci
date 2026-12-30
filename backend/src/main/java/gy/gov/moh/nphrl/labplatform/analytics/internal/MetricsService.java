package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.analytics.Descriptive;
import gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison;
import gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison.Window;
import gy.gov.moh.nphrl.labplatform.analytics.RollupReadiness;
import gy.gov.moh.nphrl.labplatform.analytics.internal.MetricResponse.Point;
import gy.gov.moh.nphrl.labplatform.analytics.internal.MetricResponse.QcPrecision;
import gy.gov.moh.nphrl.labplatform.analytics.internal.MetricResponse.QcStatus;
import gy.gov.moh.nphrl.labplatform.analytics.internal.MetricResponse.QcViolations;
import gy.gov.moh.nphrl.labplatform.analytics.internal.MetricResponse.Range;
import gy.gov.moh.nphrl.labplatform.analytics.internal.MetricResponse.Rate;
import gy.gov.moh.nphrl.labplatform.analytics.internal.MetricResponse.RuleCount;
import gy.gov.moh.nphrl.labplatform.analytics.internal.MetricResponse.Value;
import gy.gov.moh.nphrl.labplatform.analytics.internal.QcMetricsJdbc.LotValues;
import gy.gov.moh.nphrl.labplatform.analytics.internal.QcMetricsJdbc.RunCounts;
import gy.gov.moh.nphrl.labplatform.analytics.internal.QcMetricsJdbc.ViolationCounts;
import gy.gov.moh.nphrl.labplatform.analytics.internal.ResultMetricsJdbc.RollupSums;
import gy.gov.moh.nphrl.labplatform.analytics.internal.ResultMetricsJdbc.Turnaround;
import gy.gov.moh.nphrl.labplatform.config.ResultForms;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.TestLabel;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory.Department;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The named metrics (plan §2.8, step S2.5), for {@code GET /api/v1/metrics/{metric}} and the department dashboard.
 *
 * <ul>
 *   <li><b>Access.</b> The department is resolved by code among those the caller can see (404 otherwise, the same
 *       answer whether or not it exists) and needs {@code DASHBOARD_READ} there (403); {@code qc.*} metrics also need
 *       {@code QC_READ} there (403; S2.10a review); a test code is resolved within that department only (404
 *       otherwise). Every statement is scoped again in the SQL classes.
 *   <li><b>Readiness.</b> {@code results.*} need the rollups to be complete ({@link RollupReadiness}: 503 while they
 *       are built); {@code qc.*} need every stored QC reading to be evaluated (the QC readiness contract, checked in
 *       {@link QcMetricsJdbc}: 503 "QC results are being prepared").
 *   <li><b>Caching.</b> Only {@code results.*} go through {@link MetricCache} (keyed by the department's rollup version
 *       and the caller's scope); {@code qc.*} are read on every request (D29), so QC entry, re-evaluation and
 *       corrective actions show on the next request.
 *   <li><b>Where the data starts</b> (S2.16). Every {@code results.*} answer carries {@code dataFrom}, the first day with
 *       a stored result of the selected tests, read from the rollups inside the cache loader (department-scoped like
 *       the figures); {@code qc.*} answers carry null.
 * </ul>
 *
 * <p>Nothing here logs or returns a patient code, an accession number or a row id: values are aggregates.
 */
@Service
class MetricsService {

    static final String DEPARTMENT_NOT_FOUND = "Department not found.";
    static final String TEST_NOT_FOUND = "Test not found in this department.";
    static final String LOT_NOT_FOUND = "QC lot not found.";

    /**
     * The state of an aggregate response's QC section when the caller lacks {@code QC_READ} in the department (S2.10a
     * review): unavailable, like a section being prepared, with no values.
     */
    static final String QC_NOT_PERMITTED = "NOT_PERMITTED";

    private static final int REGIONS = 10;

    private final DepartmentDirectory directory;
    private final ResultForms forms;
    private final RollupReadiness rollupReadiness;
    private final MetricCache cache;
    private final ResultMetricsJdbc results;
    private final QcMetricsJdbc qc;
    private final Clock clock;
    private final NegativeDurationLog negativeDurations;

    MetricsService(
            DepartmentDirectory directory,
            ResultForms forms,
            RollupReadiness rollupReadiness,
            MetricCache cache,
            ResultMetricsJdbc results,
            QcMetricsJdbc qc,
            NegativeDurationLog negativeDurations,
            ObjectProvider<Clock> clock) {
        this.directory = directory;
        this.forms = forms;
        this.rollupReadiness = rollupReadiness;
        this.cache = cache;
        this.results = results;
        this.qc = qc;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
        this.negativeDurations = negativeDurations;
    }

    /**
     * One metric, from the request's text parameters.
     *
     * @throws org.springframework.web.ErrorResponseException 400 (field errors), 404 (metric, department, test or lot
     *     not found), 503 (statistics or QC results being prepared)
     * @throws org.springframework.security.access.AccessDeniedException (403) without {@code DASHBOARD_READ} in the
     *     department
     */
    @Transactional(readOnly = true)
    public MetricResponse metric(
            String metric,
            String department,
            String test,
            String range,
            String from,
            String to,
            String groupBy,
            String compare,
            String lot) {
        MetricQuery query =
                MetricQuery.parse(metric, department, test, range, from, to, groupBy, compare, lot, today());
        Target target = resolve(query.department()).withTest(query.test());
        return compute(target, query);
    }

    /** Today in Guyana, for the presets. */
    public LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), PeriodComparison.ZONE);
    }

    /**
     * The department {@code code} with its tests, if the caller can see it and holds {@code DASHBOARD_READ} there. Call
     * inside a transaction. An unknown or invisible department is 404; a restricted department withheld from the
     * caller's all-departments grant (S3b.1) is 403, like a visible one without {@code DASHBOARD_READ}.
     */
    public Target resolve(String code) {
        AccessContext access = AccessContextHolder.require();
        Department department = directory.findAll().stream()
                .filter(candidate -> candidate.code().equals(code))
                .filter(candidate -> access.knowsDepartment(candidate.id()))
                .findFirst()
                .orElseThrow(() -> Problems.notFound(DEPARTMENT_NOT_FOUND));
        access.requireDepartment(department.id(), Permission.DASHBOARD_READ);
        Map<UUID, TestLabel> tests = forms.labels(department.id()).tests();
        return new Target(department, tests, null);
    }

    /**
     * One metric for a resolved department and test (call inside a transaction). {@code qc.*} metrics need
     * {@code QC_READ} in the department (S2.10a review), checked before any readiness answer.
     *
     * @throws org.springframework.security.access.AccessDeniedException (403) for a {@code qc.*} metric without
     *     {@code QC_READ} in the department
     */
    public MetricResponse compute(Target target, MetricQuery query) {
        return compute(target, query, true);
    }

    /**
     * As {@link #compute(Target, MetricQuery)}, but never looks up or stores the metric cache, so every figure is read
     * in the caller's transaction (its snapshot). For the Director hub, which reads all its figures in one snapshot
     * (S2.10a review): a cache entry stored by another request meanwhile could hold a later state.
     */
    public MetricResponse computeUncached(Target target, MetricQuery query) {
        return compute(target, query, false);
    }

    /** Whether the caller may see the department's QC figures ({@code QC_READ} there). */
    static boolean canReadQc(Target target) {
        return AccessContextHolder.require().hasPermission(target.department().id(), Permission.QC_READ);
    }

    private MetricResponse compute(Target target, MetricQuery query, boolean cacheable) {
        Objects.requireNonNull(target, "target");
        Metric metric = query.metric();
        if (metric.isResults()) {
            rollupReadiness.requireReady();
            String parameters = query.cacheParameters(target.testsKey());
            // Only preset periods are stored: they are what many requests share. A custom period is computed for
            // its caller alone, so one-off ranges cannot fill the cache (S2.5 review).
            return cache.get(
                    metric.metricName(),
                    parameters,
                    Set.of(target.department().id()),
                    cacheable && query.period().preset() != null,
                    () -> metric.kind() == Metric.Kind.DURATION
                            ? turnaroundMetric(target, query)
                            : rollupMetric(target, query));
        }
        AccessContextHolder.require().requireDepartment(target.department().id(), Permission.QC_READ);
        return switch (metric.kind()) {
            case QC_STATUS -> qcStatus(target, query);
            case QC_VIOLATIONS -> qcViolations(target, query);
            case QC_PRECISION -> qcPrecision(target, query);
            default -> throw new IllegalStateException("not a QC metric");
        };
    }

    // ---- results.* ----

    private MetricResponse rollupMetric(Target target, MetricQuery query) {
        Window current = query.period().windows().current();
        Map<String, RollupSums> rows = results.rollupSums(
                target.department().id(), target.testIds(), current.firstDay(), current.lastDay(), query.groupBy());
        Value value = rollupValue(query.metric(), total(rows));
        Value previous = null;
        PeriodComparison change = null;
        if (query.comparePrevious()) {
            Window before = query.period().windows().previous();
            previous = rollupValue(
                    query.metric(),
                    total(results.rollupSums(
                            target.department().id(), target.testIds(), before.firstDay(), before.lastDay(), null)));
            change = compare(query.metric(), value, previous);
        }
        List<Point> series = series(
                target,
                query,
                bucket -> rollupValue(query.metric(), rows.getOrDefault(bucket, RollupSums.NONE)),
                bucket -> rows.getOrDefault(bucket, RollupSums.NONE).total() > 0);
        return response(target, query, value, previous, change, series, dataFrom(target));
    }

    private static RollupSums total(Map<String, RollupSums> rows) {
        return rows.values().stream().reduce(RollupSums.NONE, RollupSums::plus);
    }

    private static Value rollupValue(Metric metric, RollupSums sums) {
        return switch (metric) {
            case VOLUME -> Value.ofCount(sums.total());
            case POSITIVITY_RATE -> Value.ofRate(Rate.of(sums.positive(), sums.eligible()));
            case ABNORMAL_RATE -> Value.ofRate(Rate.of(sums.abnormal(), sums.total()));
            default -> throw new IllegalStateException("not a rollup metric");
        };
    }

    private MetricResponse turnaroundMetric(Target target, MetricQuery query) {
        Metric metric = query.metric();
        Window current = query.period().windows().current();
        Turnaround overall =
                turnaround(target, current, null, metric).getOrDefault(ResultMetricsJdbc.ALL, Turnaround.NONE);
        negativeDurations.report(target.department().id(), current, overall.negative());
        Value value = durationValue(overall);
        Value previous = null;
        PeriodComparison change = null;
        if (query.comparePrevious()) {
            Window before = query.period().windows().previous();
            previous = durationValue(
                    turnaround(target, before, null, metric).getOrDefault(ResultMetricsJdbc.ALL, Turnaround.NONE));
            change = compare(metric, value, previous);
        }
        List<Point> series = List.of();
        if (query.groupBy() != null) {
            Map<String, Turnaround> rows = turnaround(target, current, query.groupBy(), metric);
            series = series(
                    target,
                    query,
                    bucket -> durationValue(rows.getOrDefault(bucket, Turnaround.NONE)),
                    rows::containsKey);
        }
        return response(target, query, value, previous, change, series, dataFrom(target));
    }

    private Map<String, Turnaround> turnaround(Target target, Window window, Grouping grouping, Metric metric) {
        return results.turnaround(
                target.department().id(), target.testIds(), window.from(), window.to(), grouping, metric.fraction());
    }

    private static Value durationValue(Turnaround turnaround) {
        return Value.ofDuration(new MetricResponse.Duration(
                turnaround.n(), turnaround.minutes(), turnaround.unreleased(), turnaround.negative()));
    }

    private static PeriodComparison compare(Metric metric, Value current, Value previous) {
        return switch (metric.kind()) {
            case COUNT -> PeriodComparison.ofCounts(current.count(), previous.count());
            case RATE ->
                PeriodComparison.ofRates(current.rate().rate(), previous.rate().rate());
            case DURATION ->
                PeriodComparison.ofValues(
                        current.duration().minutes(), previous.duration().minutes());
            default -> throw new IllegalStateException("QC metrics have no comparison");
        };
    }

    /**
     * Where the stored data starts (plan S2.16): the first Guyana day of receipt with a stored result of the selected
     * tests (every test of the department, retired ones included, when none is selected), from the rollups, so it is
     * the same bucket as the volume series. Read inside the metric cache's loader, so it is cached under the same key
     * (the rollup version) as the figures it goes with. Null when there is no stored result.
     */
    private LocalDate dataFrom(Target target) {
        return results.firstDay(target.department().id(), target.testIds());
    }

    // ---- qc.* ----

    private MetricResponse qcStatus(Target target, MetricQuery query) {
        Window current = query.period().windows().current();
        Map<String, RunCounts> rows =
                qc.runStatus(target.department().id(), target.testIds(), current.from(), current.to(), query.groupBy());
        QcStatus total = rows.values().stream().map(MetricsService::status).reduce(QcStatus.NONE, QcStatus::plus);
        List<Point> series = series(
                target,
                query,
                bucket -> {
                    RunCounts counts = rows.get(bucket);
                    return Value.ofQcStatus(counts == null ? QcStatus.NONE : status(counts));
                },
                rows::containsKey);
        return response(target, query, Value.ofQcStatus(total), null, null, series, null);
    }

    private static QcStatus status(RunCounts counts) {
        return new QcStatus(
                counts.runs(),
                counts.accepted(),
                counts.warning(),
                counts.rejected(),
                counts.reviewOpen(),
                counts.reviewClosed());
    }

    private MetricResponse qcViolations(Target target, MetricQuery query) {
        Window current = query.period().windows().current();
        Map<String, ViolationCounts> rows = qc.violations(
                target.department().id(), target.testIds(), current.from(), current.to(), query.groupBy());
        ViolationCounts total = new ViolationCounts();
        rows.values().forEach(counts -> {
            total.add("readings", counts.readings());
            total.add("flagged", counts.flagged());
            QcMetricsJdbc.RULES.forEach(rule -> total.add("rule:" + rule, counts.rule(rule)));
        });
        List<Point> series = series(
                target,
                query,
                bucket -> Value.ofQcViolations(violations(rows.getOrDefault(bucket, new ViolationCounts()))),
                rows::containsKey);
        return response(target, query, Value.ofQcViolations(violations(total)), null, null, series, null);
    }

    private static QcViolations violations(ViolationCounts counts) {
        List<RuleCount> byRule = QcMetricsJdbc.RULES.stream()
                .map(rule -> new RuleCount(rule, counts.rule(rule)))
                .toList();
        long warnings = counts.rule(QcMetricsJdbc.WARNING_RULE);
        long rejections = byRule.stream()
                .filter(rule -> !rule.rule().equals(QcMetricsJdbc.WARNING_RULE))
                .mapToLong(RuleCount::count)
                .sum();
        return new QcViolations(counts.readings(), counts.flagged(), warnings, rejections, byRule);
    }

    private MetricResponse qcPrecision(Target target, MetricQuery query) {
        Window current = query.period().windows().current();
        UUID department = target.department().id();
        List<UUID> requested = query.lot() == null ? List.of() : List.of(query.lot());
        if (query.lot() != null && !qc.isNumericLot(department, target.testIds(), query.lot())) {
            throw Problems.notFound(LOT_NOT_FOUND);
        }
        List<QcPrecision> series = qc
                .lotValues(department, target.testIds(), query.lot() == null, requested, current.from(), current.to())
                .stream()
                .filter(lot -> query.lot() != null || lot.hasReadings() || inUse(lot, current))
                .map(lot -> precision(target, lot))
                .sorted(Comparator.comparing(QcPrecision::test)
                        .thenComparingInt(QcPrecision::level)
                        .thenComparing(QcPrecision::validFrom)
                        .thenComparing(QcPrecision::lotId))
                .toList();
        return response(target, query, Value.ofQcPrecision(series), null, null, List.of(), null);
    }

    /** Whether the lot was in use at some time in the window. */
    private static boolean inUse(LotValues lot, Window window) {
        return lot.validFrom().isBefore(window.to())
                && (lot.validTo() == null || lot.validTo().isAfter(window.from()));
    }

    private static QcPrecision precision(Target target, LotValues lot) {
        Descriptive statistics = Descriptive.of(lot.values());
        TestLabel test = target.tests().get(lot.testDefinitionId());
        return new QcPrecision(
                lot.lotId(),
                lot.lotNo(),
                test.code(),
                lot.level(),
                lot.targetMean().doubleValue(),
                lot.targetSd().doubleValue(),
                lot.validFrom(),
                lot.validTo(),
                statistics.n(),
                lot.rejectedValues().size(),
                statistics.mean(),
                statistics.sd(),
                statistics.cvPercent());
    }

    // ---- series and response ----

    /**
     * One point per bucket of the grouping, in order, every bucket present; empty without a grouping. By test, a retired
     * test (S2.15) is a point only when it has data in the period ({@code hasData}) or is the selected test: its stored
     * results keep their label, but it is never shown as an empty current figure.
     */
    private static List<Point> series(
            Target target, MetricQuery query, Function<String, Value> valueOf, Predicate<String> hasData) {
        if (query.groupBy() == null) {
            return List.of();
        }
        Window window = query.period().windows().current();
        List<Point> points = new ArrayList<>();
        switch (query.groupBy()) {
            case DAY -> {
                for (LocalDate day = window.firstDay(); !day.isAfter(window.lastDay()); day = day.plusDays(1)) {
                    points.add(new Point(day.toString(), null, day, day, valueOf.apply(day.toString())));
                }
            }
            case WEEK -> {
                LocalDate monday = window.firstDay().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                for (; !monday.isAfter(window.lastDay()); monday = monday.plusWeeks(1)) {
                    LocalDate first = monday.isBefore(window.firstDay()) ? window.firstDay() : monday;
                    LocalDate sunday = monday.plusDays(6);
                    LocalDate last = sunday.isAfter(window.lastDay()) ? window.lastDay() : sunday;
                    points.add(new Point(monday.toString(), null, first, last, valueOf.apply(monday.toString())));
                }
            }
            case REGION -> {
                for (int region = 1; region <= REGIONS; region++) {
                    String key = Integer.toString(region);
                    points.add(new Point(key, "Region " + region, null, null, valueOf.apply(key)));
                }
            }
            case TEST ->
                target.selectedTests().forEach((id, label) -> {
                    if (!label.retired() || target.selectedTest() != null || hasData.test(id.toString())) {
                        points.add(new Point(label.code(), label.name(), null, null, valueOf.apply(id.toString())));
                    }
                });
        }
        return points;
    }

    private static MetricResponse response(
            Target target,
            MetricQuery query,
            Value value,
            Value previous,
            PeriodComparison change,
            List<Point> series,
            LocalDate dataFrom) {
        PeriodComparison.Windows windows = query.period().windows();
        return new MetricResponse(
                query.metric().metricName(),
                target.department().code(),
                target.selectedTest(),
                range(windows.current(), query.period().preset()),
                query.comparePrevious() ? range(windows.previous(), null) : null,
                dataFrom,
                query.groupBy() == null ? null : query.groupBy().code(),
                value,
                previous,
                change == null ? null : MetricResponse.Change.of(change),
                series);
    }

    static Range range(Window window, String preset) {
        return new Range(window.firstDay(), window.lastDay(), window.days(), window.from(), window.to(), preset);
    }

    /**
     * A resolved department, its tests (all of them, configured or not), and the selected test.
     *
     * @param tests every test of the department by id
     * @param selectedTest the selected test's code, or null for every test
     */
    record Target(Department department, Map<UUID, TestLabel> tests, String selectedTest) {

        Target {
            tests = Map.copyOf(tests);
        }

        /**
         * The same department with {@code testCode} selected (null: every test).
         *
         * @throws org.springframework.web.ErrorResponseException 404 if the department has no such test
         */
        Target withTest(String testCode) {
            if (testCode == null) {
                return new Target(department, tests, null);
            }
            boolean known =
                    tests.values().stream().anyMatch(label -> label.code().equals(testCode));
            if (!known) {
                throw Problems.notFound(TEST_NOT_FOUND);
            }
            return new Target(department, tests, testCode);
        }

        /** The selected tests by id, ordered by code. */
        Map<UUID, TestLabel> selectedTests() {
            return tests.entrySet().stream()
                    .filter(entry ->
                            selectedTest == null || entry.getValue().code().equals(selectedTest))
                    .sorted(Map.Entry.comparingByValue(Comparator.comparing(TestLabel::code)))
                    .collect(Collectors.toMap(
                            Map.Entry::getKey,
                            Map.Entry::getValue,
                            (first, second) -> first,
                            java.util.LinkedHashMap::new));
        }

        /** The ids of the selected tests, ordered by code. */
        List<UUID> testIds() {
            return List.copyOf(selectedTests().keySet());
        }

        /** The selected test ids as cache-key text (a new test changes the key). */
        String testsKey() {
            return testIds().stream().map(UUID::toString).collect(Collectors.joining(","));
        }
    }
}
