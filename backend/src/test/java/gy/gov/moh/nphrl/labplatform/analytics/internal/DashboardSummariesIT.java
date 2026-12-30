package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static gy.gov.moh.nphrl.labplatform.analytics.internal.MetricsApiSupport.NewResult.numeric;
import static gy.gov.moh.nphrl.labplatform.analytics.internal.MetricsApiSupport.NewResult.qualitative;
import static gy.gov.moh.nphrl.labplatform.analytics.internal.MicroCultureFixtures.kp;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries;
import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries;
import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries.Day;
import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries.Kpi;
import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries.Summary;
import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries.Trend;
import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries.TrendKind;
import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries.Value;
import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries.Week;
import gy.gov.moh.nphrl.labplatform.analytics.ReportingPeriods;
import gy.gov.moh.nphrl.labplatform.analytics.StatisticsPreparingException;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards.Dashboard;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.qc.QcPreparationState;
import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.ErrorResponseException;
import tools.jackson.databind.JsonNode;

/**
 * Plan S3.10, U1a: the analytics API the PDF summary reads, against PostgreSQL, on hand-made fixtures in Guyana-day
 * windows of their own (rows U1-21 and U1-23).
 *
 * <ul>
 *   <li>{@link DashboardSummaries#summarise}: the dashboard's own KPI row, uncached, equal to
 *       {@code GET /departments/{code}/dashboard} for every KPI of both results departments; the daily volume and the
 *       weekly trend equal the metric endpoints; only the file's own tests are queried; refusals exactly as the
 *       dashboard's; one REPEATABLE READ snapshot, held between the KPI row and the series while a result commits; the
 *       metric cache is never read or written.
 *   <li>{@link AmrSummaries#culturesByMonth}: equal to {@code GET /metrics/amr.cultures?groupBy=month&facility=}, its
 *       months summing to the cultures KPI, refused as {@link AmrSummaries#summarise} refuses.
 * </ul>
 *
 * <p>Synthetic only: coded patients, role logins, illustrative facility codes.
 */
class DashboardSummariesIT extends MetricsApiSupport {

    private static final String MICRO_HEAD = "micro.head";
    private static final UUID MICRO = SeededDepartments.MICRO_ID;

    /** Spy on the metric layer: the hold point of the one-snapshot test, and the queries the adapter makes. */
    @MockitoSpyBean
    private MetricsService metricsService;

    /** Spy on the metric cache: the adapter never reads or writes it. */
    @MockitoSpyBean
    private MetricCache metricCache;

    @Autowired
    private DashboardSummaries summaries;

    @Autowired
    private AmrSummaries amrSummaries;

    @Autowired
    private ReportingPeriods periods;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private ExecutorService threads;

    @BeforeEach
    void start() {
        threads = Executors.newFixedThreadPool(1);
    }

    @AfterEach
    void stop() {
        threads.shutdownNow();
    }

    // ---- U1-21: equal to the dashboard ----

    /**
     * Every KPI of both results departments, uncached, equals the dashboard's answer for the same period (a custom
     * period with data and a comparison, and a preset, which the dashboard reads through the cache); the ranges are
     * the dashboard's; the volume and the trend equal the metric endpoints.
     */
    @Test
    void everyKpiOfBothResultsDepartmentsEqualsTheDashboard() throws Exception {
        LocalDate d0 = nextWindow();
        store(
                numeric(HAEM_CHEM, "glucose", at(d0.minusDays(3), 9), at(d0.minusDays(3), 12), "5.1"),
                numeric(HAEM_CHEM, "glucose", at(d0, 9), at(d0, 10), "5.0"),
                numeric(HAEM_CHEM, "glucose", at(d0, 10), at(d0, 13), "8.0", "HIGH"),
                numeric(HAEM_CHEM, "glucose", at(d0.plusDays(1), 9), at(d0.plusDays(1), 11), "5.5"),
                numeric(HAEM_CHEM, "glucose", at(d0.plusDays(8), 9), null, "4.9"),
                numeric(HAEM_CHEM, "glucose", at(d0.plusDays(9), 9), at(d0.plusDays(9), 15), "9.1", "HIGH"),
                qualitative(SEROLOGY, "dengue_igm", at(d0.minusDays(2), 9), "NEGATIVE", 4),
                qualitative(SEROLOGY, "dengue_igm", at(d0, 9), "POSITIVE", 4),
                qualitative(SEROLOGY, "dengue_igm", at(d0, 10), "NEGATIVE", 3),
                qualitative(SEROLOGY, "dengue_igm", at(d0.plusDays(2), 9), "POSITIVE", 6),
                qualitative(SEROLOGY, "dengue_igm", at(d0.plusDays(9), 9), "NEGATIVE", 4),
                qualitative(SEROLOGY, "hiv_rapid", at(d0.plusDays(3), 9), "NEGATIVE", 4));
        LocalDate last = d0.plusDays(13);
        // Nine QC runs of one level in the period, with distinct counts per status (z: 0, +2.33, -0.33, -2.33, +0.33,
        // +3.33, 0, +2.33, -3.33): 4 accepted, 3 warnings (1-2s only), 2 rejected (1-3s), one of them closed by a
        // corrective action, so 1 waits for one. No 2-2s, R-4s, 4-1s or 10x pattern.
        String qcTest = newNumericTest(HAEM_CHEM);
        UUID lot = numericLot(HAEM_CHEM, qcTest, 1, "SUM-L1", "5.0", "0.15", at(d0.minusDays(30), 0));
        String[] values = {"5.0", "5.35", "4.95", "4.65", "5.05", "5.50", "5.0", "5.35", "4.50"};
        List<UUID> runs = new ArrayList<>();
        for (int day = 0; day < values.length; day++) {
            java.time.Instant when = at(d0.plusDays(day), 8);
            runs.add(run(HAEM_CHEM_ENTRY, HAEM_CHEM, qcTest, when, reading(lot, values[day], when))
                    .runId());
        }
        closeReview(HAEM_CHEM_HEAD, runs.get(5));

        for (String user : List.of(DIRECTOR, ADMIN)) {
            assertEqualsDashboard(user, "haem-chem", HAEM_CHEM, custom(d0, last), "from=" + d0 + "&to=" + last);
            assertEqualsDashboard(user, "serology", SEROLOGY, custom(d0, last), "from=" + d0 + "&to=" + last);
            assertEqualsDashboard(user, "haem-chem", HAEM_CHEM, preset("30d"), "range=30d");
            assertEqualsDashboard(user, "serology", SEROLOGY, preset("30d"), "range=30d");
        }
        assertEqualsDashboard(HAEM_CHEM_HEAD, "haem-chem", HAEM_CHEM, custom(d0, last), "from=" + d0 + "&to=" + last);
        assertEqualsDashboard(SEROLOGY_HEAD, "serology", SEROLOGY, custom(d0, last), "from=" + d0 + "&to=" + last);

        // QC unavailable: being prepared, and a caller without QC_READ in the department (NOT_PERMITTED).
        qcReadiness.force(QcPreparationState.PREPARING);
        try {
            assertEqualsDashboard(DIRECTOR, "haem-chem", HAEM_CHEM, custom(d0, last), "from=" + d0 + "&to=" + last);
            assertThat(qcKpi(summarise(DIRECTOR, HAEM_CHEM, custom(d0, last)))).satisfies(kpi -> {
                assertThat(kpi.qcState()).isEqualTo("PREPARING");
                assertThat(kpi.value()).isNull();
            });
        } finally {
            qcReadiness.release();
        }
        String dashboardOnly =
                testUser("dash.only.", Map.of(HAEM_CHEM, List.of(testRole("TEST_DASHBOARD_READER", "DASHBOARD_READ"))));
        assertEqualsDashboard(dashboardOnly, "haem-chem", HAEM_CHEM, custom(d0, last), "from=" + d0 + "&to=" + last);
        assertThat(qcKpi(summarise(dashboardOnly, HAEM_CHEM, custom(d0, last)))).satisfies(kpi -> {
            assertThat(kpi.qcState()).isEqualTo("NOT_PERMITTED");
            assertThat(kpi.value()).isNull();
        });

        // The fixture's own figures, so the equality above is not between two empty answers.
        Summary haemChem = summarise(DIRECTOR, HAEM_CHEM, custom(d0, last));
        assertThat(qcKpi(haemChem).qcState()).isEqualTo("READY");
        assertThat(qcKpi(haemChem).value().qcStatus())
                .as("distinct counts, so a field copied into the wrong place shows")
                .isEqualTo(new DashboardSummaries.QcStatus(9, 4, 3, 2, 1));
        assertThat(haemChem.kpis().get(0).value().count()).isEqualTo(5);
        assertThat(haemChem.kpis().get(0).previous().count()).isEqualTo(1);
        assertThat(haemChem.kpis().get(1).value().rate().numerator()).isEqualTo(2);
        assertThat(haemChem.volume().days()).hasSize(14);
        assertThat(haemChem.volume().chartTitle()).isEqualTo("Tests completed per day");
        assertThat(haemChem.trend().kind()).isEqualTo(TrendKind.TURNAROUND);
        assertThat(haemChem.trend().title()).isEqualTo("Turnaround time by week (median and 90th percentile)");
        assertThat(haemChem.trend().seriesName()).isEqualTo("Median");
        assertThat(haemChem.trend().p90SeriesName()).isEqualTo("90th percentile (P90)");
        assertThat(haemChem.trend().p90Total().duration().n()).isEqualTo(4);
        assertThat(haemChem.trend().weeks()).hasSize(2);

        Summary serology = summarise(DIRECTOR, SEROLOGY, custom(d0, last));
        assertThat(serology.volume().chartTitle())
                .as("Serology's file has no day-grouped volume chart without a test")
                .isNull();
        assertThat(serology.volume().days().stream().mapToLong(Day::count).sum())
                .isEqualTo(serology.kpis().get(0).value().count())
                .isEqualTo(5);
        Trend positivity = serology.trend();
        assertThat(positivity.kind()).isEqualTo(TrendKind.POSITIVITY);
        assertThat(positivity.title()).isEqualTo("Dengue IgM positivity by week");
        assertThat(positivity.seriesName()).isEqualTo("Dengue IgM positivity");
        assertThat(positivity.p90SeriesName()).isNull();
        assertThat(positivity.ci()).isTrue();
        assertThat(positivity.p90Total()).isNull();
        assertThat(positivity.total().rate().numerator()).isEqualTo(2);
        assertThat(positivity.total().rate().denominator()).isEqualTo(4);
        assertThat(positivity.weeks()).allSatisfy(week -> assertThat(week.p90()).isNull());
    }

    /**
     * The caller chooses no metric, test or grouping (the signature); every query the adapter makes names a test from
     * the department's own file (or every test), resolved with {@code withTest}, for a metric the file names (the P90
     * beside a turnaround chart, as the dashboard's separate request).
     */
    @Test
    void everyQueriedTestAndMetricComesFromTheDepartmentsOwnFile() {
        LocalDate d0 = nextWindow();
        record Query(String department, String metric, String test, String selected, Grouping groupBy) {}
        List<Query> queries = new CopyOnWriteArrayList<>();
        doAnswer(invocation -> {
                    MetricsService.Target target = invocation.getArgument(0);
                    MetricQuery query = invocation.getArgument(1);
                    queries.add(new Query(
                            query.department(),
                            query.metric().metricName(),
                            query.test(),
                            target.selectedTest(),
                            query.groupBy()));
                    return invocation.callRealMethod();
                })
                .when(metricsService)
                .computeUncached(any(), any());

        // Serology last: the assertion after the loop reads its queries.
        for (Map.Entry<UUID, String> department :
                List.of(Map.entry(HAEM_CHEM, "haem-chem"), Map.entry(SEROLOGY, "serology"))) {
            queries.clear();
            summarise(DIRECTOR, department.getKey(), custom(d0, d0.plusDays(6)));
            Dashboard file = as(
                    DIRECTOR,
                    () -> departmentDashboards
                            .forDepartment(department.getKey())
                            .orElseThrow());
            Set<String> tests = new HashSet<>();
            Set<String> metrics = new HashSet<>(Set.of("results.volume"));
            if (DashboardSummariesAdapter.trendChart(file).metric().equals("results.tat_median")) {
                metrics.add("results.tat_p90");
            }
            file.kpis().forEach(kpi -> {
                metrics.add(kpi.metric());
                if (kpi.test() != null) {
                    tests.add(kpi.test());
                }
            });
            file.charts().forEach(chart -> {
                metrics.add(chart.metric());
                if (chart.test() != null) {
                    tests.add(chart.test());
                }
            });

            assertThat(queries).as(department.getValue()).isNotEmpty().allSatisfy(query -> {
                assertThat(query.department()).isEqualTo(department.getValue());
                assertThat(metrics).contains(query.metric());
                assertThat(query.selected()).as("resolved with withTest").isEqualTo(query.test());
                if (query.test() != null) {
                    assertThat(tests).contains(query.test());
                }
                assertThat(query.groupBy()).isIn(null, Grouping.DAY, Grouping.WEEK);
            });
        }
        assertThat(queries)
                .as("Serology's positivity trend reads its chart's own test")
                .anySatisfy(query -> {
                    assertThat(query.metric()).isEqualTo("results.positivity_rate");
                    assertThat(query.test()).isEqualTo("dengue_igm");
                    assertThat(query.groupBy()).isEqualTo(Grouping.WEEK);
                });
    }

    // ---- U1-23: refusals, exactly as the dashboard ----

    @Test
    void refusalsAreTheDashboardsAndTheSnapshotIsRequired() throws Exception {
        LocalDate d0 = nextWindow();
        ReportingPeriods.Period period = custom(d0, d0.plusDays(6));
        String query = "from=" + d0 + "&to=" + d0.plusDays(6);

        // 404: an unknown department, and one the caller cannot see (as the dashboard answers).
        assertStatus(catchThrowable(() -> summarise(DIRECTOR, UUID.randomUUID(), period)), 404);
        assertStatus(catchThrowable(() -> summarise(SEROLOGY_ENTRY, HAEM_CHEM, period)), 404);
        assertThat(dashboard(SEROLOGY_ENTRY, "haem-chem", query).getResponse().getStatus())
                .isEqualTo(404);

        // 403 without DASHBOARD_READ: a visible department without it, and the Admin in Microbiology (restricted).
        String qcOnly = testUser("qc.only.", Map.of(HAEM_CHEM, List.of(QC_READER_ROLE)));
        assertThatThrownBy(() -> summarise(qcOnly, HAEM_CHEM, period)).isInstanceOf(AccessDeniedException.class);
        assertThat(dashboard(qcOnly, "haem-chem", query).getResponse().getStatus())
                .isEqualTo(403);
        assertThatThrownBy(() -> summarise(ADMIN, MICRO, period)).isInstanceOf(AccessDeniedException.class);
        assertThat(dashboard(ADMIN, "micro", query).getResponse().getStatus()).isEqualTo(403);

        // An AMR dashboard is AmrSummaries' (after access: the Director and micro.head may read it).
        assertThatThrownBy(() -> summarise(DIRECTOR, MICRO, period)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> summarise(MICRO_HEAD, MICRO, period)).isInstanceOf(IllegalStateException.class);

        // 503 while the rollups are built.
        rollupReadiness.forceBuilding(true);
        try {
            assertThatThrownBy(() -> summarise(HAEM_CHEM_HEAD, HAEM_CHEM, period))
                    .isInstanceOf(StatisticsPreparingException.class)
                    .satisfies(thrown -> assertStatus(thrown, 503));
            assertThat(dashboard(HAEM_CHEM_HEAD, "haem-chem", query)
                            .getResponse()
                            .getStatus())
                    .isEqualTo(503);
        } finally {
            rollupReadiness.forceBuilding(false);
        }

        // Outside REPEATABLE READ: no transaction, or a weaker one.
        assertThatThrownBy(() -> as(HAEM_CHEM_HEAD, () -> summaries.summarise(HAEM_CHEM, period)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Dashboard summaries run only inside the caller's transaction.");
        TransactionTemplate readCommitted = new TransactionTemplate(transactionManager);
        readCommitted.setReadOnly(true);
        readCommitted.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        assertThatThrownBy(() -> as(
                        HAEM_CHEM_HEAD, () -> readCommitted.execute(status -> summaries.summarise(HAEM_CHEM, period))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Dashboard summaries are read in one REPEATABLE READ snapshot.");

        // The same caller is served in a REPEATABLE READ transaction.
        assertThat(summarise(HAEM_CHEM_HEAD, HAEM_CHEM, period).kpis()).isNotEmpty();
    }

    // ---- U1-23: one snapshot, no cache ----

    /**
     * The adapter is held between the KPI row and the volume series (a spy on {@code computeUncached}, before the
     * day-grouped volume query runs) while another thread stores a result and the test waits until a separate
     * transaction sees the changed rollup and metric. Released, the volume total still equals the "Tests completed"
     * KPI and leaves the change out; a control call afterwards shows the change in both.
     */
    @Test
    void aHeldSummaryAnswersItsOwnSnapshotAndTheNextShowsTheSave() throws Exception {
        LocalDate d0 = nextWindow();
        store(
                numeric(HAEM_CHEM, "glucose", at(d0, 9), at(d0, 10), "5.0"),
                numeric(HAEM_CHEM, "glucose", at(d0.plusDays(1), 9), at(d0.plusDays(1), 12), "8.0", "HIGH"),
                numeric(HAEM_CHEM, "glucose", at(d0.plusDays(2), 9), at(d0.plusDays(2), 11), "5.5"));
        ReportingPeriods.Period period = custom(d0, d0.plusDays(6));
        String metricQuery = "department=haem-chem&from=" + d0 + "&to=" + d0.plusDays(6);
        assertThat(metricOk(HAEM_CHEM_HEAD, "results.volume", metricQuery)
                        .at("/value/count")
                        .asLong())
                .isEqualTo(3);

        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean held = new AtomicBoolean();
        doAnswer(invocation -> {
                    MetricQuery query = invocation.getArgument(1);
                    if (query.metric() == Metric.VOLUME
                            && query.groupBy() == Grouping.DAY
                            && held.compareAndSet(false, true)) {
                        reached.countDown();
                        assertThat(release.await(60, TimeUnit.SECONDS)).isTrue();
                    }
                    return invocation.callRealMethod();
                })
                .when(metricsService)
                .computeUncached(any(), any());

        Future<Summary> pending = threads.submit(() -> summarise(HAEM_CHEM_HEAD, HAEM_CHEM, period));
        assertThat(reached.await(60, TimeUnit.SECONDS))
                .as("the summary read its KPI row and reached the volume series")
                .isTrue();
        try {
            store(numeric(HAEM_CHEM, "glucose", at(d0.plusDays(3), 9), at(d0.plusDays(3), 10), "5.2"));
            long seen = 0;
            for (int attempt = 0; attempt < 120 && seen != 4; attempt++) {
                seen = metricOk(HAEM_CHEM_HEAD, "results.volume", metricQuery)
                        .at("/value/count")
                        .asLong();
                if (seen != 4) {
                    Thread.sleep(250);
                }
            }
            assertThat(seen)
                    .as("a separate transaction sees the changed rollup and metric before the release")
                    .isEqualTo(4);
        } finally {
            release.countDown();
        }
        Summary old = pending.get(60, TimeUnit.SECONDS);

        assertThat(tests(old)).as("the KPI row: the snapshot before the save").isEqualTo(3);
        assertThat(volumeTotal(old))
                .as("the volume series, read after the save committed, in the same snapshot")
                .isEqualTo(tests(old))
                .isEqualTo(3);
        assertThat(old.volume().days().get(3).count()).isZero();
        // The trend and its P90, also read after the save committed: the three released results only, as the
        // turnaround KPIs of the held KPI row.
        assertThat(old.trend().kind()).isEqualTo(TrendKind.TURNAROUND);
        assertThat(old.trend().total().duration().n())
                .as("the median trend, in the same snapshot")
                .isEqualTo(kpi(old, "results.tat_median").value().duration().n())
                .isEqualTo(3);
        assertThat(old.trend().p90Total().duration().n())
                .as("the P90 trend, in the same snapshot")
                .isEqualTo(kpi(old, "results.tat_p90").value().duration().n())
                .isEqualTo(3);
        assertThat(old.trend().weeks().get(0).value().duration().n()).isEqualTo(3);
        assertThat(old.trend().weeks().get(0).p90().duration().n()).isEqualTo(3);

        Summary now = summarise(HAEM_CHEM_HEAD, HAEM_CHEM, period);
        assertThat(tests(now)).as("control: the save in the KPI row").isEqualTo(4);
        assertThat(volumeTotal(now)).as("control: the save in the series").isEqualTo(4);
        assertThat(now.volume().days().get(3).count()).isEqualTo(1);
        assertThat(now.trend().total().duration().n())
                .as("control: the save in the median trend and KPI")
                .isEqualTo(kpi(now, "results.tat_median").value().duration().n())
                .isEqualTo(4);
        assertThat(now.trend().p90Total().duration().n())
                .as("control: the save in the P90 trend and KPI")
                .isEqualTo(kpi(now, "results.tat_p90").value().duration().n())
                .isEqualTo(4);
        assertThat(now.trend().weeks().get(0).value().duration().n()).isEqualTo(4);
        assertThat(now.trend().weeks().get(0).p90().duration().n()).isEqualTo(4);
    }

    private static Kpi kpi(Summary summary, String metric) {
        return summary.kpis().stream()
                .filter(kpi -> kpi.metric().equals(metric))
                .findFirst()
                .orElseThrow();
    }

    /** Presets are what the dashboard caches; the adapter neither reads nor writes the cache, the dashboard does. */
    @Test
    void theAdapterNeverReadsOrWritesTheMetricCache() throws Exception {
        int stored = metricCache.storedEntries();

        Summary summary = summarise(DIRECTOR, HAEM_CHEM, preset("30d"));
        summarise(DIRECTOR, SEROLOGY, preset("90d"));

        assertThat(summary.kpis()).isNotEmpty();
        verify(metricCache, never()).get(anyString(), anyString(), any(), eq(true), any(Supplier.class));
        verify(metricCache, atLeastOnce()).get(anyString(), anyString(), any(), eq(false), any(Supplier.class));
        verify(metricsService, never()).compute(any(), any());
        assertThat(metricCache.storedEntries()).isEqualTo(stored);

        dashboardOk(DIRECTOR, "haem-chem", "range=30d");
        verify(metricCache, atLeastOnce()).get(anyString(), anyString(), any(), eq(true), any(Supplier.class));
    }

    // ---- U1-23: AmrSummaries.culturesByMonth ----

    /**
     * The cultures by month equal {@code GET /metrics/amr.cultures?groupBy=month&facility=}, nationally and for a
     * fixture facility, over a period of three months; the months sum to the cultures KPI.
     */
    @Test
    void culturesByMonthEqualTheMetricNationallyAndForAFacility() throws Exception {
        LocalDate d0 = nextWindow(10);
        MicroCultureFixtures micro = new MicroCultureFixtures(jdbc, testId(MICRO, "culture"), userId("micro.entry"));
        micro.fixture(d0);
        micro.stored(at(d0.plusDays(35), 9), "GPH", "BLOOD", "ORGANISM_ISOLATED", kp(true, "ESBL"));
        micro.stored(at(d0.plusDays(36), 9), "NARH", "URINE", "NO_SIGNIFICANT_GROWTH");
        LocalDate last = d0.plusDays(62);
        ReportingPeriods.Period period = custom(d0, last);
        String query = "department=micro&groupBy=month&from=" + d0 + "&to=" + last;

        for (String user : List.of(MICRO_HEAD, DIRECTOR)) {
            for (String facility : java.util.Arrays.asList(null, "GPH", "NARH")) {
                List<AmrSummaries.Month> months =
                        withinSnapshot(user, () -> amrSummaries.culturesByMonth(MICRO, period, facility));
                JsonNode metric =
                        metricOk(user, "amr.cultures", query + (facility == null ? "" : "&facility=" + facility));
                List<AmrSummaries.Month> expected = new ArrayList<>();
                for (JsonNode point : metric.get("series")) {
                    expected.add(new AmrSummaries.Month(
                            point.get("key").asString(),
                            LocalDate.parse(point.get("firstDay").asString()),
                            LocalDate.parse(point.get("lastDay").asString()),
                            point.at("/value/count").asLong()));
                }
                assertThat(months).as("%s %s", user, facility).isEqualTo(expected);
                assertThat(months).hasSizeGreaterThanOrEqualTo(3);

                AmrSummaries.Summary summary =
                        withinSnapshot(user, () -> amrSummaries.summarise(MICRO, period, facility));
                long cultures = summary.kpis().stream()
                        .filter(kpi -> kpi.metric().equals("amr.cultures") && kpi.specimen() == null)
                        .findFirst()
                        .orElseThrow()
                        .count()
                        .count();
                assertThat(months.stream().mapToLong(AmrSummaries.Month::count).sum())
                        .as("the months sum to the cultures KPI")
                        .isEqualTo(cultures)
                        .isEqualTo(metric.at("/value/count").asLong());
            }
        }
        List<AmrSummaries.Month> national =
                withinSnapshot(MICRO_HEAD, () -> amrSummaries.culturesByMonth(MICRO, period, null));
        assertThat(national.stream().mapToLong(AmrSummaries.Month::count).sum()).isEqualTo(8);
        assertThat(withinSnapshot(MICRO_HEAD, () -> amrSummaries.culturesByMonth(MICRO, period, "GPH")).stream()
                        .mapToLong(AmrSummaries.Month::count)
                        .sum())
                .isEqualTo(4);
    }

    /**
     * {@code culturesByMonth} refuses exactly as {@code summarise}: an unknown department 404, a caller without access
     * 403 (the Admin) or 404 (another department's head), access before the facility, an unknown or inactive facility
     * 404, a results department an {@code IllegalStateException}, and the AMR SQL outside REPEATABLE READ.
     */
    @Test
    void culturesByMonthRefusesAsSummariseDoes() {
        LocalDate d0 = nextWindow();
        ReportingPeriods.Period period = custom(d0, d0.plusDays(6));
        record Case(String user, UUID department, String facility, Class<? extends Throwable> type, int status) {}
        List<Case> cases = List.of(
                new Case(MICRO_HEAD, UUID.randomUUID(), null, ErrorResponseException.class, 404),
                new Case(ADMIN, MICRO, null, AccessDeniedException.class, 403),
                new Case(ADMIN, MICRO, "NOPE", AccessDeniedException.class, 403),
                new Case(HAEM_CHEM_HEAD, MICRO, null, ErrorResponseException.class, 404),
                new Case(MICRO_HEAD, MICRO, "NOPE", ErrorResponseException.class, 404),
                new Case(DIRECTOR, HAEM_CHEM, null, IllegalStateException.class, 0));
        for (Case refused : cases) {
            Throwable months = catchThrowable(() -> withinSnapshot(
                    refused.user(),
                    () -> amrSummaries.culturesByMonth(refused.department(), period, refused.facility())));
            Throwable summary = catchThrowable(() -> withinSnapshot(
                    refused.user(), () -> amrSummaries.summarise(refused.department(), period, refused.facility())));
            assertThat(months).as("%s", refused).isInstanceOf(refused.type());
            assertThat(summary).as("summarise, %s", refused).isInstanceOf(refused.type());
            if (refused.type() == ErrorResponseException.class) {
                assertStatus(months, refused.status());
                assertStatus(summary, refused.status());
            }
        }

        jdbc.sql("UPDATE facility SET active = false WHERE code = 'FWH'").update();
        try {
            assertStatus(
                    catchThrowable(
                            () -> withinSnapshot(MICRO_HEAD, () -> amrSummaries.culturesByMonth(MICRO, period, "FWH"))),
                    404);
            assertStatus(
                    catchThrowable(
                            () -> withinSnapshot(MICRO_HEAD, () -> amrSummaries.summarise(MICRO, period, "FWH"))),
                    404);
        } finally {
            jdbc.sql("UPDATE facility SET active = true WHERE code = 'FWH'").update();
        }
        assertThat(withinSnapshot(MICRO_HEAD, () -> amrSummaries.culturesByMonth(MICRO, period, "FWH")))
                .as("active again")
                .isNotEmpty();

        TransactionTemplate readCommitted = new TransactionTemplate(transactionManager);
        readCommitted.setReadOnly(true);
        assertThatThrownBy(() -> as(
                        MICRO_HEAD,
                        () -> readCommitted.execute(status -> amrSummaries.culturesByMonth(MICRO, period, null))))
                .isInstanceOf(IllegalStateException.class);
    }

    // ---- helpers ----

    private void assertEqualsDashboard(
            String user, String code, UUID department, ReportingPeriods.Period period, String query) throws Exception {
        Summary summary = summarise(user, department, period);
        JsonNode dashboard = dashboardOk(user, code, query);
        List<Kpi> expected = new ArrayList<>();
        for (JsonNode kpi : dashboard.get("kpis")) {
            expected.add(kpi(kpi));
        }
        String as = user + " " + code + " " + query;
        assertThat(summary.kpis()).as(as).isEqualTo(expected);
        assertThat(summary.range().firstDay().toString())
                .isEqualTo(dashboard.at("/range/firstDay").asString());
        assertThat(summary.range().lastDay().toString())
                .isEqualTo(dashboard.at("/range/lastDay").asString());
        assertThat(summary.range().days()).isEqualTo(dashboard.at("/range/days").asLong());
        assertThat(summary.previousRange().firstDay().toString())
                .isEqualTo(dashboard.at("/previousRange/firstDay").asString());
        assertThat(summary.previousRange().lastDay().toString())
                .isEqualTo(dashboard.at("/previousRange/lastDay").asString());

        JsonNode volume = metricOk(user, "results.volume", "department=" + code + "&groupBy=day&" + query);
        List<Day> days = new ArrayList<>();
        for (JsonNode point : volume.get("series")) {
            days.add(new Day(
                    LocalDate.parse(point.get("firstDay").asString()),
                    point.at("/value/count").asLong()));
        }
        assertThat(summary.volume().days()).as(as).isEqualTo(days);
        assertThat(String.valueOf(summary.volume().dataFrom()))
                .isEqualTo(
                        volume.get("dataFrom").isNull()
                                ? "null"
                                : volume.get("dataFrom").asString());

        Trend trend = summary.trend();
        String test = trend.kind() == TrendKind.POSITIVITY ? "&test=dengue_igm" : "";
        String metric = trend.kind() == TrendKind.POSITIVITY ? "results.positivity_rate" : "results.tat_median";
        JsonNode weekly = metricOk(user, metric, "department=" + code + test + "&groupBy=week&" + query);
        JsonNode p90 = trend.kind() == TrendKind.TURNAROUND
                ? metricOk(user, "results.tat_p90", "department=" + code + "&groupBy=week&" + query)
                : null;
        assertThat(trend.total()).isEqualTo(value(weekly.get("value")));
        assertThat(trend.p90Total()).isEqualTo(p90 == null ? null : value(p90.get("value")));
        List<Week> weeks = new ArrayList<>();
        for (int i = 0; i < weekly.get("series").size(); i++) {
            JsonNode point = weekly.get("series").get(i);
            weeks.add(new Week(
                    LocalDate.parse(point.get("key").asString()),
                    LocalDate.parse(point.get("firstDay").asString()),
                    LocalDate.parse(point.get("lastDay").asString()),
                    value(point.get("value")),
                    p90 == null ? null : value(p90.get("series").get(i).get("value"))));
        }
        assertThat(trend.weeks()).as(as).isEqualTo(weeks);
    }

    /** A dashboard KPI's JSON as the adapter copies it. */
    private static Kpi kpi(JsonNode kpi) {
        JsonNode result = kpi.get("result");
        JsonNode qc = kpi.get("qc");
        boolean isResult = !result.isNull();
        return new Kpi(
                kpi.get("metric").asString(),
                kpi.get("label").asString(),
                kpi.get("test").isNull() ? null : kpi.get("test").asString(),
                kpi.get("compare").asBoolean(),
                kpi.get("ci").asBoolean(),
                isResult && !result.get("dataFrom").isNull()
                        ? LocalDate.parse(result.get("dataFrom").asString())
                        : null,
                isResult
                        ? value(result.get("value"))
                        : qc.get("available").asBoolean() ? value(qc.at("/result/value")) : null,
                isResult && !result.get("previous").isNull() ? value(result.get("previous")) : null,
                isResult ? null : qc.get("state").asString());
    }

    private static Value value(JsonNode value) {
        JsonNode rate = value.get("rate");
        JsonNode duration = value.get("duration");
        JsonNode status = value.get("qcStatus");
        return new Value(
                value.get("count").isNull() ? null : value.get("count").asLong(),
                rate.isNull()
                        ? null
                        : new DashboardSummaries.Rate(
                                rate.get("numerator").asLong(),
                                rate.get("denominator").asLong(),
                                orNull(rate.get("rate")),
                                orNull(rate.get("lower")),
                                orNull(rate.get("upper"))),
                duration.isNull()
                        ? null
                        : new DashboardSummaries.Duration(duration.get("n").asLong(), orNull(duration.get("minutes"))),
                status.isNull()
                        ? null
                        : new DashboardSummaries.QcStatus(
                                status.get("runs").asLong(),
                                status.get("accepted").asLong(),
                                status.get("warning").asLong(),
                                status.get("rejected").asLong(),
                                status.get("reviewOpen").asLong()));
    }

    private static Double orNull(JsonNode number) {
        return number.isNull() ? null : number.asDouble();
    }

    private static long tests(Summary summary) {
        Kpi testsCompleted = summary.kpis().get(0);
        assertThat(testsCompleted.label()).isEqualTo("Tests completed");
        return testsCompleted.value().count();
    }

    private static Kpi qcKpi(Summary summary) {
        return summary.kpis().stream()
                .filter(kpi -> kpi.metric().equals("qc.status"))
                .findFirst()
                .orElseThrow();
    }

    private static long volumeTotal(Summary summary) {
        return summary.volume().days().stream().mapToLong(Day::count).sum();
    }

    private Summary summarise(String user, UUID department, ReportingPeriods.Period period) {
        return withinSnapshot(user, () -> summaries.summarise(department, period));
    }

    /** {@code work} as {@code user} inside a read-only REPEATABLE READ transaction, as the export runs. */
    private <T> T withinSnapshot(String user, Supplier<T> work) {
        TransactionTemplate snapshot = new TransactionTemplate(transactionManager);
        snapshot.setReadOnly(true);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return as(user, () -> snapshot.execute(status -> work.get()));
    }

    private ReportingPeriods.Period custom(LocalDate first, LocalDate last) {
        return parse(null, first.toString(), last.toString());
    }

    private ReportingPeriods.Period preset(String range) {
        return parse(range, null, null);
    }

    private ReportingPeriods.Period parse(String range, String from, String to) {
        List<FieldError> errors = new ArrayList<>();
        ReportingPeriods.Period period = periods.parse(range, from, to, errors);
        assertThat(errors).isEmpty();
        return period;
    }

    private static void assertStatus(Throwable thrown, int status) {
        assertThat(thrown).isInstanceOf(ErrorResponseException.class);
        assertThat(((ErrorResponseException) thrown).getStatusCode().value()).isEqualTo(status);
    }
}
