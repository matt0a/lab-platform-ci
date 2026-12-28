package gy.gov.moh.nphrl.labplatform.seed.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.LabPlatformApplication;
import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.qc.QcPostEvaluationHook;
import gy.gov.moh.nphrl.labplatform.qc.QcPreparationState;
import gy.gov.moh.nphrl.labplatform.qc.QcReadiness;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcViolation;
import gy.gov.moh.nphrl.labplatform.seed.internal.SeedEvaluationGolden.Evaluation;
import gy.gov.moh.nphrl.labplatform.seed.internal.SeedEvaluationGolden.Finding;
import gy.gov.moh.nphrl.labplatform.seed.internal.SeedEvaluationGolden.RunCounts;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * The seed ordering of the QC backfill (plan S2.3b) across real application starts on PostgreSQL 17: the readings the
 * seed writes at application-ready are evaluated within the same start, what is stored equals the reviewed golden file
 * exactly, a repeated seed changes nothing, and a seed reset deletes the checkpoints and evaluates the new readings.
 */
@Testcontainers
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class QcSeedBackfillIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");

    /** The eight tests of the two demo departments that have QC (the HIV ELISA from S3.13 U4a4b). */
    private static final int QC_TESTS = 8;

    /**
     * Three planted runs, the thirteen runs of the glucose shift from its fourth day, and (S3.13 U4a4b) the HIV ELISA's
     * two planted runs.
     */
    private static final int REJECTED_RUNS = 3 + 13 + 2;

    /**
     * Plan S2.6b (synthetic-data skill): the planted 1-3s and 2-2s runs get one synthetic corrective action each once
     * the backfill has evaluated them; the glucose shift (and the kit failure) stay open for the demo. S3.13 U4a4b: the
     * HIV ELISA's day-103 run is closed too, its day-137 run stays open.
     */
    private static final List<String> SEEDED_CLOSURES =
            List.of("creatinine day 120", "haemoglobin day 61", "hiv_elisa day 103");

    private static JdbcClient jdbc;
    private static long rejectRuleEventsAfterFirstStart;

    /**
     * S2.6b review, round 2: a test-only hook that runs in every backfill unit next to the seed's and throws once in
     * the unit of the armed test, recording the QC state it saw. The unit (evaluation, the seed's actions and the
     * checkpoint) is rolled back, the test stays pending and the backfill retries it.
     */
    @TestConfiguration(proxyBeanMethods = false)
    static class FailOnceHook {

        static final AtomicReference<String> ARMED_TEST = new AtomicReference<>();
        /** The test whose units are counted (the last one armed), whether or not it is still armed. */
        static final AtomicReference<String> WATCHED_TEST = new AtomicReference<>();

        static final AtomicInteger FAILURES = new AtomicInteger();
        static final AtomicInteger UNITS_OF_ARMED_TEST = new AtomicInteger();
        static final List<QcPreparationState> STATES_WHEN_FAILING = new CopyOnWriteArrayList<>();

        /** The next backfill unit of {@code testCode} fails once. */
        static void arm(String testCode) {
            FAILURES.set(0);
            UNITS_OF_ARMED_TEST.set(0);
            STATES_WHEN_FAILING.clear();
            WATCHED_TEST.set(testCode);
            ARMED_TEST.set(testCode);
        }

        @Bean
        QcPostEvaluationHook failOnceHook(QcConfigDirectory qcConfig, QcReadiness readiness) {
            return new QcPostEvaluationHook() {

                @Override
                public int version() {
                    return 0;
                }

                @Override
                public void afterEvaluated(
                        UUID departmentId,
                        UUID testDefinitionId,
                        gy.gov.moh.nphrl.labplatform.qc.QcSyntheticCorrectiveActions actions) {
                    String watched = WATCHED_TEST.get();
                    if (watched == null) {
                        return;
                    }
                    boolean isWatched = qcConfig.findAll().stream()
                            .anyMatch(test -> test.testDefinitionId().equals(testDefinitionId)
                                    && test.testCode().equals(watched));
                    if (!isWatched) {
                        return;
                    }
                    UNITS_OF_ARMED_TEST.incrementAndGet();
                    if (ARMED_TEST.compareAndSet(watched, null)) {
                        FAILURES.incrementAndGet();
                        STATES_WHEN_FAILING.add(readiness.state());
                        throw new IllegalStateException("injected failure in a QC backfill unit (test only)");
                    }
                }
            };
        }
    }

    @BeforeAll
    static void seedAndWaitForTheBackfill() {
        jdbc = JdbcClient.create(
                new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        // The seed's bulk load requests a background pass; its creatinine unit fails once and is retried.
        FailOnceHook.arm("creatinine");
        try (ConfigurableApplicationContext seeded = start()) {
            awaitEverythingEvaluated();
            awaitReady(seeded);
            rejectRuleEventsAfterFirstStart = auditRows("QC_RUN_REJECT_RULES_ADDED");
            // Plan S3.3: the alerts listener receives every backfill finding; wait until each delivery completed.
            org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(60))
                    .until(() -> count(REJECT_RULE_PUBLICATIONS + " AND completion_date IS NOT NULL")
                            == rejectRuleEventsAfterFirstStart);
        }
    }

    private static final String REJECT_RULE_PUBLICATIONS = """
            SELECT count(*) FROM event_publication
             WHERE event_type = 'gy.gov.moh.nphrl.labplatform.qc.QcRunRejectRulesAdded'
               AND listener_id LIKE '%QcAlertListener%'
            """;

    /**
     * S2.6b review, round 2: the first start's creatinine unit failed once inside the backfill, while QC was still
     * PREPARING, and was retried; the planted action was recorded exactly once (checked with every other closure in
     * {@link #theSeedClosesThePlantedOneThreeSAndTwoTwoSRunsAndLeavesTheGlucoseShiftOpen}).
     */
    @Test
    @Order(1)
    void aBackgroundPassWhoseUnitFailsOnceStaysPreparingAndRetries() {
        assertFailedOnceAndRetried();
    }

    @Test
    @Order(1)
    void theSeedIsEvaluatedInTheSameStartAndEveryTestIsCheckpointed() {
        // S2.15 (D61): haemoglobin and WBC read three control levels, glucose and creatinine two, three kits two each;
        // S3.13 U4a4b: the HIV ELISA reads four limit controls on each of the window's 128 working days.
        assertThat(count("SELECT count(*) FROM qc_measurement")).isEqualTo((3 + 3 + 2 + 2 + 3 * 2) * 180L + 4 * 128L);
        assertThat(count("SELECT count(*) FROM qc_run WHERE test_definition_id = (SELECT id FROM test_definition"
                        + " WHERE code = 'hiv_elisa')"))
                .as("one HIV ELISA run per working day of the golden window")
                .isEqualTo(128);
        assertThat(count("SELECT count(*) FROM qc_measurement WHERE evaluated_at IS NULL"))
                .isZero();
        assertThat(count("SELECT count(*) FROM qc_backfill_progress")).isEqualTo(QC_TESTS);
    }

    @Test
    @Order(2)
    void whatTheBackfillStoredEqualsTheReviewedFileExactly() {
        Evaluation stored = storedEvaluation(jdbc);

        assertThat(SeedEvaluationGolden.render(stored)).isEqualTo(SeedEvaluationGolden.readFile());
        QcSeedGoldenFileTest.assertPlantedNarrative(stored.findings());
        QcSeedGoldenFileTest.assertThirtyCleanDays(stored);
    }

    @Test
    @Order(3)
    void everyRejectedRunWasAnnouncedOnceAndAuditedWithoutAnActor() {
        assertThat(rejectRuleEventsAfterFirstStart).isEqualTo(REJECTED_RUNS);
        assertThat(count("SELECT count(*) FROM qc_run WHERE status = 'REJECTED' AND review_state = 'OPEN'"))
                .as("every rejected run but the two closed by the seed's corrective actions")
                .isEqualTo(REJECTED_RUNS - SEEDED_CLOSURES.size());
        assertThat(count("SELECT count(*) FROM qc_run WHERE status = 'REJECTED'"))
                .isEqualTo(REJECTED_RUNS);
        assertThat(count("""
                        SELECT count(*) FROM audit_event
                         WHERE action = 'QC_RUN_REJECT_RULES_ADDED' AND actor_id IS NOT NULL
                        """)).isZero();
        assertThat(auditRows("QC_MEASUREMENT_RECORDED"))
                .as("the backfill records no new readings")
                .isZero();
    }

    /** Historical findings are audited as backfill findings, which Stage 3 alerts must not announce as new. */
    @Test
    @Order(3)
    void historicalFindingsAreAuditedAsBackfillFindingsFromTheBackfillScope() {
        assertThat(count("""
                        SELECT count(*) FROM audit_event
                         WHERE action = 'QC_RUN_REJECT_RULES_ADDED'
                           AND diff ->> 'origin' = 'BACKFILL' AND diff ->> 'source' = 'qc-backfill'
                        """)).isEqualTo(REJECTED_RUNS);
    }

    /**
     * The registry contract from Stage 3 (plan S2.3b, S3.3): the alerts listener is the first transactional consumer
     * of the QC events, so the registry now tracks {@code QcRunRejectRulesAdded} for it (and no other QC event: none
     * has a transactional consumer). Every backfill finding of the seeded history was delivered, and the first start
     * stayed quiet: no alert and no notification. The audit log still records every finding.
     */
    @Test
    @Order(3)
    void theAlertsListenerReceivesEveryBackfillFindingAndRaisesNothing() {
        assertThat(count("""
                        SELECT count(*) FROM event_publication
                         WHERE event_type LIKE '%.qc.Qc%'
                           AND event_type <> 'gy.gov.moh.nphrl.labplatform.qc.QcRunRejectRulesAdded'
                        """)).isZero();
        assertThat(count(REJECT_RULE_PUBLICATIONS)).isEqualTo(REJECTED_RUNS);
        assertThat(count(REJECT_RULE_PUBLICATIONS + " AND completion_date IS NOT NULL"))
                .isEqualTo(REJECTED_RUNS);
        assertThat(count("SELECT count(*) FROM alert_event")).isZero();
        assertThat(count("SELECT count(*) FROM notification")).isZero();
        assertThat(auditRows("QC_RUN_REJECT_RULES_ADDED")).isEqualTo(REJECTED_RUNS);
    }

    /**
     * Plan S2.6b: after the first start the planted 1-3s (creatinine, day 120) and 2-2s (haemoglobin, day 61) runs
     * are CLOSED with one synthetic corrective action each, recorded by the Haem/Chem lab head login and audited once
     * from the backfill's scope (the actions are written in its unit); every glucose run of the shift and the Dengue kit failure stay OPEN.
     */
    @Test
    @Order(3)
    void theSeedClosesThePlantedOneThreeSAndTwoTwoSRunsAndLeavesTheGlucoseShiftOpen() {
        assertSeededClosures();
        assertThat(runsWhere("r.review_state = 'OPEN'"))
                .as("the glucose shift and the kit failure stay open for the demo")
                .hasSize(REJECTED_RUNS - SEEDED_CLOSURES.size())
                .allSatisfy(run -> assertThat(run).matches("(glucose|dengue_igm) day \\d+|hiv_elisa day 137"));
    }

    @Test
    @Order(4)
    void aSecondStartWithTheSeedOnChangesNothing() {
        String before = storedRows(jdbc);
        String actionsBefore = correctiveActions();
        long actionAuditBefore = auditRows("QC_CORRECTIVE_ACTION_RECORDED");

        try (ConfigurableApplicationContext again = start()) {
            awaitEverythingEvaluated();
            awaitReady(again);
        }

        assertThat(storedRows(jdbc)).isEqualTo(before);
        assertThat(auditRows("QC_RUN_REJECT_RULES_ADDED")).isEqualTo(REJECTED_RUNS);
        assertThat(correctiveActions()).as("no second action").isEqualTo(actionsBefore);
        assertThat(actionAuditBefore).isEqualTo(SEEDED_CLOSURES.size());
        assertThat(auditRows("QC_CORRECTIVE_ACTION_RECORDED"))
                .as("no second audit row")
                .isEqualTo(actionAuditBefore);
    }

    /**
     * S2.6b review, round 2, the startup path: a start that finds tests pending (here every checkpoint gone, with the
     * planted runs open and without actions, as after a backfill interrupted before this step) evaluates them in the
     * startup pass; the creatinine unit fails once, QC stays PREPARING, the unit is retried, and each planted run ends
     * with exactly one action and one audit row.
     */
    @Test
    @Order(5)
    void aStartupPassWhoseUnitFailsOnceStaysPreparingAndRetries() {
        jdbc.sql("DELETE FROM qc_corrective_action").update();
        jdbc.sql("UPDATE qc_run SET review_state = 'OPEN' WHERE review_state = 'CLOSED'")
                .update();
        jdbc.sql("DELETE FROM qc_backfill_progress").update();
        long rejectRulesBefore = auditRows("QC_RUN_REJECT_RULES_ADDED");
        FailOnceHook.arm("creatinine");

        try (ConfigurableApplicationContext again = start()) {
            awaitEverythingEvaluated();
            awaitReady(again);
        }

        assertFailedOnceAndRetried();
        assertSeededClosures();
        assertThat(auditRows("QC_RUN_REJECT_RULES_ADDED"))
                .as("the stored findings were not new")
                .isEqualTo(rejectRulesBefore);
    }

    /**
     * S2.6b review, round 3, the upgrade path: a database evaluated and checkpointed before the seed's actions existed
     * (every checkpoint at post-evaluation version 0, no actions, planted runs OPEN) gets them at the next start
     * without a reset: the tests are walked again through the locked backfill unit, which plants the actions and
     * records the current version. A review someone reopened after an action (here the haemoglobin run, OPEN with a
     * person's earlier action) is not closed again; a further start changes nothing.
     */
    @Test
    @Order(6)
    void aDatabaseCheckpointedBeforeTheActionsGetsThemAtStartupWithoutAReset() {
        jdbc.sql("DELETE FROM qc_corrective_action").update();
        jdbc.sql("UPDATE qc_run SET review_state = 'OPEN' WHERE review_state = 'CLOSED'")
                .update();
        jdbc.sql("UPDATE qc_backfill_progress SET post_evaluation_version = 0").update();
        UUID reopened = jdbc.sql("""
                        SELECT r.id FROM qc_run r JOIN test_definition t ON t.id = r.test_definition_id
                         WHERE t.code = 'haemoglobin' AND r.review_state = 'OPEN'
                        """).query(UUID.class).single();
        jdbc.sql("""
                        INSERT INTO qc_corrective_action (id, department_id, test_definition_id, qc_run_id, action,
                                                          recorded_by, recorded_at)
                        SELECT :id, r.department_id, r.test_definition_id, r.id, 'Re-ran the controls (test only).',
                               (SELECT id FROM app_user WHERE username = 'haemchem.head'), r.review_changed_at
                          FROM qc_run r WHERE r.id = :run
                        """).param("id", UUID.randomUUID()).param("run", reopened).update();
        assertThat(count("SELECT count(*) FROM qc_backfill_progress")).isEqualTo(QC_TESTS);

        try (ConfigurableApplicationContext upgraded = start()) {
            awaitReady(upgraded);
        }

        // S3.13 U4a4b: the HIV ELISA's planted run gets its action as the creatinine run does.
        assertThat(runsWhere("r.review_state = 'CLOSED'"))
                .containsExactlyInAnyOrder("creatinine day 120", "hiv_elisa day 103");
        assertThat(runsWhere("r.review_state = 'OPEN' AND r.test_definition_id IN"
                        + " (SELECT id FROM test_definition WHERE code = 'haemoglobin')"))
                .as("the reopened review is left to a person")
                .containsExactly("haemoglobin day 61");
        assertThat(count("SELECT count(*) FROM qc_corrective_action WHERE qc_run_id = '" + reopened + "'"))
                .isOne();
        assertThat(count("SELECT count(*) FROM qc_backfill_progress WHERE post_evaluation_version = 1"))
                .as("every test records the current post-evaluation version")
                .isEqualTo(QC_TESTS);
        String actionsAfterUpgrade = correctiveActions();
        long actionAuditAfterUpgrade = auditRows("QC_CORRECTIVE_ACTION_RECORDED");
        String rowsAfterUpgrade = storedRows(jdbc);

        try (ConfigurableApplicationContext again = start()) {
            awaitReady(again);
        }

        assertThat(correctiveActions()).as("no duplicate action").isEqualTo(actionsAfterUpgrade);
        assertThat(auditRows("QC_CORRECTIVE_ACTION_RECORDED"))
                .as("no duplicate audit row")
                .isEqualTo(actionAuditAfterUpgrade);
        assertThat(storedRows(jdbc)).isEqualTo(rowsAfterUpgrade);
    }

    @Test
    @Order(7)
    void aSeedResetDeletesTheCheckpointsAndEvaluatesTheNewReadings() {
        UUID withoutReadings =
                new SqlFixtures(jdbc).numericTest(SeededDepartments.HAEM_CHEM_ID, "qcresetprobe", "mmol/L");
        jdbc.sql("""
                        INSERT INTO qc_backfill_progress (test_definition_id, department_id, completed_at)
                        VALUES (:test, :department, now())
                        """)
                .param("test", withoutReadings)
                .param("department", SeededDepartments.HAEM_CHEM_ID)
                .update();
        String completedBefore = checkpoints();
        String actionsBefore = correctiveActions();
        FailOnceHook.arm("haemoglobin");

        try (ConfigurableApplicationContext reset = start("--labplatform.seed.reset=true")) {
            awaitEverythingEvaluated();
            awaitReady(reset);
        }

        // Plan S2.6b: the reset deleted the actions with their runs; the new runs get one new action each, also when
        // the background pass after the reset fails once in the haemoglobin unit.
        assertFailedOnceAndRetried();
        assertSeededClosures();
        assertThat(correctiveActions()).as("new actions").isNotEqualTo(actionsBefore);

        assertThat(count("SELECT count(*) FROM qc_backfill_progress WHERE test_definition_id = '" + withoutReadings
                        + "'"))
                .as("a checkpoint of a test without readings does not survive the reset")
                .isZero();
        assertThat(count("SELECT count(*) FROM qc_backfill_progress")).isEqualTo(QC_TESTS);
        assertThat(checkpoints()).isNotEqualTo(completedBefore);
        assertThat(SeedEvaluationGolden.render(storedEvaluation(jdbc))).isEqualTo(SeedEvaluationGolden.readFile());
    }

    // ---- helpers ----

    private static void assertFailedOnceAndRetried() {
        assertThat(FailOnceHook.FAILURES.get()).as("the armed unit failed once").isOne();
        assertThat(FailOnceHook.STATES_WHEN_FAILING)
                .as("QC was not ready while the unit failed")
                .containsExactly(QcPreparationState.PREPARING);
        assertThat(FailOnceHook.UNITS_OF_ARMED_TEST.get())
                .as("the failed unit was retried")
                .isGreaterThanOrEqualTo(2);
        assertThat(FailOnceHook.ARMED_TEST.get()).isNull();
    }

    /**
     * Exactly the planted runs are CLOSED, each with exactly one synthetic action recorded by {@code haemchem.head},
     * and each action has exactly one audit row from the backfill's scope naming it (never its text).
     */
    private static void assertSeededClosures() {
        assertThat(runsWhere("r.review_state = 'CLOSED'")).containsExactlyInAnyOrderElementsOf(SEEDED_CLOSURES);
        List<Map<String, Object>> actions = jdbc.sql("""
                        SELECT a.id, a.action, a.is_synthetic, u.username, t.code AS test,
                               a.recorded_at = r.review_changed_at AS same,
                               (SELECT count(*) FROM audit_event e
                                 WHERE e.action = 'QC_CORRECTIVE_ACTION_RECORDED'
                                   AND e.diff ->> 'correctiveActionId' = CAST(a.id AS text)
                                   AND e.entity_id = a.qc_run_id AND e.actor_id IS NULL
                                   AND e.diff ->> 'source' = 'qc-backfill') AS audit_rows,
                               (SELECT count(*) FROM audit_event e
                                 WHERE e.diff::text LIKE '%' || a.action || '%') AS text_in_audit
                          FROM qc_corrective_action a
                          JOIN qc_run r ON r.id = a.qc_run_id
                          JOIN app_user u ON u.id = a.recorded_by
                          JOIN test_definition t ON t.id = r.test_definition_id
                        """).query().listOfRows();
        assertThat(actions).hasSize(SEEDED_CLOSURES.size()).allSatisfy(action -> {
            // S3.13 U4a4b: the HIV ELISA's action has its own text and is recorded by the Serology lab head.
            boolean elisa = "hiv_elisa".equals(action.get("test"));
            assertThat(action.get("action"))
                    .isEqualTo(elisa ? PlantedQcProblems.ELISA_ACTION_TEXT : PlantedCorrectiveActions.TEXT);
            assertThat(action.get("is_synthetic")).isEqualTo(true);
            assertThat(action.get("username")).isEqualTo(elisa ? "serology.head" : "haemchem.head");
            assertThat(action.get("same"))
                    .as("the review closed when the action was recorded")
                    .isEqualTo(true);
            assertThat(action.get("audit_rows")).isEqualTo(1L);
            assertThat(action.get("text_in_audit")).isEqualTo(0L);
        });
        assertThat(actions)
                .allSatisfy(action -> assertThat(((String) action.get("action")).toLowerCase(java.util.Locale.ROOT))
                        .contains("synthetic"));
        assertThat(actions).extracting(action -> action.get("test")).contains("hiv_elisa");
    }

    /** {@code <test> day <n>} of each run matching {@code condition} (n counted from the seed's first day). */
    private static List<String> runsWhere(String condition) {
        return jdbc.sql("""
                        SELECT t.code || ' day '
                               || ((r.run_at AT TIME ZONE 'America/Guyana')::date - CAST(:firstDay AS date))
                          FROM qc_run r JOIN test_definition t ON t.id = r.test_definition_id
                         WHERE
                        """ + condition)
                .param(
                        "firstDay",
                        SeedEvaluationGolden.ANCHOR
                                .minusDays(SeedContext.DAYS - 1L)
                                .toString())
                .query(String.class)
                .list();
    }

    /** Every corrective action as text, in id order. */
    private static String correctiveActions() {
        return jdbc.sql("""
                        SELECT coalesce(string_agg(concat_ws('|', id, qc_run_id, action, recorded_by, recorded_at),
                                                   ';' ORDER BY id), '')
                          FROM qc_corrective_action
                        """).query(String.class).single();
    }

    /**
     * QC is READY: every backfill unit, with the seeded corrective actions written inside it, has committed.
     */
    private static void awaitReady(ConfigurableApplicationContext context) {
        QcReadiness readiness = context.getBean(QcReadiness.class);
        await(readiness::isReady);
    }

    /** The stored evaluation, in the golden file's shape. */
    static Evaluation storedEvaluation(JdbcClient jdbc) {
        List<Finding> findings = new ArrayList<>(jdbc.sql("""
                        SELECT t.code, l.lot_no, l.level, l.control_name,
                               CAST(m.measured_at AT TIME ZONE 'America/Guyana' AS date) - CAST(:firstDay AS date) AS day,
                               array_to_string(m.violations, ',') AS violations
                          FROM qc_measurement m
                          JOIN qc_lot l ON l.id = m.qc_lot_id
                          JOIN test_definition t ON t.id = m.test_definition_id
                         WHERE cardinality(m.violations) > 0
                        """)
                .param(
                        "firstDay",
                        SeedEvaluationGolden.ANCHOR
                                .minusDays(SeedContext.DAYS - 1L)
                                .toString())
                .query((rs, row) -> new Finding(
                        rs.getString("code"),
                        rs.getString("lot_no"),
                        rs.getObject("level", Integer.class),
                        rs.getString("control_name"),
                        rs.getInt("day"),
                        Arrays.stream(rs.getString("violations").split(","))
                                .map(QcViolation::fromCode)
                                .sorted()
                                .map(QcViolation::code)
                                .toList()))
                .list());
        Map<String, RunCounts> runs = new TreeMap<>();
        jdbc.sql("""
                        SELECT t.code,
                               count(*) FILTER (WHERE r.status = 'ACCEPTED') AS accepted,
                               count(*) FILTER (WHERE r.status = 'WARNING') AS warning,
                               count(*) FILTER (WHERE r.status = 'REJECTED') AS rejected
                          FROM qc_run r JOIN test_definition t ON t.id = r.test_definition_id
                         GROUP BY t.code
                        """)
                .query((rs, row) -> Map.entry(
                        rs.getString("code"),
                        new RunCounts(rs.getLong("accepted"), rs.getLong("warning"), rs.getLong("rejected"))))
                .list()
                .forEach(entry -> runs.put(entry.getKey(), entry.getValue()));
        return new Evaluation(findings, runs);
    }

    /** Every evaluation, status, review, version and checkpoint; equal means nothing was written. */
    static String storedRows(JdbcClient jdbc) {
        return jdbc.sql("""
                        SELECT md5(
                            coalesce((SELECT string_agg(concat_ws('|', id, status, review_state, review_changed_at,
                                                                  version), ';' ORDER BY id) FROM qc_run), '')
                            || '#' || coalesce((SELECT string_agg(concat_ws('|', id, z_score, violations,
                                                                            evaluated_at, version), ';' ORDER BY id)
                                                  FROM qc_measurement), '')
                            || '#' || coalesce((SELECT string_agg(concat_ws('|', test_definition_id, completed_at),
                                                                  ';' ORDER BY test_definition_id)
                                                  FROM qc_backfill_progress), ''))
                        """).query(String.class).single();
    }

    private static String checkpoints() {
        return jdbc.sql("""
                        SELECT string_agg(concat_ws('|', test_definition_id, completed_at), ';'
                                          ORDER BY test_definition_id)
                          FROM qc_backfill_progress
                        """).query(String.class).single();
    }

    private static long auditRows(String action) {
        return jdbc.sql("SELECT count(*) FROM audit_event WHERE action = :action")
                .param("action", action)
                .query(Long.class)
                .single();
    }

    private static long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    private static void awaitEverythingEvaluated() {
        await(() -> count("SELECT count(*) FROM qc_measurement WHERE evaluated_at IS NULL") == 0
                && count("SELECT count(*) FROM qc_backfill_progress") == QC_TESTS);
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(180);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("condition not met in time");
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted while waiting");
            }
        }
    }

    /**
     * Starts the application with the seed on, as CI does, plus the {@link FailOnceHook} (inert unless armed) and a
     * one-second retry delay so a failed unit is retried quickly.
     */
    private static ConfigurableApplicationContext start(String... extra) {
        SpringApplication application = new SpringApplication(LabPlatformApplication.class, FailOnceHook.class);
        application.setRegisterShutdownHook(false);
        List<String> args = new ArrayList<>(List.of(
                "--spring.profiles.active=ci",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.docker.compose.enabled=false",
                "--server.port=0",
                "--labplatform.jobs.worker.enabled=false",
                "--labplatform.security.jwt-secret=fake-test-only-qc-seed-backfill-jwt-secret-000000000",
                "--labplatform.seed.user-password=fake-test-only-qc-seed-backfill-password",
                "--labplatform.seed.enabled=true",
                "--labplatform.seed.anchor=" + SeedEvaluationGolden.ANCHOR,
                "--labplatform.qc.backfill.retry-delay=PT1S"));
        args.addAll(List.of(extra));
        return application.run(args.toArray(String[]::new));
    }
}
