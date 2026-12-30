package gy.gov.moh.nphrl.labplatform.exports.internal;

import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries;
import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries;
import gy.gov.moh.nphrl.labplatform.analytics.ReportingPeriods;
import gy.gov.moh.nphrl.labplatform.analytics.ReportingPeriods.Period;
import gy.gov.moh.nphrl.labplatform.analytics.ResultSummary;
import gy.gov.moh.nphrl.labplatform.config.Antibiotics;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards.Dashboard;
import gy.gov.moh.nphrl.labplatform.config.Facilities;
import gy.gov.moh.nphrl.labplatform.config.Facilities.Facility;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.IsolateTest;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.Organism;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.Vocabulary;
import gy.gov.moh.nphrl.labplatform.config.PositivityRules;
import gy.gov.moh.nphrl.labplatform.config.PositivityRules.PositivityRule;
import gy.gov.moh.nphrl.labplatform.config.ResultForms;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.TestLabel;
import gy.gov.moh.nphrl.labplatform.exports.ExportGenerated;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory.Department;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;

/**
 * {@code GET /api/v1/exports/{format}} (plan S3.1): one department's results of a period as a CSV or Excel file,
 * de-identified by default.
 *
 * <ul>
 *   <li><b>Population</b> (plan S3.1, amended after Codex round 1). Every result the dashboard's metrics count for the
 *       period: received in it, released or not. The summary's figures follow the metrics' definitions exactly
 *       ({@link ResultSummary}): volume, abnormal rate and positivity count every result; turnaround uses released
 *       results only and counts the others.
 *   <li><b>Access.</b> {@code EXPORT} in the department (Admin, Director, Lab head; Data entry has it nowhere): 403
 *       otherwise, also for a department the caller cannot see (the department list is not secret; the rows are). An
 *       unknown department or format is 404.
 *   <li><b>One snapshot.</b> Everything is read in one REPEATABLE READ transaction: the row count first, then the rows,
 *       from which the summary is computed ({@link ResultSummary}, the definitions of the {@code results.*} metrics),
 *       so the summary always agrees with the data, even while a rollup update is still pending.
 *   <li><b>Limit.</b> More rows than {@code labplatform.exports.max-rows} gives 422 "Choose a shorter time range."
 *       before any file is written.
 *   <li><b>Generation.</b> The file is written completely into memory (the limit bounds it) before anything is sent,
 *       so a failure part-way gives a 500 Problem Details answer, never a truncated file. The caller sends it from that
 *       buffer without copying it; {@link ExportSlots} bounds how many are generated at once (in all, and per user).
 *   <li><b>Audit.</b> After the last row was written, {@link ExportGenerated} is published in this transaction and the
 *       audit log records {@code EXPORT_CREATED} with it (department, format, period, row count; no content). A refused
 *       export or a generation failure records nothing.
 * </ul>
 *
 * <p><b>Microbiology cultures</b> (plan S3b.12). A department whose dashboard is an AMR dashboard (today {@code micro})
 * gets the culture layout instead ({@link CultureColumn}): one row per culture of its isolate tests, optionally for one
 * facility ({@code facility}), and an Excel summary with the dashboard's own figures ({@link AmrSummaries}, in this
 * snapshot, after the row count and before the first row is written). Order of checks: field errors (400), unknown
 * department (404), no {@code EXPORT} there (403), a facility on an export without the culture layout (400, field
 * {@code facility}), an unknown or inactive facility (404 "Facility not found."), too many rows (422). None of them is
 * audited. The audit entry records the facility ({@link ExportGenerated#facilityCode()}).
 *
 * <p><b>PDF summary</b> (plan S3.10, {@code format=pdf}). The dashboard's own key figures and the tables behind them,
 * without rows: for a results department from {@link DashboardSummaries} on two pages, for Microbiology from
 * {@link AmrSummaries} (with the cultures by month and, from page 3, the antibiogram; its page count comes from the
 * layout, plan S3b.13, D118), in this snapshot, written by {@link SummaryPdfWriter}. The same
 * checks in the same order (format, field errors, department, access, facility), then 503 "Statistics are being
 * prepared" for a results department while the rollups are built; no row limit (no rows), but a transaction time limit
 * ({@link #exportPdf}, {@value #PDF_TIMEOUT_SECONDS} seconds; 503 "Exports are busy" when reached). The audit entry's
 * row count is the results or cultures the figures cover.
 *
 * <p>Logs carry the department code, format, facility code, row count, pages and time only: never a patient code, an
 * accession number or any file content.
 */
@Service
class ExportService {

    private static final Logger log = LoggerFactory.getLogger(ExportService.class);

    /** Longer department codes are never looked up (column and CHECK limits). */
    static final int MAX_CODE_LENGTH = 64;

    /** The PDF summary's transaction time limit (privacy review S3.10 U1c, S2): with table statistics it takes < 1 s. */
    static final int PDF_TIMEOUT_SECONDS = 60;

    private final DepartmentDirectory directory;
    private final ResultForms forms;
    private final PositivityRules positivityRules;
    private final ReportingPeriods periods;
    private final ExportJdbc jdbc;
    private final ExportWriters writers;
    private final ExportProperties properties;
    private final ApplicationEventPublisher events;
    private final DepartmentDashboards dashboards;
    private final Facilities facilities;
    private final IsolateVocabularies vocabularies;
    private final AmrSummaries amrSummaries;
    private final CultureWriters cultureWriters;
    private final DashboardSummaries dashboardSummaries;
    private final SummaryPdfWriter pdfWriter;
    private final Antibiotics antibiotics;

    ExportService(
            DepartmentDirectory directory,
            ResultForms forms,
            PositivityRules positivityRules,
            ReportingPeriods periods,
            ExportJdbc jdbc,
            ExportWriters writers,
            ExportProperties properties,
            ApplicationEventPublisher events,
            DepartmentDashboards dashboards,
            Facilities facilities,
            IsolateVocabularies vocabularies,
            AmrSummaries amrSummaries,
            CultureWriters cultureWriters,
            DashboardSummaries dashboardSummaries,
            SummaryPdfWriter pdfWriter,
            Antibiotics antibiotics) {
        this.directory = directory;
        this.forms = forms;
        this.positivityRules = positivityRules;
        this.periods = periods;
        this.jdbc = jdbc;
        this.writers = writers;
        this.properties = properties;
        this.events = events;
        this.dashboards = dashboards;
        this.facilities = facilities;
        this.vocabularies = vocabularies;
        this.amrSummaries = amrSummaries;
        this.cultureWriters = cultureWriters;
        this.dashboardSummaries = dashboardSummaries;
        this.pdfWriter = pdfWriter;
        this.antibiotics = antibiotics;
    }

    /**
     * The export of one department and period, and for a culture export optionally one facility.
     *
     * @param facility a facility code (culture exports only); null or blank for all facilities
     * @throws org.springframework.security.access.AccessDeniedException (403) without {@code EXPORT} in the department
     * @param formatCode {@code csv}, {@code xlsx} or {@code pdf} (the PDF summary, plan S3.10)
     * @throws org.springframework.web.ErrorResponseException 400 (field errors, or a facility on an export without the
     *     culture layout), 404 (format, department or facility not found), 422 (too many rows; never for a PDF), 500
     *     (the file could not be generated), 503 (a results PDF while the rollups are built)
     */
    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public ExportFile export(
            String formatCode, String departmentCode, String range, String from, String to, String facility) {
        return run(false, formatCode, departmentCode, range, from, to, facility);
    }

    /**
     * The PDF summary of one department and period (plan S3.10; the controller sends {@code format=pdf} here): the same
     * checks in the same order as {@link #export}, in a REPEATABLE READ transaction limited to
     * {@value #PDF_TIMEOUT_SECONDS} seconds, so a slow summary (for example on tables without statistics) cannot hold
     * an export slot and its snapshot for minutes (privacy review S3.10 U1c, S2). CSV and Excel keep their transaction
     * without a limit: their size is bounded by {@code max-rows}, and a limit there would change reviewed behaviour.
     *
     * <p>The limit reaches every query of the summary: {@code JpaTransactionManager} gives the transaction's JDBC
     * connection holder and entity manager holder the deadline, {@code JdbcTemplate} (under {@code JdbcClient}) sets
     * each statement's query timeout to the time left ({@code DataSourceUtils.applyTimeout}) and refuses a statement
     * after the deadline ({@code TransactionTimedOutException}); a statement cancelled by its timeout (SQLSTATE 57014) is
     * translated to {@code QueryTimeoutException} (Spring Framework 7.0). Either answers 503 "Exports are busy" with
     * {@code Retry-After}, as when every slot is taken: the exception class only in the log, nothing audited.
     *
     * @throws org.springframework.web.ErrorResponseException as {@link #export}, and 503 when the time limit is reached
     */
    @Transactional(isolation = Isolation.REPEATABLE_READ, timeout = PDF_TIMEOUT_SECONDS)
    public ExportFile exportPdf(String departmentCode, String range, String from, String to, String facility) {
        try {
            return run(true, SummaryPdf.FORMAT, departmentCode, range, from, to, facility);
        } catch (RuntimeException failure) {
            if (!timedOut(failure)) {
                throw failure;
            }
            // Outside the summary's own reads (those name the department): the class only.
            log.warn(
                    "Export timed out: format={}, cause={}",
                    SummaryPdf.FORMAT,
                    failure.getClass().getName());
            throw ExportProblems.busy();
        }
    }

    private ExportFile run(
            boolean pdf,
            String formatCode,
            String departmentCode,
            String range,
            String from,
            String to,
            String facility) {
        AccessContext access = AccessContextHolder.require();
        access.requirePermission(Permission.EXPORT);
        // The PDF summary (plan S3.10) is not an ExportFormat: the row writers' exhaustive switches stay as they are.
        // It comes only through exportPdf (its time limit); "pdf" given to export() is an unknown format (404).
        ExportFormat format = pdf
                ? null
                : ExportFormat.fromCode(formatCode)
                        .orElseThrow(() -> Problems.notFound(ExportProblems.FORMAT_NOT_FOUND));

        // 1. Every field error in one 400.
        List<FieldError> errors = new ArrayList<>();
        if (departmentCode == null || departmentCode.isBlank()) {
            errors.add(new FieldError("department", "is required"));
        } else if (departmentCode.length() > MAX_CODE_LENGTH) {
            errors.add(new FieldError("department", "is too long"));
        }
        String facilityCode = facility == null || facility.isBlank() ? null : facility;
        if (facilityCode != null && facilityCode.length() > MAX_CODE_LENGTH) {
            errors.add(new FieldError("facility", "is too long"));
        }
        Period period = periods.parse(range, from, to, errors);
        if (!errors.isEmpty()) {
            throw Problems.invalid(errors);
        }
        // 2. Unknown department: 404. 3. No EXPORT there: 403. Both before the facility is looked at, so a caller
        // without access cannot probe facility codes (plan S3b.12, the dashboard's order). A sealed department the
        // caller cannot see is unknown to it (main-application plan M3.6, section 5a (e)): the same 404 as a code that
        // does not exist, with nothing audited, never the 403 that would confirm it. Every other department keeps its
        // 403.
        Department department = directory.findAll().stream()
                .filter(candidate -> candidate.code().equals(departmentCode))
                .filter(candidate -> !candidate.sealed() || access.canSeeDepartment(candidate.id()))
                .findFirst()
                .orElseThrow(() -> Problems.notFound(ExportProblems.DEPARTMENT_NOT_FOUND));
        access.requireDepartment(department.id(), Permission.EXPORT);
        UUID actor = access.userId().orElseThrow(() -> new IllegalStateException("Exports are made by a user."));

        boolean cultures =
                dashboards.forDepartment(department.id()).map(Dashboard::amr).orElse(false);
        if (cultures) {
            return pdf
                    ? culturePdf(department, period, facilityCode, actor)
                    : cultureExport(format, department, period, facilityCode, actor);
        }
        if (!vocabularies.forDepartment(department.id()).isEmpty()) {
            // A department with culture tests whose AMR dashboard is missing from its config: fail closed, never fall
            // back to the S3.1 results layout (age band, region) for cultures (privacy review S3b.12).
            log.error("Export refused: department={}, cause=culture tests without an AMR dashboard", department.code());
            throw ExportProblems.failed();
        }
        // 4. A facility filter on an export that has none: refused, never ignored (an ignored filter would hand out a
        // file the user believes is filtered).
        if (facilityCode != null) {
            throw Problems.invalid("facility", ExportProblems.FACILITY_NOT_AVAILABLE);
        }
        if (pdf) {
            return resultsPdf(department, period, actor);
        }

        long started = System.nanoTime();
        long count = jdbc.count(
                department.id(), period.window().from(), period.window().to());
        if (count > properties.maxRows()) {
            throw ExportProblems.tooManyRows(properties.maxRows());
        }
        ExportSummary.Heading heading =
                new ExportSummary.Heading(department.code(), department.name(), period, periods.now());
        ExportFile file = generate(format, department, period, heading, count);
        events.publishEvent(new ExportGenerated(
                UuidV7.next(),
                department.id(),
                format.code(),
                period.preset(),
                period.window().firstDay(),
                period.window().lastDay(),
                file.rows(),
                actor,
                heading.generatedAt(),
                false,
                null));
        log.info(
                "Export generated: department={}, format={}, rows={}, millis={}",
                department.code(),
                format.code(),
                file.rows(),
                (System.nanoTime() - started) / 1_000_000);
        return file;
    }

    /** Writes the whole file into memory; any failure becomes a 500 with nothing handed out. */
    private ExportFile generate(
            ExportFormat format, Department department, Period period, ExportSummary.Heading heading, long count) {
        Map<UUID, TestLabel> tests = forms.labels(department.id()).tests();
        Map<UUID, PositivityRule> rules = new LinkedHashMap<>();
        Map<UUID, TestLabel> positivityTests = new LinkedHashMap<>();
        tests.entrySet().stream()
                .sorted(Map.Entry.comparingByValue(Comparator.comparing(TestLabel::code)))
                .forEach(entry -> {
                    PositivityRule rule = positivityRules
                            .forTest(department.id(), entry.getKey())
                            .orElse(PositivityRule.NONE);
                    rules.put(entry.getKey(), rule);
                    if (rule.hasPositivity()) {
                        positivityTests.put(entry.getKey(), entry.getValue());
                    }
                });

        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ExportFileWriter writer = writers.open(format, buffer)) {
            writer.begin(heading);
            ResultSummary.Accumulator figures = ResultSummary.accumulator(rules);
            Set<UUID> exportedTests = new HashSet<>();
            long rows = jdbc.stream(
                    department.id(), period.window().from(), period.window().to(), tests, row -> {
                        exportedTests.add(row.testDefinitionId());
                        figures.add(
                                row.testDefinitionId(),
                                row.interpretation(),
                                !row.flags().isEmpty(),
                                row.turnaroundMinutes());
                        try {
                            writer.row(row);
                        } catch (IOException failure) {
                            throw new UncheckedIOException(failure);
                        }
                    });
            if (rows != count) {
                // Impossible in one REPEATABLE READ snapshot; never hand out a file that disagrees with its count.
                throw new IllegalStateException("The export's rows changed while it was written.");
            }
            // A retired test (S2.15) has a positivity line only when the file holds its rows (ExportSummary).
            writer.finish(new ExportSummary(heading, rows, figures.summary(), positivityTests, exportedTests));
        } catch (IOException | RuntimeException failure) {
            // The class only: a message could quote data.
            log.error(
                    "Export failed: department={}, format={}, cause={}",
                    department.code(),
                    format.code(),
                    failure.getClass().getName());
            throw ExportProblems.failed();
        }
        String fileName = department.code() + "-" + period.window().firstDay() + "-"
                + period.window().lastDay() + "." + format.code();
        return new ExportFile(fileName, format.contentType(), buffer, count);
    }

    /**
     * The Microbiology culture export (plan S3b.12), for a department whose dashboard is an AMR dashboard: one row per
     * culture of its isolate tests received in the period, of one active facility or all, with the dashboard's own
     * figures as the summary. Called after the access checks, in the export's REPEATABLE READ transaction.
     */
    private ExportFile cultureExport(
            ExportFormat format, Department department, Period period, String facilityCode, UUID actor) {
        // 5. Unknown or inactive facility: 404, as the AMR API answers.
        Facility facility = facilityCode == null
                ? null
                : facilities
                        .findByCode(facilityCode)
                        .filter(Facility::active)
                        .orElseThrow(() -> Problems.notFound(ExportProblems.FACILITY_NOT_FOUND));
        List<IsolateTest> tests = vocabularies.forDepartment(department.id());
        if (tests.isEmpty()) {
            // The config reader requires an isolate test for an AMR dashboard: a configuration bug, never a file.
            log.error("Culture export refused: department={}, cause=no isolate test", department.code());
            throw ExportProblems.failed();
        }
        List<UUID> testIds = tests.stream().map(IsolateTest::testDefinitionId).toList();
        Map<UUID, Vocabulary> versions = new HashMap<>();
        tests.forEach(test -> versions.putAll(test.versions()));
        UUID facilityId = facility == null ? null : facility.id();

        long started = System.nanoTime();
        // 6. Too many rows: 422. The facility filter applies to the count.
        long count;
        try {
            count = jdbc.countCultures(
                    department.id(),
                    testIds,
                    period.window().from(),
                    period.window().to(),
                    facilityId);
        } catch (IllegalStateException inconsistent) {
            log.error(
                    "Export failed: department={}, format={}, cause={}",
                    department.code(),
                    format.code(),
                    inconsistent.getClass().getName());
            throw ExportProblems.failed();
        }
        if (count > properties.maxRows()) {
            throw ExportProblems.tooManyRows(properties.maxRows());
        }
        // The dashboard's figures, after the count and before the first row is written, so a refusal (403 without
        // DASHBOARD_READ) can never turn into a 500 halfway through a file.
        AmrSummaries.Summary figures;
        try {
            figures = amrSummaries.summarise(department.id(), period, facility == null ? null : facility.code());
        } catch (AccessDeniedException | ErrorResponseException refused) {
            // 403 and the Problem Details answers keep their status (nothing written, nothing audited).
            throw refused;
        } catch (RuntimeException failure) {
            // The class only: a message could quote data.
            log.error(
                    "Export failed: department={}, format={}, cause={}",
                    department.code(),
                    format.code(),
                    failure.getClass().getName());
            throw ExportProblems.failed();
        }
        CultureExportSummary.Heading heading = new CultureExportSummary.Heading(
                department.code(),
                department.name(),
                facility == null ? null : new CultureExportSummary.FacilityName(facility.code(), facility.name()),
                period,
                periods.now());

        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (CultureFileWriter writer = cultureWriters.open(format, buffer)) {
            writer.begin(heading);
            CultureRows mapper = new CultureRows(facilities.list(true), versions);
            long rows = jdbc.streamCultures(
                    department.id(),
                    testIds,
                    period.window().from(),
                    period.window().to(),
                    facilityId,
                    record -> {
                        try {
                            writer.row(mapper.row(record));
                        } catch (IOException failure) {
                            throw new UncheckedIOException(failure);
                        }
                    });
            if (rows != count) {
                // Impossible in one REPEATABLE READ snapshot; never hand out a file that disagrees with its count.
                throw new IllegalStateException("The export's rows changed while it was written.");
            }
            if (mapper.unlistedOrganisms()) {
                // The class of problem only: no code, id or row number (a code could be anything stored).
                log.warn("Culture export: an isolate's organism code is not on its form version's list;"
                        + " the code was written in its organism cell");
            }
            writer.finish(new CultureExportSummary(heading, rows, figures));
        } catch (IOException | RuntimeException failure) {
            // The class only: a message could quote data.
            log.error(
                    "Export failed: department={}, format={}, cause={}",
                    department.code(),
                    format.code(),
                    failure.getClass().getName());
            throw ExportProblems.failed();
        }
        ExportFile file = new ExportFile(heading.fileName(format.code()), format.contentType(), buffer, count);
        events.publishEvent(new ExportGenerated(
                UuidV7.next(),
                department.id(),
                format.code(),
                period.preset(),
                period.window().firstDay(),
                period.window().lastDay(),
                file.rows(),
                actor,
                heading.generatedAt(),
                true,
                facility == null ? null : facility.code()));
        log.info(
                "Export generated: department={}, format={}, facility={}, rows={}, millis={}",
                department.code(),
                format.code(),
                facility == null ? "all" : facility.code(),
                file.rows(),
                (System.nanoTime() - started) / 1_000_000);
        return file;
    }

    /**
     * The PDF summary of a results department (plan S3.10): the dashboard's own figures for the period
     * ({@link DashboardSummaries}, in this snapshot, uncached), two pages (the layout's count), no rows, so no row limit. The audit row
     * counts the results the figures cover (the daily volume over every test). Called after the access checks and the
     * facility refusal.
     */
    private ExportFile resultsPdf(Department department, Period period, UUID actor) {
        long started = System.nanoTime();
        DashboardSummaries.Summary figures;
        try {
            figures = dashboardSummaries.summarise(department.id(), period);
        } catch (AccessDeniedException | ErrorResponseException refused) {
            // 403, 404 and 503 "Statistics are being prepared" keep their status (nothing written, nothing audited).
            throw refused;
        } catch (RuntimeException failure) {
            throw pdfProblem(department, failure);
        }
        Instant generatedAt = periods.now();
        LocalDate today = LocalDate.ofInstant(generatedAt, CultureExportSummary.GUYANA);
        long covered = figures.volume().days().stream()
                .mapToLong(DashboardSummaries.Day::count)
                .sum();
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        int pages;
        try {
            pages = pdfWriter.write(ResultsSummaryContent.of(department.name(), figures, generatedAt, today), buffer);
        } catch (IOException | RuntimeException failure) {
            throw pdfProblem(department, failure);
        }
        String fileName = department.code() + "-" + period.window().firstDay() + "-"
                + period.window().lastDay() + "." + SummaryPdf.FORMAT;
        ExportFile file = new ExportFile(fileName, SummaryPdf.MEDIA_TYPE, buffer, covered);
        events.publishEvent(new ExportGenerated(
                UuidV7.next(),
                department.id(),
                SummaryPdf.FORMAT,
                period.preset(),
                period.window().firstDay(),
                period.window().lastDay(),
                covered,
                actor,
                generatedAt,
                false,
                null));
        log.info(
                "Export generated: department={}, format={}, rows={}, pages={}, millis={}",
                department.code(),
                SummaryPdf.FORMAT,
                covered,
                pages,
                (System.nanoTime() - started) / 1_000_000);
        return file;
    }

    /**
     * Microbiology's PDF summary (plan S3.10): the Microbiology dashboard's own figures for the period and facility
     * ({@link AmrSummaries#summarise}), the cultures received by month ({@link AmrSummaries#culturesByMonth}) and the
     * antibiogram ({@link AmrSummaries#antibiogram}, plan S3b.13), all in this snapshot; no rollups are needed, as on
     * its dashboard. The log line's page count is the one the layout gave (three or more). The audit row counts the cultures the figures cover
     * and records the facility. An unknown or inactive facility is 404, after the access checks.
     */
    private ExportFile culturePdf(Department department, Period period, String facilityCode, UUID actor) {
        Facility facility = facilityCode == null
                ? null
                : facilities
                        .findByCode(facilityCode)
                        .filter(Facility::active)
                        .orElseThrow(() -> Problems.notFound(ExportProblems.FACILITY_NOT_FOUND));
        String code = facility == null ? null : facility.code();
        long started = System.nanoTime();
        AmrSummaries.Summary figures;
        List<AmrSummaries.Month> months;
        AmrSummaries.Antibiogram antibiogram;
        try {
            figures = amrSummaries.summarise(department.id(), period, code);
            months = amrSummaries.culturesByMonth(department.id(), period, code);
            // After the months, in the same snapshot (plan S3b.13, U6c): the antibiogram pages.
            antibiogram = amrSummaries.antibiogram(department.id(), period, code);
        } catch (AccessDeniedException | ErrorResponseException refused) {
            throw refused;
        } catch (RuntimeException failure) {
            throw pdfProblem(department, failure);
        }
        CultureExportSummary.Heading heading = new CultureExportSummary.Heading(
                department.code(),
                department.name(),
                facility == null ? null : new CultureExportSummary.FacilityName(facility.code(), facility.name()),
                period,
                periods.now());
        long covered = months.stream().mapToLong(AmrSummaries.Month::count).sum();
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        int pages;
        try {
            // The reference list gives the key's order only; every name comes from the antibiogram's answer.
            List<String> referenceOrder = antibiotics.list().stream()
                    .map(Antibiotics.Antibiotic::code)
                    .toList();
            pages = pdfWriter.write(
                    CultureSummaryContent.of(heading, figures, months, antibiogram, referenceOrder), buffer);
        } catch (IOException | RuntimeException failure) {
            throw pdfProblem(department, failure);
        }
        ExportFile file = new ExportFile(heading.fileName(SummaryPdf.FORMAT), SummaryPdf.MEDIA_TYPE, buffer, covered);
        events.publishEvent(new ExportGenerated(
                UuidV7.next(),
                department.id(),
                SummaryPdf.FORMAT,
                period.preset(),
                period.window().firstDay(),
                period.window().lastDay(),
                covered,
                actor,
                heading.generatedAt(),
                true,
                code));
        log.info(
                "Export generated: department={}, format={}, facility={}, rows={}, pages={}, millis={}",
                department.code(),
                SummaryPdf.FORMAT,
                code == null ? "all" : code,
                covered,
                pages,
                (System.nanoTime() - started) / 1_000_000);
        return file;
    }

    /**
     * A PDF that could not be made: 503 "Exports are busy" when the transaction's time limit was reached
     * ({@link #exportPdf}), otherwise 500; the class only in the log either way (a message could quote data).
     */
    private ErrorResponseException pdfProblem(Department department, Exception failure) {
        if (timedOut(failure)) {
            log.warn(
                    "Export timed out: department={}, format={}, cause={}",
                    department.code(),
                    SummaryPdf.FORMAT,
                    failure.getClass().getName());
            return ExportProblems.busy();
        }
        return pdfFailed(department, failure);
    }

    /**
     * Whether {@code failure} (or one of its causes) is the transaction's time limit: a statement refused after the
     * deadline, or one cancelled by its query timeout.
     */
    static boolean timedOut(Throwable failure) {
        Throwable cause = failure;
        for (int depth = 0; cause != null && depth < 16; depth++, cause = cause.getCause()) {
            if (cause instanceof TransactionTimedOutException || cause instanceof QueryTimeoutException) {
                return true;
            }
        }
        return false;
    }

    /** A PDF that could not be made: the class only in the log (a message could quote data), a 500 to the caller. */
    private ErrorResponseException pdfFailed(Department department, Exception failure) {
        log.error(
                "Export failed: department={}, format={}, cause={}",
                department.code(),
                SummaryPdf.FORMAT,
                failure.getClass().getName());
        return ExportProblems.failed();
    }

    /**
     * Turns the cultures as read into file rows: the facility's code and name from {@code Facilities} (never from the
     * request), each organism by its name in the result's own form version. An organism code that version's list does
     * not have is written as the code itself, as the dashboard labels it ({@code AmrFigures.organismBuckets}), and
     * noted for one warning; a culture with isolates whose form version has no isolate vocabulary at all fails the
     * export, as the dashboard's figures do.
     */
    private static final class CultureRows {

        private final Map<UUID, Facility> facilities = new HashMap<>();
        private final Map<UUID, Vocabulary> versions;
        private boolean unlisted;

        CultureRows(List<Facility> facilities, Map<UUID, Vocabulary> versions) {
            facilities.forEach(facility -> this.facilities.put(facility.id(), facility));
            this.versions = versions;
        }

        CultureExportRow row(ExportJdbc.CultureRecord culture) {
            Facility facility = null;
            if (culture.facilityId() != null) {
                facility = facilities.get(culture.facilityId());
                if (facility == null) {
                    throw new IllegalStateException("An exported culture names a facility that is not listed.");
                }
            }
            List<CultureExportRow.Isolate> isolates = new ArrayList<>();
            if (!culture.isolates().isEmpty()) {
                Vocabulary vocabulary = versions.get(culture.formSchemaId());
                if (vocabulary == null) {
                    throw new IllegalStateException("An isolate's form version has no isolate vocabulary.");
                }
                int expected = 1;
                for (ExportJdbc.StoredIsolate isolate : culture.isolates()) {
                    if (isolate.position() != expected++) {
                        throw new IllegalStateException("A culture's isolates are not numbered from 1 in order.");
                    }
                    String organism = vocabulary
                            .organism(isolate.organismCode())
                            .map(Organism::label)
                            .orElse(null);
                    if (organism == null) {
                        unlisted = true;
                        organism = isolate.organismCode();
                    }
                    isolates.add(
                            new CultureExportRow.Isolate(organism, isolate.screenComplete(), isolate.phenotypes()));
                }
            }
            return new CultureExportRow(
                    culture.row(),
                    facility == null ? null : facility.code(),
                    facility == null ? null : facility.name(),
                    culture.specimen(),
                    culture.category(),
                    culture.receivedAt(),
                    culture.enteredAt(),
                    culture.sex(),
                    isolates,
                    culture.synthetic());
        }

        boolean unlistedOrganisms() {
            return unlisted;
        }
    }
}
