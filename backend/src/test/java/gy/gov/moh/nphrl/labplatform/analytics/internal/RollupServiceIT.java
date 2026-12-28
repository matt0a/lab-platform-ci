package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.analytics.Descriptive;
import gy.gov.moh.nphrl.labplatform.analytics.RollupReadiness;
import gy.gov.moh.nphrl.labplatform.analytics.StatisticsPreparingException;
import gy.gov.moh.nphrl.labplatform.analytics.WilsonInterval;
import gy.gov.moh.nphrl.labplatform.config.PositivityRules;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.shared.BulkDataLoaded;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * The recompute of one rollup key on hand-built fixtures (plan S2.4a): the aggregation rules, Guyana-day bucketing,
 * department scoping, the nightly rebuild, the bulk-load hook, and readiness with the 503 answer metric endpoints give
 * while the rollups are being built. Rows accumulate across tests, so every test works on days of its own.
 */
@Import(RollupServiceIT.ProbeConfiguration.class)
class RollupServiceIT extends DepartmentIsolationIT {

    private static final ZoneId GUYANA = ZoneId.of("America/Guyana");

    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    /** A stand-in for the metric endpoints of step S2.5. */
    @TestConfiguration(proxyBeanMethods = false)
    @Import(ProbeConfiguration.StatisticsProbe.class)
    static class ProbeConfiguration {

        @RestController
        static class StatisticsProbe {

            private final RollupReadiness readiness;

            StatisticsProbe(RollupReadiness readiness) {
                this.readiness = readiness;
            }

            @GetMapping("/api/v1/test-only/statistics")
            Map<String, String> statistics() {
                readiness.requireReady();
                return Map.of("status", "ready");
            }
        }
    }

    @Autowired
    private RollupService service;

    @Autowired
    private RollupJdbc rollupJdbc;

    @Autowired
    private RollupBuilds builds;

    @Autowired
    private PositivityRules positivityRules;

    @Autowired
    private HealthEndpoint health;

    @Autowired
    private RollupsHealthIndicator indicator;

    @Autowired
    private ApplicationEventPublisher events;

    @Autowired
    private PlatformTransactionManager transactionManager;

    // ---- aggregation rules ----

    @Test
    void threePositiveSixNegativeOneEquivocalGivesVolumeTenAndPositivityThreeOfNine() {
        LocalDate day = LocalDate.parse("2025-01-10");
        interpretations(day, 4, Map.of("POS", 3, "NEG", 6, "EQV", 1));

        recompute(SEROLOGY, dengue(), day);

        Row row = single(SEROLOGY, dengue(), day);
        assertThat(row.total()).isEqualTo(10);
        assertThat(row.eligible()).isEqualTo(9);
        assertThat(row.positive()).isEqualTo(3);
        WilsonInterval positivity = WilsonInterval.of(row.positive(), row.eligible());
        assertThat(positivity.rate()).isCloseTo(3.0 / 9.0, within(1e-12));
        assertThat(positivity.lowConfidence()).isTrue();
    }

    @Test
    void anAllEquivocalDayHasNoEligibleResultsAndSuppressedPositivity() {
        LocalDate day = LocalDate.parse("2025-01-11");
        interpretations(day, 4, Map.of("EQV", 4));

        recompute(SEROLOGY, dengue(), day);

        Row row = single(SEROLOGY, dengue(), day);
        assertThat(row.total()).isEqualTo(4);
        assertThat(row.eligible()).isZero();
        assertThat(row.positive()).isZero();
        WilsonInterval positivity = WilsonInterval.of(row.positive(), row.eligible());
        assertThat(positivity.suppressed()).isTrue();
        assertThat(positivity.rate()).isNull();
        assertThat(positivity.lower()).isNull();
        assertThat(positivity.upper()).isNull();
    }

    @Test
    void everyRegionHasItsOwnRowAndTheyAddUpToTheKey() {
        LocalDate day = LocalDate.parse("2025-01-12");
        interpretations(day, 1, Map.of("POS", 1, "NEG", 1));
        interpretations(day, 4, Map.of("NEG", 3));
        interpretations(day, 6, Map.of("EQV", 1, "POS", 2));

        assertThat(recompute(SEROLOGY, dengue(), day)).isEqualTo(3);

        assertThat(rows(SEROLOGY, dengue(), day))
                .containsExactly(new Row(1, 2, 2, 1, 0, 0), new Row(4, 3, 3, 0, 0, 0), new Row(6, 3, 2, 2, 0, 0));
    }

    @Test
    void numericSumsGiveTheSameStatisticsAsTheRawValuesAndFlagsCountAsAbnormal() {
        LocalDate day = LocalDate.parse("2025-01-13");
        List<String> values = List.of("5.4", "6.2", "4.9", "9.8", "2.1");
        numeric(day, values.get(0), "{}");
        numeric(day, values.get(1), "{HIGH}");
        numeric(day, values.get(2), "{}");
        numeric(day, values.get(3), "{HIGH}");
        numeric(day, values.get(4), "{CRITICAL_LOW}");

        recompute(HAEM_CHEM, glucose(), day);

        Row row = single(HAEM_CHEM, glucose(), day);
        assertThat(row.total()).isEqualTo(5);
        assertThat(row.abnormal()).isEqualTo(3);
        assertThat(row.numeric()).isEqualTo(5);
        assertThat(row.eligible()).as("a numeric test has no positivity").isZero();
        assertThat(row.positive()).isZero();
        Map<String, Object> sums =
                jdbc.sql("""
                        SELECT numeric_sum, numeric_sum_sq FROM daily_result_stats
                         WHERE test_definition_id = :test AND day = :day
                        """).param("test", glucose()).param("day", day).query().singleRow();
        BigDecimal sum = (BigDecimal) sums.get("numeric_sum");
        BigDecimal squares = (BigDecimal) sums.get("numeric_sum_sq");
        assertThat(sum).isEqualByComparingTo("28.4");
        assertThat(squares).isEqualByComparingTo("192.06");
        Descriptive fromRollup = Descriptive.fromRollup(row.numeric(), sum, squares);
        Descriptive fromValues =
                Descriptive.of(values.stream().map(BigDecimal::new).toList());
        assertThat(fromRollup.n()).isEqualTo(fromValues.n());
        assertThat(fromRollup.mean()).isCloseTo(fromValues.mean(), within(1e-9));
        assertThat(fromRollup.sd()).isCloseTo(fromValues.sd(), within(1e-9));
        assertThat(fromRollup.cvPercent()).isCloseTo(fromValues.cvPercent(), within(1e-9));
    }

    @Test
    void aResultBelongsToTheGuyanaDayOfItsReceivedTime() {
        LocalDate day = LocalDate.parse("2025-01-15");
        Instant lastSecondOfTheDayBefore = day.atStartOfDay(GUYANA).toInstant().minusSeconds(1);
        Instant firstSecondOfTheDay = day.atStartOfDay(GUYANA).toInstant();
        Instant lastSecondOfTheDay =
                day.plusDays(1).atStartOfDay(GUYANA).toInstant().minusSeconds(1);
        qualitative(SEROLOGY, dengue(), dengueSchema(), lastSecondOfTheDayBefore, "POS", 4);
        qualitative(SEROLOGY, dengue(), dengueSchema(), firstSecondOfTheDay, "NEG", 4);
        qualitative(SEROLOGY, dengue(), dengueSchema(), lastSecondOfTheDay, "NEG", 4);

        recompute(SEROLOGY, dengue(), day);
        recompute(SEROLOGY, dengue(), day.minusDays(1));

        assertThat(single(SEROLOGY, dengue(), day).total()).isEqualTo(2);
        assertThat(single(SEROLOGY, dengue(), day.minusDays(1)).positive()).isEqualTo(1);
    }

    @Test
    void recomputingReplacesTheRowsInsteadOfAddingToThem() {
        LocalDate day = LocalDate.parse("2025-01-17");
        interpretations(day, 4, Map.of("POS", 2));
        recompute(SEROLOGY, dengue(), day);
        recompute(SEROLOGY, dengue(), day);
        assertThat(single(SEROLOGY, dengue(), day).total()).isEqualTo(2);

        interpretations(day, 4, Map.of("NEG", 1));
        recompute(SEROLOGY, dengue(), day);
        assertThat(single(SEROLOGY, dengue(), day).total()).isEqualTo(3);
    }

    @Test
    void aKeyWhoseResultsAreGoneLosesItsRows() {
        LocalDate day = LocalDate.parse("2025-01-18");
        UUID result = qualitative(SEROLOGY, dengue(), dengueSchema(), noon(day), "POS", 4);
        recompute(SEROLOGY, dengue(), day);
        assertThat(rows(SEROLOGY, dengue(), day)).hasSize(1);

        jdbc.sql("DELETE FROM result WHERE id = :id").param("id", result).update();

        assertThat(recompute(SEROLOGY, dengue(), day)).isZero();
        assertThat(rows(SEROLOGY, dengue(), day)).isEmpty();
    }

    @Test
    void theConfiguredPositivityRulesAreTheOnesOfTheDepartmentFiles() {
        PositivityRules.PositivityRule dengueRule = AccessContextHolder.callInSystemScope(
                "integration-test",
                () -> new TransactionTemplate(transactionManager)
                        .execute(status ->
                                positivityRules.forTest(SEROLOGY, dengue()).orElseThrow()));
        PositivityRules.PositivityRule glucoseRule = AccessContextHolder.callInSystemScope(
                "integration-test",
                () -> new TransactionTemplate(transactionManager)
                        .execute(status ->
                                positivityRules.forTest(HAEM_CHEM, glucose()).orElseThrow()));

        assertThat(dengueRule.positiveValues()).containsExactly("POS");
        assertThat(dengueRule.excludedFromDenominator()).containsExactly("EQV");
        assertThat(glucoseRule.hasPositivity()).isFalse();
    }

    // ---- department scoping ----

    @Test
    void aTaskScopeOfOneDepartmentCannotRecomputeAnothersKeyOrReadItsRule() {
        LocalDate day = LocalDate.parse("2025-01-20");
        numeric(day, "5.0", "{}");
        interpretations(day, 4, Map.of("POS", 1));

        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openDepartmentTaskScope(
                SEROLOGY, "rollups-update", Set.of(Permission.RESULT_READ))) {
            assertThatThrownBy(() -> service.recompute(HAEM_CHEM, glucose(), day))
                    .isInstanceOf(AccessDeniedException.class);
            Optional<PositivityRules.PositivityRule> foreignRule = new TransactionTemplate(transactionManager)
                    .execute(status -> positivityRules.forTest(HAEM_CHEM, glucose()));
            assertThat(foreignRule).isEmpty();

            assertThat(service.recompute(SEROLOGY, dengue(), day)).isEqualTo(1);
        }

        assertThat(rows(HAEM_CHEM, glucose(), day))
                .as("nothing written for the foreign key")
                .isEmpty();
        assertThat(marked(HAEM_CHEM, glucose(), day)).isFalse();
        assertThat(rows(SEROLOGY, dengue(), day)).hasSize(1);
    }

    @Test
    void aTaskScopeWithoutResultReadIsRefused() {
        LocalDate day = LocalDate.parse("2025-01-21");
        interpretations(day, 4, Map.of("POS", 1));

        try (AccessContextHolder.OpenScope scope =
                AccessContextHolder.openDepartmentTaskScope(SEROLOGY, "rollups-update", Set.of(Permission.QC_READ))) {
            assertThatThrownBy(() -> service.recompute(SEROLOGY, dengue(), day))
                    .isInstanceOf(AccessDeniedException.class);
        }
        assertThat(rows(SEROLOGY, dengue(), day)).isEmpty();
    }

    @Test
    void recomputingFailsClosedWithoutAScope() {
        assertThatThrownBy(() -> service.recompute(SEROLOGY, dengue(), LocalDate.parse("2025-01-22")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rollupSqlFailsClosedOutsideATransactionOrTheRightScope() {
        RollupKey key = new RollupKey(SEROLOGY, dengue(), LocalDate.parse("2025-01-23"));

        assertThatThrownBy(() -> AccessContextHolder.runInSystemScope("integration-test", () -> rollupJdbc.lock(key)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Rollup SQL runs only inside a transaction.");
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openDepartmentTaskScope(
                SEROLOGY, "rollups-update", Set.of(Permission.RESULT_READ))) {
            TransactionTemplate transaction = new TransactionTemplate(transactionManager);
            assertThatThrownBy(() -> transaction.execute(status -> rollupJdbc.pendingKeys()))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("Rollup builds run only in a system scope.");
            assertThatThrownBy(() -> transaction.execute(status -> rollupJdbc.clearMarkers()))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("Rollup builds run only in a system scope.");
            assertThatThrownBy(() -> transaction.execute(status -> {
                        rollupJdbc.lock(new RollupKey(HAEM_CHEM, glucose(), key.day()));
                        return null;
                    }))
                    .isInstanceOf(AccessDeniedException.class);
        }
    }

    // ---- keys and markers ----

    @Test
    void aKeyIsPendingUntilItHasBeenRecomputed() {
        LocalDate day = LocalDate.parse("2025-01-25");
        interpretations(day, 4, Map.of("POS", 1));
        RollupKey key = new RollupKey(SEROLOGY, dengue(), day);

        assertThat(pending()).contains(key);

        recompute(SEROLOGY, dengue(), day);

        assertThat(pending()).doesNotContain(key);
        assertThat(marked(SEROLOGY, dengue(), day)).isTrue();
    }

    @Test
    void storedRowsWithoutRawResultsOrMarkerArePendingSoTheyGetRemoved() {
        LocalDate day = LocalDate.parse("2025-01-26");
        jdbc.sql("""
                        INSERT INTO daily_result_stats (department_id, test_definition_id, day, region, total_count,
                                                        eligible_count, positive_count, numeric_count, numeric_sum,
                                                        numeric_sum_sq, abnormal_count, computed_at)
                        VALUES (:department, :test, :day, 4, 7, 7, 1, 0, 0, 0, 0, now())
                        """)
                .param("department", SEROLOGY)
                .param("test", dengue())
                .param("day", day)
                .update();

        assertThat(pending()).contains(new RollupKey(SEROLOGY, dengue(), day));

        recompute(SEROLOGY, dengue(), day);

        assertThat(rows(SEROLOGY, dengue(), day)).isEmpty();
    }

    // ---- nightly rebuild ----

    @Test
    void theNightlyRebuildRepairsTheLastNinetyDaysAndLeavesOlderDaysAlone() throws Exception {
        LocalDate today = LocalDate.now(GUYANA);
        LocalDate lastCovered = today.minusDays(RollupBuilds.NIGHTLY_DAYS - 1L);
        LocalDate firstOutside = lastCovered.minusDays(1);
        for (LocalDate day : List.of(today, lastCovered, firstOutside)) {
            interpretations(day, 4, Map.of("POS", 2));
            recompute(SEROLOGY, dengue(), day);
            corrupt(SEROLOGY, dengue(), day);
        }

        builds.submitNightlyRebuild().get(60, TimeUnit.SECONDS);

        assertThat(single(SEROLOGY, dengue(), today).total()).isEqualTo(2);
        assertThat(single(SEROLOGY, dengue(), lastCovered).total()).isEqualTo(2);
        assertThat(single(SEROLOGY, dengue(), firstOutside).total())
                .as("older than the nightly window")
                .isEqualTo(999);

        recompute(SEROLOGY, dengue(), firstOutside);
    }

    @Test
    void theNightlyRebuildRunsAtTwoOClockGuyanaTime() throws Exception {
        org.springframework.scheduling.annotation.Scheduled schedule = RollupBuilds.class
                .getDeclaredMethod("nightly")
                .getAnnotation(org.springframework.scheduling.annotation.Scheduled.class);

        assertThat(schedule.cron()).contains("0 0 2 * * *");
        assertThat(schedule.zone()).isEqualTo("America/Guyana");
    }

    // ---- bulk load hook (the seed's completion) ----

    @Test
    void aRolledBackBulkLoadKeepsTheMarkersAndRequestsNoRebuild() {
        LocalDate day = LocalDate.parse("2025-02-01");
        interpretations(day, 4, Map.of("POS", 1));
        recompute(SEROLOGY, dengue(), day);
        awaitReady();

        AccessContextHolder.runInSystemScope(
                "integration-test",
                () -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                    events.publishEvent(new BulkDataLoaded("seed"));
                    assertThat(markers())
                            .as("cleared inside the writer's transaction")
                            .isZero();
                    status.setRollbackOnly();
                }));

        assertThat(marked(SEROLOGY, dengue(), day)).isTrue();
        assertThat(builds.isReady()).isTrue();
    }

    @Test
    void aCommittedBulkLoadTakesReadinessDownUntilEveryKeyIsRebuilt() throws Exception {
        LocalDate day = LocalDate.parse("2025-02-02");
        interpretations(day, 4, Map.of("POS", 1));
        recompute(SEROLOGY, dengue(), day);
        corrupt(SEROLOGY, dengue(), day);
        awaitReady();

        try (HeldKey held = HeldKey.hold(this, new RollupKey(SEROLOGY, dengue(), day))) {
            AccessContextHolder.runInSystemScope(
                    "integration-test",
                    () -> new TransactionTemplate(transactionManager)
                            .executeWithoutResult(status -> events.publishEvent(new BulkDataLoaded("seed"))));

            assertThat(builds.isReady()).isFalse();
        }

        awaitReady();
        assertThat(single(SEROLOGY, dengue(), day).total()).isEqualTo(1);
        assertThat(marked(SEROLOGY, dengue(), day)).isTrue();
    }

    // ---- readiness and the 503 answer ----

    @Test
    void whileTheRollupsAreBuiltStatisticsAnswer503AndReadinessIsOutOfService() throws Exception {
        LocalDate day = LocalDate.parse("2025-02-03");
        interpretations(day, 4, Map.of("POS", 1));
        recompute(SEROLOGY, dengue(), day);
        awaitReady();
        assertThat(probe().getResponse().getStatus()).isEqualTo(200);
        assertThat(indicator.health().getStatus()).isEqualTo(Status.UP);
        assertThat(health.healthForPath("readiness").getStatus()).isEqualTo(Status.UP);

        try (HeldKey held = HeldKey.hold(this, new RollupKey(SEROLOGY, dengue(), day))) {
            builds.requestFullRebuild();

            MvcResult preparing = probe();
            assertThat(preparing.getResponse().getStatus()).isEqualTo(503);
            assertThat(preparing.getResponse().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            assertThat(preparing.getResponse().getHeader(HttpHeaders.RETRY_AFTER))
                    .isEqualTo(Long.toString(RollupReadiness.RETRY_AFTER.toSeconds()));
            JsonNode problem = json(preparing);
            assertThat(problem.get("title").asString()).isEqualTo("Statistics are being prepared");
            assertThat(problem.get("detail").asString()).isEqualTo(StatisticsPreparingException.DETAIL);
            assertThat(problem.get("status").asInt()).isEqualTo(503);
            assertThat(problem.get("instance").asString())
                    .as("never the request path")
                    .isEqualTo("/");

            assertThat(indicator.health().getStatus()).isEqualTo(Status.OUT_OF_SERVICE);
            assertThat(health.healthForPath("readiness").getStatus()).isEqualTo(Status.OUT_OF_SERVICE);
            assertThat(mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                    "/actuator/health/readiness"))
                            .andReturn()
                            .getResponse()
                            .getStatus())
                    .isEqualTo(503);
        }

        awaitReady();
        assertThat(probe().getResponse().getStatus()).isEqualTo(200);
        assertThat(indicator.health().getStatus()).isEqualTo(Status.UP);
        assertThat(health.healthForPath("readiness").getStatus()).isEqualTo(Status.UP);
    }

    // ---- helpers ----

    /** One stored rollup row, without its sums. */
    private record Row(int region, int total, int eligible, int positive, int numeric, int abnormal) {}

    /** Holds a key's advisory lock in an open transaction on another thread, so a build waits on that key. */
    private static final class HeldKey implements AutoCloseable {

        private final CountDownLatch release = new CountDownLatch(1);
        private final ExecutorService thread = Executors.newSingleThreadExecutor();
        private final Future<?> holder;

        private HeldKey(RollupServiceIT test, RollupKey key) throws InterruptedException {
            CountDownLatch held = new CountDownLatch(1);
            holder = thread.submit(() -> AccessContextHolder.runInSystemScope(
                    "integration-test",
                    () -> new TransactionTemplate(test.transactionManager).executeWithoutResult(status -> {
                        test.jdbc
                                .sql("SELECT pg_advisory_xact_lock(hashtextextended(:lockName, 0))")
                                .param("lockName", key.lockName())
                                .query(rs -> {});
                        held.countDown();
                        try {
                            release.await(120, TimeUnit.SECONDS);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                    })));
            assertThat(held.await(60, TimeUnit.SECONDS)).isTrue();
        }

        static HeldKey hold(RollupServiceIT test, RollupKey key) throws InterruptedException {
            return new HeldKey(test, key);
        }

        @Override
        public void close() throws Exception {
            release.countDown();
            holder.get(60, TimeUnit.SECONDS);
            thread.shutdownNow();
        }
    }

    private MvcResult probe() throws Exception {
        return getAs(DIRECTOR, "/api/v1/test-only/statistics");
    }

    private void awaitReady() {
        await(builds::isReady);
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("condition not met in time");
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted while waiting");
            }
        }
    }

    private int recompute(UUID department, UUID test, LocalDate day) {
        return AccessContextHolder.callInSystemScope(
                "integration-test", () -> service.recompute(department, test, day));
    }

    private List<RollupKey> pending() {
        return AccessContextHolder.callInSystemScope("integration-test", () -> service.pendingKeys());
    }

    private Row single(UUID department, UUID test, LocalDate day) {
        List<Row> rows = rows(department, test, day);
        assertThat(rows).hasSize(1);
        return rows.getFirst();
    }

    private List<Row> rows(UUID department, UUID test, LocalDate day) {
        return jdbc.sql("""
                        SELECT region, total_count, eligible_count, positive_count, numeric_count, abnormal_count
                          FROM daily_result_stats
                         WHERE department_id = :department AND test_definition_id = :test AND day = :day
                         ORDER BY region
                        """)
                .param("department", department)
                .param("test", test)
                .param("day", day)
                .query((rs, number) -> new Row(
                        rs.getInt("region"),
                        rs.getInt("total_count"),
                        rs.getInt("eligible_count"),
                        rs.getInt("positive_count"),
                        rs.getInt("numeric_count"),
                        rs.getInt("abnormal_count")))
                .list();
    }

    private boolean marked(UUID department, UUID test, LocalDate day) {
        return jdbc.sql("""
                        SELECT count(*) FROM rollup_build_progress
                         WHERE department_id = :department AND test_definition_id = :test AND day = :day
                        """)
                        .param("department", department)
                        .param("test", test)
                        .param("day", day)
                        .query(Long.class)
                        .single()
                == 1;
    }

    private long markers() {
        return jdbc.sql("SELECT count(*) FROM rollup_build_progress")
                .query(Long.class)
                .single();
    }

    /** Makes the stored row visibly wrong, so a test can see whether it was recomputed. */
    private void corrupt(UUID department, UUID test, LocalDate day) {
        jdbc.sql("""
                        UPDATE daily_result_stats SET total_count = 999
                         WHERE department_id = :department AND test_definition_id = :test AND day = :day
                        """)
                .param("department", department)
                .param("test", test)
                .param("day", day)
                .update();
    }

    private UUID dengue() {
        return testId(SEROLOGY, "dengue_ns1");
    }

    private UUID dengueSchema() {
        return currentSchema(dengue());
    }

    private UUID glucose() {
        return testId(HAEM_CHEM, "glucose");
    }

    private UUID testId(UUID department, String code) {
        return jdbc.sql("SELECT id FROM test_definition WHERE department_id = :department AND code = :code")
                .param("department", department)
                .param("code", code)
                .query(UUID.class)
                .single();
    }

    private UUID currentSchema(UUID test) {
        return jdbc.sql("SELECT current_form_schema_id FROM test_definition WHERE id = :test")
                .param("test", test)
                .query(UUID.class)
                .single();
    }

    private static Instant noon(LocalDate day) {
        return day.atTime(12, 0).atZone(GUYANA).toInstant();
    }

    /** {@code counts}: interpretation code to how many Dengue NS1 results to enter at noon of {@code day}. */
    private void interpretations(LocalDate day, int region, Map<String, Integer> counts) {
        counts.forEach((code, count) -> {
            for (int i = 0; i < count; i++) {
                qualitative(SEROLOGY, dengue(), dengueSchema(), noon(day), code, region);
            }
        });
    }

    private UUID qualitative(
            UUID department, UUID test, UUID schema, Instant receivedAt, String interpretation, int region) {
        UUID sample = sample(department, receivedAt, region);
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                            received_at, interpretation, status, entered_by, entered_at, released_at)
                        VALUES (:id, :sample, :department, :test, :schema, :receivedAt, :interpretation, 'ENTERED',
                                :enteredBy, :receivedAt, :receivedAt)
                        """)
                .param("id", id)
                .param("sample", sample)
                .param("department", department)
                .param("test", test)
                .param("schema", schema)
                .param("receivedAt", SqlFixtures.utc(receivedAt))
                .param("interpretation", interpretation)
                .param("enteredBy", userId(ADMIN))
                .update();
        return id;
    }

    private void numeric(LocalDate day, String value, String flags) {
        Instant receivedAt = noon(day);
        UUID sample = sample(HAEM_CHEM, receivedAt, 4);
        jdbc.sql("""
                        INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                            received_at, value_numeric, flags, status, entered_by, entered_at,
                                            released_at)
                        VALUES (:id, :sample, :department, :test, :schema, :receivedAt, :value,
                                CAST(:flags AS text[]), 'ENTERED', :enteredBy, :receivedAt, :receivedAt)
                        """)
                .param("id", UUID.randomUUID())
                .param("sample", sample)
                .param("department", HAEM_CHEM)
                .param("test", glucose())
                .param("schema", currentSchema(glucose()))
                .param("receivedAt", SqlFixtures.utc(receivedAt))
                .param("value", new BigDecimal(value))
                .param("flags", flags)
                .param("enteredBy", userId(ADMIN))
                .update();
    }

    /** A sample of a new coded patient living in {@code region}. */
    private UUID sample(UUID department, Instant receivedAt, int region) {
        int number = SEQUENCE.incrementAndGet();
        UUID patient = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO patient (id, patient_code, sex, age_band, region, created_at)
                        VALUES (:id, :code, 'U', '25-34', :region, now())
                        """)
                .param("id", patient)
                .param("code", patientCode(number))
                .param("region", (short) region)
                .update();
        return new SqlFixtures(jdbc)
                .sample(
                        department,
                        patient,
                        "NPHRL-%06d-%04d".formatted(900_000 + number / 10_000, number % 10_000),
                        receivedAt);
    }

    /** {@code P-} plus six characters of the patient code alphabet, unique per number. */
    private static String patientCode(int number) {
        String alphabet = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";
        StringBuilder code = new StringBuilder();
        int rest = number;
        for (int i = 0; i < 6; i++) {
            code.append(alphabet.charAt(rest % alphabet.length()));
            rest /= alphabet.length();
        }
        return "P-" + code;
    }
}
