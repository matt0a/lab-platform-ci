package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison;
import gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison.Window;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrFigures.AntibiogramRow;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrFigures.Bucket;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrFigures.CultureRow;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrFigures.IsolateRow;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrFigures.OrganismIsolateRow;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrMetricResponse.AmrPoint;
import gy.gov.moh.nphrl.labplatform.config.Antibiotics;
import gy.gov.moh.nphrl.labplatform.config.Facilities;
import gy.gov.moh.nphrl.labplatform.config.Facilities.Facility;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.IsolateTest;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.Vocabulary;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory.Department;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The AMR metrics (plan Stage 3b metric matrix and definitions, step S3b.7), for the Microbiology dashboard
 * ({@link AmrDashboardService}) and {@code GET /api/v1/metrics/amr.*} ({@link AmrMetricsController}), both S3b.9a.
 *
 * <ul>
 *   <li><b>Access first.</b> The department is resolved by code among those the caller knows (404 otherwise, the same
 *       answer whether or not it exists) and needs effective {@code DASHBOARD_READ} there (403: the Admin in
 *       Microbiology, whose all-departments grant does not cover the restricted department, S3b.1). Both checks run
 *       before any AMR query; the SQL class checks the scope again and binds the explicit allowed list.
 *   <li><b>Uncached, one snapshot.</b> Every figure is read from the raw rows on each request (like the QC metrics,
 *       D29) in one REPEATABLE READ transaction, so a culture shows on the next request after its save.
 *   <li><b>Facility.</b> An unknown or inactive facility code is 404. The first-isolate rule deduplicates nationally
 *       before the facility filter (plan, "First isolate").
 *   <li><b>Figures only (D51).</b> No antibiotic is ranked or recommended anywhere; {@code amr.antibiogram} names
 *       antibiotics only as reference data, in a fixed order that never depends on a figure.
 * </ul>
 *
 * <p>Nothing here logs or returns a patient code, an accession number, a patient key or a row id.
 */
@Service
class AmrMetricsService {

    static final String DEPARTMENT_NOT_FOUND = MetricsService.DEPARTMENT_NOT_FOUND;
    static final String NO_CULTURES = "This department has no culture results.";
    static final String FACILITY_NOT_FOUND = "Facility not found.";

    private final DepartmentDirectory directory;
    private final IsolateVocabularies vocabularies;
    private final Facilities facilities;
    private final AmrMetricsJdbc amr;
    private final Antibiotics antibiotics;
    private final Clock clock;

    AmrMetricsService(
            DepartmentDirectory directory,
            IsolateVocabularies vocabularies,
            Facilities facilities,
            AmrMetricsJdbc amr,
            Antibiotics antibiotics,
            ObjectProvider<Clock> clock) {
        this.directory = directory;
        this.vocabularies = vocabularies;
        this.facilities = facilities;
        this.amr = amr;
        this.antibiotics = antibiotics;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    /**
     * The validated parameters of one AMR metric.
     *
     * @param groupBy the grouping of the series, or null for a single value
     * @param facility facility code, or null for every facility (national)
     * @param specimen the specimen group the cultures are limited to ({@link AmrMetric#takesSpecimen()} metrics only,
     *     from a dashboard KPI, S3b.9a), or null for every specimen
     */
    record AmrQuery(
            AmrMetric metric,
            String department,
            ReportingPeriod period,
            AmrGrouping groupBy,
            String facility,
            String specimen) {

        AmrQuery {
            Objects.requireNonNull(metric, "metric");
            Objects.requireNonNull(department, "department");
            Objects.requireNonNull(period, "period");
            if (specimen != null && (!metric.takesSpecimen() || !AmrFigures.SPECIMENS.containsKey(specimen))) {
                throw new IllegalArgumentException("a specimen group of amr.cultures or amr.positivity only");
            }
        }

        AmrQuery(AmrMetric metric, String department, ReportingPeriod period, AmrGrouping groupBy, String facility) {
            this(metric, department, period, groupBy, facility, null);
        }

        /**
         * @throws org.springframework.web.ErrorResponseException 404 for an unknown metric; 400 with field errors
         *     (fixed messages, never the submitted value)
         */
        static AmrQuery parse(
                String metricName,
                String department,
                String range,
                String from,
                String to,
                String groupBy,
                String facility,
                LocalDate today) {
            AmrMetric metric =
                    AmrMetric.fromName(metricName).orElseThrow(() -> Problems.notFound(MetricQuery.METRIC_NOT_FOUND));
            List<FieldError> errors = new ArrayList<>();
            SharedParameters shared = sharedParameters(department, range, from, to, facility, today, errors);
            AmrGrouping grouping = null;
            if (groupBy != null && !groupBy.isBlank()) {
                grouping = AmrGrouping.fromCode(groupBy).orElse(null);
                if (grouping == null) {
                    errors.add(new FieldError("groupBy", "must be month, facility, specimen or organism"));
                } else if (!metric.supports(grouping)) {
                    errors.add(new FieldError("groupBy", "is not available for this metric"));
                    grouping = null;
                }
            }
            if (!errors.isEmpty()) {
                throw Problems.invalid(errors);
            }
            return new AmrQuery(metric, department, shared.period(), grouping, shared.facility());
        }
    }

    /**
     * The checks every AMR metric request shares ({@link AmrQuery#parse} and {@link OrganismsQuery#parse}), in one
     * place so the 400 messages of {@code amr.organisms} cannot drift from those of the other AMR metrics: the
     * department is required and at most {@link MetricQuery#MAX_CODE_LENGTH} characters, a blank facility means every
     * facility and a facility code is at most as long, and the range follows {@link ReportingPeriod#parse}. Errors are
     * added to {@code errors} with fixed messages (never the submitted value); the caller throws once all are in.
     */
    private static SharedParameters sharedParameters(
            String department,
            String range,
            String from,
            String to,
            String facility,
            LocalDate today,
            List<FieldError> errors) {
        if (department == null || department.isBlank()) {
            errors.add(new FieldError("department", "is required"));
        } else if (department.length() > MetricQuery.MAX_CODE_LENGTH) {
            errors.add(new FieldError("department", "is too long"));
        }
        String facilityCode = facility == null || facility.isBlank() ? null : facility;
        if (facilityCode != null && facilityCode.length() > MetricQuery.MAX_CODE_LENGTH) {
            errors.add(new FieldError("facility", "is too long"));
        }
        ReportingPeriod period = ReportingPeriod.parse(range, from, to, today, errors);
        return new SharedParameters(facilityCode, period);
    }

    /**
     * What {@link #sharedParameters} returns.
     *
     * @param facility facility code, or null for every facility
     * @param period the reporting period, or null when it had errors
     */
    private record SharedParameters(String facility, ReportingPeriod period) {}

    /**
     * One AMR metric, from the request's text parameters, in one REPEATABLE READ snapshot.
     *
     * @throws org.springframework.web.ErrorResponseException 400 (field errors), 404 (metric, department, facility not
     *     found, or a department without cultures)
     * @throws org.springframework.security.access.AccessDeniedException (403) without {@code DASHBOARD_READ} in the
     *     department
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AmrMetricResponse metric(
            String metric, String department, String range, String from, String to, String groupBy, String facility) {
        return compute(AmrQuery.parse(metric, department, range, from, to, groupBy, facility, today()));
    }

    /**
     * The validated parameters of {@code amr.organisms} (plan S3b.15) and of {@code amr.antibiogram} (S3b.13): those of
     * the other AMR metrics without {@code groupBy}.
     *
     * @param facility facility code, or null for every facility (national)
     */
    record OrganismsQuery(String department, ReportingPeriod period, String facility) {

        OrganismsQuery {
            Objects.requireNonNull(department, "department");
            Objects.requireNonNull(period, "period");
        }

        /**
         * @throws org.springframework.web.ErrorResponseException 400 with field errors (fixed messages, never the
         *     submitted value), all of them together
         */
        static OrganismsQuery parse(
                String department, String range, String from, String to, String facility, LocalDate today) {
            List<FieldError> errors = new ArrayList<>();
            SharedParameters shared = sharedParameters(department, range, from, to, facility, today, errors);
            if (!errors.isEmpty()) {
                throw Problems.invalid(errors);
            }
            return new OrganismsQuery(department, shared.period(), shared.facility());
        }
    }

    /**
     * {@code amr.organisms} (plan S3b.15): first isolates per organism by specimen group and month, from the request's
     * text parameters, in one REPEATABLE READ snapshot. Authorisation runs first, then the department's culture tests,
     * then the facility, then the one isolate query. Uncached, like every AMR metric.
     *
     * @throws org.springframework.web.ErrorResponseException 400 (field errors), 404 (department or facility not
     *     found, or a department without cultures)
     * @throws org.springframework.security.access.AccessDeniedException (403) without {@code DASHBOARD_READ} in the
     *     department
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AmrOrganismsResponse organisms(String department, String range, String from, String to, String facility) {
        OrganismsQuery query = OrganismsQuery.parse(department, range, from, to, facility, today());
        Department resolved = authorised(query.department());
        List<IsolateTest> tests = vocabularies.forDepartment(resolved.id());
        if (tests.isEmpty()) {
            throw Problems.notFound(NO_CULTURES);
        }
        Facility filter = query.facility() == null ? null : activeFacility(query.facility());
        List<UUID> testIds = tests.stream().map(IsolateTest::testDefinitionId).toList();
        Map<UUID, Vocabulary> versions = new HashMap<>();
        tests.forEach(test -> versions.putAll(test.versions()));
        Window window = query.period().windows().current();

        List<OrganismIsolateRow> rows = amr.organismIsolates(
                resolved.id(), testIds, window.from(), window.to(), filter == null ? null : filter.id());
        AmrFigures.Organisms figures =
                AmrFigures.organisms(rows, AmrFigures.monthBuckets(window.firstDay(), window.lastDay()), versions);
        return new AmrOrganismsResponse(
                AmrOrganismsResponse.METRIC,
                resolved.code(),
                MetricsService.range(window, query.period().preset()),
                filter == null ? null : filter.code(),
                figures.total(),
                figures.months(),
                figures.organisms(),
                figures.topFive());
    }

    /**
     * {@code amr.antibiogram} (plan S3b.13): per organism group with an antibiotic panel in the current culture form
     * version, per organism with a first isolate and per antibiotic of the panel, the first isolates tested and the
     * share recorded S, from the request's text parameters (those of {@code amr.organisms}, with its checks), in one
     * REPEATABLE READ snapshot. Uncached, like every AMR metric.
     *
     * @throws org.springframework.web.ErrorResponseException 400 (field errors), 404 (department or facility not
     *     found, or a department without cultures)
     * @throws org.springframework.security.access.AccessDeniedException (403) without {@code DASHBOARD_READ} in the
     *     department
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AmrAntibiogramResponse antibiogram(
            String department, String range, String from, String to, String facility) {
        OrganismsQuery query = OrganismsQuery.parse(department, range, from, to, facility, today());
        return computeAntibiogram(query.department(), query.period(), query.facility());
    }

    /**
     * {@code amr.antibiogram} for validated parameters; call inside a REPEATABLE READ transaction (the SQL refuses
     * otherwise). Authorisation runs first, then the department's culture tests, then the facility (404 for an unknown
     * or inactive one), then the one statement ({@code AmrMetricsJdbc.ANTIBIOGRAM}); the figures are
     * {@link AmrFigures#antibiogram}, with names and AWaRe groups from the antibiotic reference list.
     *
     * @param facilityCode an active facility's code, or null for every facility (national)
     */
    public AmrAntibiogramResponse computeAntibiogram(
            String departmentCode, ReportingPeriod period, String facilityCode) {
        Department department = authorised(departmentCode);
        List<IsolateTest> tests = vocabularies.forDepartment(department.id());
        if (tests.isEmpty()) {
            throw Problems.notFound(NO_CULTURES);
        }
        Facility filter = facilityCode == null ? null : activeFacility(facilityCode);
        List<UUID> testIds = tests.stream().map(IsolateTest::testDefinitionId).toList();
        Map<UUID, Vocabulary> versions = new HashMap<>();
        tests.forEach(test -> versions.putAll(test.versions()));
        Window window = period.windows().current();

        List<AntibiogramRow> rows = amr.antibiogram(
                department.id(), testIds, window.from(), window.to(), filter == null ? null : filter.id());
        AmrFigures.Antibiogram figures = AmrFigures.antibiogram(rows, versions, antibiotics);
        return new AmrAntibiogramResponse(
                AmrAntibiogramResponse.METRIC,
                department.code(),
                MetricsService.range(window, period.preset()),
                filter == null ? null : filter.code(),
                figures.minimumTested(),
                figures.breakpoints(),
                figures.awareEdition(),
                figures.illustrativePanel(),
                figures.unpanelledFirstIsolates(),
                figures.excludedNonUrine(),
                figures.panels());
    }

    /** Today in Guyana, for the presets. */
    public LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), PeriodComparison.ZONE);
    }

    /**
     * One AMR metric for validated parameters; call inside a REPEATABLE READ transaction (the SQL refuses otherwise).
     * Authorisation runs first, before any AMR query.
     */
    public AmrMetricResponse compute(AmrQuery query) {
        Department department = authorised(query.department());
        List<IsolateTest> tests = vocabularies.forDepartment(department.id());
        if (tests.isEmpty()) {
            throw Problems.notFound(NO_CULTURES);
        }
        Facility facility = query.facility() == null ? null : activeFacility(query.facility());
        List<UUID> testIds = tests.stream().map(IsolateTest::testDefinitionId).toList();
        Map<UUID, Vocabulary> versions = new HashMap<>();
        tests.forEach(test -> versions.putAll(test.versions()));
        Window window = query.period().windows().current();
        UUID facilityId = facility == null ? null : facility.id();

        AmrMetric metric = query.metric();
        List<CultureRow> cultures = metric.countsFirstIsolates()
                ? List.of()
                : amr.cultures(department.id(), testIds, window.from(), window.to(), facilityId);
        if (query.specimen() != null) {
            cultures = cultures.stream()
                    .filter(row -> row.specimen().equals(query.specimen()))
                    .toList();
        }
        List<IsolateRow> isolates = metric.countsFirstIsolates()
                ? amr.firstIsolates(department.id(), testIds, window.from(), window.to(), facilityId)
                : List.of();

        List<AmrPoint> series = List.of();
        if (query.groupBy() != null) {
            List<Bucket> buckets = buckets(query.groupBy(), window, facility, cultures, isolates, versions);
            series = AmrFigures.series(metric, query.groupBy(), buckets, cultures, isolates, versions);
        }
        return new AmrMetricResponse(
                metric.metricName(),
                department.code(),
                MetricsService.range(window, query.period().preset()),
                facility == null ? null : facility.code(),
                query.specimen(),
                query.groupBy() == null ? null : query.groupBy().code(),
                AmrFigures.value(metric, cultures, isolates, versions),
                series);
    }

    /** The department {@code code}, if the caller knows it (404) and holds {@code DASHBOARD_READ} there (403). */
    public Department authorised(String code) {
        AccessContext access = AccessContextHolder.require();
        Department department = directory.findAll().stream()
                .filter(candidate -> candidate.code().equals(code))
                .filter(candidate -> access.knowsDepartment(candidate.id()))
                .findFirst()
                .orElseThrow(() -> Problems.notFound(DEPARTMENT_NOT_FOUND));
        access.requireDepartment(department.id(), Permission.DASHBOARD_READ);
        return department;
    }

    /** The active facility {@code code}; 404 for an unknown or inactive one. Call after {@link #authorised}. */
    public Facility activeFacility(String code) {
        return facilities
                .findByCode(code)
                .filter(Facility::active)
                .orElseThrow(() -> Problems.notFound(FACILITY_NOT_FOUND));
    }

    private List<Bucket> buckets(
            AmrGrouping grouping,
            Window window,
            Facility facility,
            List<CultureRow> cultures,
            List<IsolateRow> isolates,
            Map<UUID, Vocabulary> versions) {
        return switch (grouping) {
            case MONTH -> AmrFigures.monthBuckets(window.firstDay(), window.lastDay());
            case SPECIMEN -> AmrFigures.specimenBuckets();
            case ORGANISM -> AmrFigures.organismBuckets(isolates, versions);
            case FACILITY -> {
                Set<String> withData = cultures.stream()
                        .map(row -> AmrFigures.facilityKey(row.facility()))
                        .collect(Collectors.toCollection(HashSet::new));
                isolates.forEach(row -> withData.add(AmrFigures.facilityKey(row.facility())));
                yield AmrFigures.facilityBuckets(facilities.list(true), facility, withData);
            }
        };
    }
}
