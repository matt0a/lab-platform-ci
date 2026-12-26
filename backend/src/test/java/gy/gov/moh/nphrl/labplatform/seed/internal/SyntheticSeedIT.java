package gy.gov.moh.nphrl.labplatform.seed.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.seed.internal.QcSeedData.Lot;
import gy.gov.moh.nphrl.labplatform.seed.internal.QcSeedData.Measurement;
import gy.gov.moh.nphrl.labplatform.seed.internal.QcSeedData.Run;
import gy.gov.moh.nphrl.labplatform.seed.internal.SeedJdbc.SeedTable;
import gy.gov.moh.nphrl.labplatform.seed.internal.SyntheticSeeder.ComponentReport;
import gy.gov.moh.nphrl.labplatform.seed.internal.SyntheticSeeder.SeedReport;
import gy.gov.moh.nphrl.labplatform.shared.BulkDataLoaded;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The synthetic QC seed end to end on PostgreSQL 17 (plan S1.10), started exactly as CI starts it: profile
 * {@code ci}, {@code labplatform.seed.enabled=true} and the fixed anchor, with the dev user seeder creating the
 * data-entry logins first. The seed has run once the context is up.
 *
 * <p>Tests may reset and re-seed, but each leaves the database seeded with the default anchor. A test-only
 * {@link TestHook} component runs after the QC component inside the seed transaction, so tests can make a run fail
 * or pause after the QC rows are written (atomicity and concurrency).
 */
@SpringBootTest(
        properties = {
            "labplatform.security.jwt-secret=fake-test-only-seed-jwt-secret-000000000000000000000",
            "labplatform.seed.user-password=fake-test-only-seed-password",
            "labplatform.seed.enabled=true",
            "labplatform.seed.anchor=" + SyntheticSeedIT.ANCHOR,
            // These tests examine the raw rows the seed writes; the backfill's evaluation of them is QcSeedBackfillIT.
            "labplatform.qc.backfill.enabled=false",
            "labplatform.jobs.worker.enabled=false"
        })
@ActiveProfiles("ci")
@Import({TestcontainersConfiguration.class, SyntheticSeedIT.HookConfiguration.class})
@ExtendWith(OutputCaptureExtension.class)
class SyntheticSeedIT {

    static final String ANCHOR = "2026-11-16";

    static final TestHook HOOK = new TestHook();

    static final BulkLoadRecorder BULK_LOADS = new BulkLoadRecorder();

    /** Registers {@link #HOOK} as a seed component, and the recorder of the seed's completion event. */
    @TestConfiguration(proxyBeanMethods = false)
    static class HookConfiguration {

        @Bean
        SeedComponent testHook() {
            return HOOK;
        }

        @Bean
        BulkLoadRecorder bulkLoadRecorder() {
            return BULK_LOADS;
        }
    }

    /** Records the {@link BulkDataLoaded} events the seed publishes. */
    static final class BulkLoadRecorder {

        final List<BulkDataLoaded> events = new CopyOnWriteArrayList<>();

        @EventListener
        void on(BulkDataLoaded event) {
            events.add(event);
        }
    }

    /** A seed component after QC that writes nothing and runs {@link #onSeed} (no-op by default). */
    static final class TestHook implements SeedComponent, Ordered {

        volatile Runnable onSeed = () -> {};

        @Override
        public String name() {
            return "test-hook";
        }

        @Override
        public Map<String, Long> counts() {
            return Map.of();
        }

        @Override
        public Map<String, Long> seed(SeedContext context) {
            onSeed.run();
            return Map.of();
        }

        @Override
        public Map<String, Long> deleteSynthetic() {
            return Map.of();
        }

        @Override
        public int getOrder() {
            return QcSeed.ORDER + 100;
        }
    }

    @AfterEach
    void resetHook() {
        HOOK.onSeed = () -> {};
    }

    private static final LocalDate ANCHOR_DATE = LocalDate.parse(ANCHOR);

    /** S3.13 U4a4b: the HIV ELISA runs on the 128 working days of the golden window. */
    private static final int ELISA_RUNS = 128;

    /** QC lots: 26 numeric and kit lots (S2.15), and the HIV ELISA's 4 limit lots (S3.13 U4a4b). */
    private static final long QC_LOTS = 26 + 4;

    /** QC runs: 7 tests x 180 days, and one HIV ELISA run per working day. */
    private static final long QC_RUNS = 7 * 180 + ELISA_RUNS;

    /** QC readings: 2880 numeric and kit readings, and four HIV ELISA readings per run. */
    private static final long QC_MEASUREMENTS = 2880 + 4 * ELISA_RUNS;

    /** The counts as the seed logs them: {@code 30 lots, 1388 runs, 3392 measurements}. */
    private static final String QC_COUNTS_TEXT =
            QC_LOTS + " lots, " + QC_RUNS + " runs, " + QC_MEASUREMENTS + " measurements";

    private static final LocalDate FIRST_DAY = ANCHOR_DATE.minusDays(179);

    /** Lots, runs and readings as text, in id order; equal checksums mean identical rows. */
    private static final String CHECKSUM_SQL = """
            SELECT md5(
                (SELECT string_agg(concat_ws('|', id, department_id, test_definition_id, control_type, level,
                        control_name, lot_no, target_mean, target_sd, expected_value, valid_from, valid_to,
                        is_synthetic), ';' ORDER BY id) FROM qc_lot)
                || (SELECT string_agg(concat_ws('|', id, department_id, test_definition_id, run_at, status,
                        is_synthetic), ';' ORDER BY id) FROM qc_run)
                || (SELECT string_agg(concat_ws('|', id, department_id, test_definition_id, control_type, qc_run_id,
                        qc_lot_id, value_numeric, value_text, measured_at, z_score, violations, evaluated_at,
                        entered_by, is_synthetic), ';' ORDER BY id) FROM qc_measurement))
            """;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private SyntheticSeedRunner runner;

    @Autowired
    private SyntheticSeeder seeder;

    @Autowired
    private SeedJdbc seedJdbc;

    @Autowired
    private QcConfigDirectory qcConfig;

    @Autowired
    private PlatformTransactionManager transactionManager;

    // ---- the startup run ----

    @Test
    void theSeedRanAtStartupAndWroteEveryQcRowAsSynthetic() {
        // S2.15 (D61): haemoglobin and WBC at three control levels, glucose and creatinine at two, two lots each; S3.13
        // U4a4b: the HIV ELISA's four limit lots, one run per working day (128 in the golden window), four readings.
        assertThat(count("SELECT count(*) FROM qc_lot")).isEqualTo(26 + 4);
        assertThat(count("SELECT count(*) FROM qc_lot WHERE control_type = 'NUMERIC'"))
                .isEqualTo(20);
        assertThat(count("SELECT count(*) FROM qc_lot WHERE control_type = 'CATEGORICAL'"))
                .isEqualTo(6);
        assertThat(count("SELECT count(*) FROM qc_lot WHERE control_type = 'LIMIT'"))
                .isEqualTo(4);
        assertThat(count("""
                        SELECT count(*) FROM generate_series(DATE '2026-05-21', DATE '2026-11-16', INTERVAL '1 day') d
                        WHERE extract(isodow FROM d) < 6
                        """)).as("working days of the golden window").isEqualTo(ELISA_RUNS);
        assertThat(count("SELECT count(*) FROM qc_run")).isEqualTo(7 * 180 + ELISA_RUNS);
        assertThat(count("SELECT count(*) FROM qc_measurement"))
                .isEqualTo((3 + 3 + 2 + 2 + 3 * 2) * 180 + 4 * ELISA_RUNS);

        assertThat(count("SELECT count(*) FROM qc_lot WHERE NOT is_synthetic")).isZero();
        assertThat(count("SELECT count(*) FROM qc_run WHERE NOT is_synthetic")).isZero();
        assertThat(count("SELECT count(*) FROM qc_measurement WHERE NOT is_synthetic"))
                .isZero();
        // Raw readings: the stage-2 engine evaluates them; runs start ACCEPTED like any new run.
        assertThat(count("SELECT count(*) FROM qc_measurement WHERE evaluated_at IS NOT NULL OR z_score IS NOT NULL"
                        + " OR cardinality(violations) > 0"))
                .isZero();
        assertThat(count("SELECT count(*) FROM qc_run WHERE status <> 'ACCEPTED'"))
                .isZero();
        // One run per test per Guyana day it runs, days 0-179: every day, and the HIV ELISA on working days only.
        assertThat(count("""
                        SELECT count(DISTINCT (test_definition_id, (run_at AT TIME ZONE 'America/Guyana')::date))
                        FROM qc_run
                        WHERE (run_at AT TIME ZONE 'America/Guyana')::date BETWEEN DATE '2026-05-21' AND DATE '2026-11-16'
                        """)).isEqualTo(7 * 180 + ELISA_RUNS);
        assertThat(count("""
                        SELECT count(*) FROM qc_run r JOIN test_definition t ON t.id = r.test_definition_id
                        WHERE t.code = 'hiv_elisa' AND extract(isodow FROM (r.run_at AT TIME ZONE 'America/Guyana')) >= 6
                        """)).as("no HIV ELISA run at a weekend").isZero();
    }

    @Test
    void theStoredRowsAreExactlyTheGeneratedRows() {
        QcSeedData expected = AccessContextHolder.callInSystemScope(
                "seed-test",
                () -> new TransactionTemplate(transactionManager)
                        .execute(status ->
                                new QcSeedGenerator().generate(qcConfig.findAll(), SeedContext.of(ANCHOR_DATE))));

        assertThat(storedLots())
                .isEqualTo(expected.lots().stream()
                        .sorted(Comparator.comparing(Lot::id))
                        .toList());
        assertThat(storedRuns())
                .isEqualTo(expected.runs().stream()
                        .sorted(Comparator.comparing(Run::id))
                        .toList());
        assertThat(storedMeasurements())
                .isEqualTo(expected.measurements().stream()
                        .sorted(Comparator.comparing(Measurement::id))
                        .toList());
        // So the generator's checks (QcSeedGeneratorTest) hold for the stored data too, including the only reject
        // findings being the planted ones.
        QcSeedData stored = new QcSeedData(storedLots(), storedRuns(), storedMeasurements());
        assertThat(ReferenceRejectRules.rejects(stored)).isEqualTo(ReferenceRejectRules.rejects(expected));
    }

    // ---- planted problems, recomputed from the stored values and lot targets ----

    @Test
    void storedReadingsReproduceThePlantedPatterns() {
        Map<String, BigDecimal> z = storedZScores();

        for (int day = 150; day <= 165; day++) {
            assertThat(z.get("glucose L2 day " + day))
                    .as("glucose L2 day %s", day)
                    .isBetween(new BigDecimal("1.1"), new BigDecimal("1.9"));
        }
        assertThat(z.get("creatinine L1 day 120")).isEqualByComparingTo("3.4");
        assertThat(z.get("haemoglobin L1 day 60")).isEqualByComparingTo("-2.3");
        assertThat(z.get("haemoglobin L1 day 61")).isEqualByComparingTo("-2.4");
        // Outside the planted readings nothing goes beyond 3 SD.
        assertThat(z.entrySet().stream()
                        .filter(entry -> entry.getValue().abs().compareTo(BigDecimal.valueOf(3)) > 0)
                        .map(Map.Entry::getKey))
                .containsExactly("creatinine L1 day 120");
    }

    @Test
    void theDengueNs1PositiveControlReadsNegOnDay140AndIsTheOnlyKitMismatch() {
        List<String> mismatches = jdbc.sql("""
                        SELECT t.code, l.control_name, l.expected_value, m.value_text,
                               (m.measured_at AT TIME ZONE 'America/Guyana')::date AS day
                        FROM qc_measurement m
                        JOIN qc_lot l ON l.id = m.qc_lot_id
                        JOIN test_definition t ON t.id = m.test_definition_id
                        WHERE m.control_type = 'CATEGORICAL' AND m.value_text <> l.expected_value
                        """)
                .query((rs, row) -> rs.getString("code") + " " + rs.getString("control_name") + " day "
                        + dayNumber(rs.getObject("day", LocalDate.class)) + " reads " + rs.getString("value_text")
                        + " expected " + rs.getString("expected_value"))
                .list();

        assertThat(mismatches).containsExactly("dengue_igm Positive control day 140 reads NEGATIVE expected POSITIVE");
    }

    // ---- lot change ----

    @Test
    void everyNumericLevelChangesLotAtDay90() {
        record LotUse(String test, int level, String lotNo, OffsetDateTime validTo, LocalDate first, LocalDate last) {}
        List<LotUse> uses = jdbc.sql("""
                        SELECT t.code, l.level, l.lot_no, l.valid_to,
                               min((m.measured_at AT TIME ZONE 'America/Guyana')::date) AS first_day,
                               max((m.measured_at AT TIME ZONE 'America/Guyana')::date) AS last_day
                        FROM qc_lot l
                        JOIN test_definition t ON t.id = l.test_definition_id
                        JOIN qc_measurement m ON m.qc_lot_id = l.id
                        WHERE l.control_type = 'NUMERIC'
                        GROUP BY t.code, l.level, l.lot_no, l.valid_to
                        """)
                .query((rs, row) -> new LotUse(
                        rs.getString("code"),
                        rs.getInt("level"),
                        rs.getString("lot_no"),
                        rs.getObject("valid_to", OffsetDateTime.class),
                        rs.getObject("first_day", LocalDate.class),
                        rs.getObject("last_day", LocalDate.class)))
                .list();

        assertThat(uses).hasSize(20);
        Map<String, List<LotUse>> byLevel = uses.stream().collect(Collectors.groupingBy(u -> u.test() + u.level()));
        assertThat(byLevel).hasSize(10).containsKeys("haemoglobin3", "wbc3");
        Instant change = SeedContext.of(ANCHOR_DATE).dayStart(90);
        byLevel.values().forEach(lots -> {
            assertThat(lots).hasSize(2);
            LotUse previous =
                    lots.stream().filter(u -> u.validTo() != null).findFirst().orElseThrow();
            LotUse current =
                    lots.stream().filter(u -> u.validTo() == null).findFirst().orElseThrow();
            assertThat(previous.validTo().toInstant()).isEqualTo(change);
            assertThat(dayNumber(previous.first())).isZero();
            assertThat(dayNumber(previous.last())).isEqualTo(89);
            assertThat(dayNumber(current.first())).isEqualTo(90);
            assertThat(dayNumber(current.last())).isEqualTo(179);
        });
        assertThat(uses)
                .filteredOn(u -> u.test().equals("glucose") && u.level() == 2)
                .extracting(LotUse::lotNo)
                .containsExactlyInAnyOrder("GLU-L2-2608", "GLU-L2-2611");
        assertThat(jdbc.sql("SELECT target_mean FROM qc_lot WHERE lot_no = 'GLU-L2-2611'")
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo("15.0");
    }

    // ---- ownership (S1.4 constraints) ----

    @Test
    void everyRowIsConsistentWithItsDepartmentTestRunAndLot() {
        assertThat(count("""
                        SELECT count(*) FROM qc_measurement m
                        JOIN qc_run r ON r.id = m.qc_run_id
                        JOIN qc_lot l ON l.id = m.qc_lot_id
                        WHERE m.department_id <> r.department_id OR m.department_id <> l.department_id
                           OR m.test_definition_id <> r.test_definition_id
                           OR m.test_definition_id <> l.test_definition_id
                           OR m.control_type <> l.control_type
                        """)).isZero();
        assertThat(count("""
                        SELECT count(*) FROM qc_lot l JOIN test_definition t ON t.id = l.test_definition_id
                        WHERE l.department_id <> t.department_id
                           OR (l.control_type = 'NUMERIC') <> (t.result_type = 'NUMERIC')
                        """)).isZero();
        assertThat(count("""
                        SELECT count(*) FROM qc_run r JOIN test_definition t ON t.id = r.test_definition_id
                        WHERE r.department_id <> t.department_id
                        """)).isZero();
        // Readings were entered by the department's data-entry login.
        Map<UUID, String> enteredBy =
                jdbc
                        .sql("""
                        SELECT DISTINCT m.department_id, u.username
                        FROM qc_measurement m JOIN app_user u ON u.id = m.entered_by
                        """)
                        .query((rs, row) -> Map.entry(rs.getObject(1, UUID.class), rs.getString(2)))
                        .list()
                        .stream()
                        .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        assertThat(enteredBy)
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        SeededDepartments.HAEM_CHEM_ID, "haemchem.entry",
                        SeededDepartments.SEROLOGY_ID, "serology.entry"));
        // Haem/Chem holds the numeric lots, Serology the kit controls and (S3.13 U4a4b) the HIV ELISA's limit controls.
        String lotsOf = "SELECT count(*) FROM qc_lot WHERE control_type = :type AND department_id = :department";
        assertThat(jdbc.sql(lotsOf)
                        .param("type", "NUMERIC")
                        .param("department", SeededDepartments.HAEM_CHEM_ID)
                        .query(Long.class)
                        .single())
                .isEqualTo(20);
        assertThat(jdbc.sql(lotsOf)
                        .param("type", "CATEGORICAL")
                        .param("department", SeededDepartments.SEROLOGY_ID)
                        .query(Long.class)
                        .single())
                .isEqualTo(6);
        assertThat(jdbc.sql(lotsOf)
                        .param("type", "LIMIT")
                        .param("department", SeededDepartments.SEROLOGY_ID)
                        .query(Long.class)
                        .single())
                .isEqualTo(4);
    }

    // ---- idempotency, determinism, reset ----

    @Test
    void runningAgainWritesNothingAndLogsTheCountsAndTime(CapturedOutput output) {
        String before = checksum();

        SeedReport report = runner.run();

        ComponentReport qc = report.component("qc");
        assertThat(qc.written()).isFalse();
        assertThat(qc.deleted()).isNull();
        assertThat(qc.counts())
                .containsExactly(
                        Map.entry("lots", QC_LOTS),
                        Map.entry("runs", QC_RUNS),
                        Map.entry("measurements", QC_MEASUREMENTS));
        assertThat(checksum()).isEqualTo(before);
        assertThat(QC_COUNTS_TEXT).isEqualTo("30 lots, 1388 runs, 3392 measurements");
        assertThat(output.getOut())
                .containsPattern(
                        "Synthetic seed complete in \\d+ ms \\(anchor 2026-11-16, seed 20261116, cutoff 2026-11-17T04:00:00Z\\):"
                                + " facilities: already present \\(3 made-up facilities\\), nothing written; clinical:"
                                + " already present \\(\\d+ patients, \\d+ samples, \\d+ results\\), nothing written;"
                                // Stage 5, S5.3: the imports component seeds nothing and finds no synthetic load.
                                + " imports: wrote 0 loads; micro:"
                                // S3b.13 U4b: the Microbiology seed also counts its susceptibility results.
                                + " already present \\(\\d+ patients, \\d+ samples, \\d+ cultures, \\d+ isolates,"
                                + " [1-9]\\d* susceptibility results\\), nothing written; qc:"
                                + " already present \\(" + QC_COUNTS_TEXT + "\\), nothing written");
    }

    @Test
    void resetDeletesTheSyntheticRowsAndTheSameAnchorGivesIdenticalRowsAgain(CapturedOutput output) {
        String before = checksum();

        SeedReport report = seeder.run(ANCHOR_DATE, true);

        ComponentReport qc = report.component("qc");
        assertThat(qc.deleted())
                .containsExactly(
                        Map.entry("lots", QC_LOTS),
                        Map.entry("runs", QC_RUNS),
                        Map.entry("measurements", QC_MEASUREMENTS),
                        Map.entry("corrective actions", 0L),
                        Map.entry("alerts", 0L),
                        Map.entry("notifications", 0L));
        assertThat(qc.written()).isTrue();
        assertThat(qc.counts())
                .containsExactly(
                        Map.entry("lots", QC_LOTS),
                        Map.entry("runs", QC_RUNS),
                        Map.entry("measurements", QC_MEASUREMENTS));
        assertThat(checksum()).isEqualTo(before);
        assertThat(output.getOut())
                .containsPattern("Synthetic seed complete in \\d+ ms .*qc: deleted " + QC_COUNTS_TEXT
                        + ", 0 corrective actions, 0 alerts, 0 notifications, then wrote " + QC_COUNTS_TEXT);
        assertThat(report.elapsedMillis()).isNotNegative();
    }

    /**
     * Plan S2.3b (seed ordering) and S2.6b: a corrective action recorded on a synthetic run (a dependent Stage 2 row,
     * which the run's foreign key would otherwise protect) is deleted by a reset, and the same anchor then gives the
     * identical rows again.
     */
    @Test
    void resetDeletesTheCorrectiveActionsOfSyntheticRuns() {
        String before = checksum();
        Map<String, Object> run = jdbc.sql("""
                        SELECT id, department_id, test_definition_id FROM qc_run ORDER BY run_at, id LIMIT 1
                        """).query().singleRow();
        UUID user = jdbc.sql("SELECT id FROM app_user ORDER BY username LIMIT 1")
                .query(UUID.class)
                .single();
        jdbc.sql("""
                        INSERT INTO qc_corrective_action (id, department_id, test_definition_id, qc_run_id, action,
                                                          recorded_by, recorded_at)
                        VALUES (:id, :department, :test, :run, 'Re-ran the controls (test only).', :user, now())
                        """)
                .param("id", UUID.randomUUID())
                .param("department", run.get("department_id"))
                .param("test", run.get("test_definition_id"))
                .param("run", run.get("id"))
                .param("user", user)
                .update();

        SeedReport report = seeder.run(ANCHOR_DATE, true);

        assertThat(report.component("qc").deleted()).containsEntry("corrective actions", 1L);
        assertThat(count("SELECT count(*) FROM qc_corrective_action")).isZero();
        assertThat(checksum()).isEqualTo(before);
    }

    /**
     * Plan S3.3 (and S2.3b seed ordering): an alert on a synthetic run and its notification (dependent Stage 3 rows,
     * which the run's and the alert's foreign keys would otherwise protect) are deleted by a reset, and the same anchor
     * then gives the identical rows again.
     */
    @Test
    void resetDeletesTheAlertsAndNotificationsOfSyntheticRuns() {
        String before = checksum();
        Map<String, Object> run = jdbc.sql("SELECT id, department_id FROM qc_run ORDER BY run_at, id LIMIT 1")
                .query()
                .singleRow();
        UUID user = jdbc.sql("SELECT id FROM app_user ORDER BY username LIMIT 1")
                .query(UUID.class)
                .single();
        UUID alert = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO alert_event (id, department_id, subject_type, qc_run_id, rule_code, raised_at)
                        VALUES (:id, :department, 'QC_RUN', :run, '1-3s', now())
                        """)
                .param("id", alert)
                .param("department", run.get("department_id"))
                .param("run", run.get("id"))
                .update();
        jdbc.sql("""
                        INSERT INTO notification (id, alert_event_id, recipient_user_id, department_id, created_at)
                        VALUES (:id, :alert, :user, :department, now())
                        """)
                .param("id", UUID.randomUUID())
                .param("alert", alert)
                .param("user", user)
                .param("department", run.get("department_id"))
                .update();

        SeedReport report = seeder.run(ANCHOR_DATE, true);

        assertThat(report.component("qc").deleted()).containsEntry("alerts", 1L).containsEntry("notifications", 1L);
        assertThat(count("SELECT count(*) FROM alert_event")).isZero();
        assertThat(count("SELECT count(*) FROM notification")).isZero();
        assertThat(checksum()).isEqualTo(before);
    }

    /**
     * Plan S3b.11 (acceptance row 15): a CRE alert (subject RESULT) on a synthetic Microbiology culture and its
     * notification are deleted by a reset, before the culture they point at, and the same anchor then gives the
     * identical rows again.
     */
    @Test
    void resetDeletesTheResultAlertsAndNotificationsOfSyntheticCultures() {
        String before = checksum();
        Map<String, Object> culture =
                jdbc.sql("""
                        SELECT r.id, r.department_id FROM result r
                          JOIN test_definition t ON t.id = r.test_definition_id
                         WHERE r.department_id = :micro AND t.code = 'culture' AND r.is_synthetic
                         ORDER BY r.id LIMIT 1
                        """).param("micro", SeededDepartments.MICRO_ID).query().singleRow();
        UUID user = jdbc.sql("SELECT id FROM app_user ORDER BY username LIMIT 1")
                .query(UUID.class)
                .single();
        UUID alert = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO alert_event (id, department_id, subject_type, result_id, rule_code, raised_at)
                        VALUES (:id, :department, 'RESULT', :result, 'CRE', now())
                        """)
                .param("id", alert)
                .param("department", culture.get("department_id"))
                .param("result", culture.get("id"))
                .update();
        jdbc.sql("""
                        INSERT INTO notification (id, alert_event_id, recipient_user_id, department_id, created_at)
                        VALUES (:id, :alert, :user, :department, now())
                        """)
                .param("id", UUID.randomUUID())
                .param("alert", alert)
                .param("user", user)
                .param("department", culture.get("department_id"))
                .update();

        SeedReport report = seeder.run(ANCHOR_DATE, true);

        assertThat(report.component("qc").deleted()).containsEntry("alerts", 1L).containsEntry("notifications", 1L);
        assertThat(count("SELECT count(*) FROM alert_event")).isZero();
        assertThat(count("SELECT count(*) FROM notification")).isZero();
        assertThat(checksum()).isEqualTo(before);
    }

    // ---- the completion event that triggers the rollup rebuild (S2.4a) ----

    @Test
    void aRunThatWritesNothingPublishesNoBulkLoadEvent() {
        BULK_LOADS.events.clear();

        runner.run();

        assertThat(BULK_LOADS.events).isEmpty();
    }

    @Test
    void aResetPublishesOneBulkLoadEventNamingTheSeed() {
        BULK_LOADS.events.clear();

        seeder.run(ANCHOR_DATE, true);

        assertThat(BULK_LOADS.events).containsExactly(new BulkDataLoaded("seed"));
    }

    @Test
    void anotherAnchorGivesTheSameCountsOnOtherDays() {
        String original = checksum();
        try {
            // A run after that anchor day (a fixed "now"; S2.14 refuses an anchor after today).
            seeder.run(
                    ANCHOR_DATE.plusDays(15),
                    SeedContext.of(ANCHOR_DATE.plusDays(15)).end(),
                    true);

            assertThat(checksum()).isNotEqualTo(original);
            // The later window (Friday 2026-06-05 to Tuesday 2026-12-01) holds 128 working days too.
            assertThat(count("""
                            SELECT count(*)
                              FROM generate_series(DATE '2026-06-05', DATE '2026-12-01', INTERVAL '1 day') d
                             WHERE extract(isodow FROM d) < 6
                            """)).isEqualTo(ELISA_RUNS);
            assertThat(count("SELECT count(*) FROM qc_measurement")).isEqualTo(QC_MEASUREMENTS);
            assertThat(jdbc.sql("SELECT max((run_at AT TIME ZONE 'America/Guyana')::date) FROM qc_run")
                            .query(LocalDate.class)
                            .single())
                    .isEqualTo(ANCHOR_DATE.plusDays(15));
        } finally {
            seeder.run(ANCHOR_DATE, true);
        }
        assertThat(checksum()).isEqualTo(original);
    }

    // ---- refusal ----

    @Test
    void refusesToSeedOrResetWhileANonSyntheticRowExists() {
        String before = checksum();
        UUID patient = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO patient (id, patient_code, sex, age_band, region, is_synthetic, created_at)
                        VALUES (:id, 'P-ZZZZ22', 'U', '25-34', 4, false, now())
                        """).param("id", patient).update();
        try {
            assertThatThrownBy(() -> seeder.run(ANCHOR_DATE, true))
                    .isInstanceOf(SeedRefusedException.class)
                    .hasMessage("The database holds rows that are not synthetic, so the synthetic seed refuses to"
                            + " write or delete anything.");
            assertThatThrownBy(runner::run).isInstanceOf(SeedRefusedException.class);
            assertThat(checksum()).isEqualTo(before);
        } finally {
            jdbc.sql("DELETE FROM patient WHERE id = :id").param("id", patient).update();
        }
    }

    // ---- SeedJdbc fails closed ----

    @Test
    void seedSqlRunsOnlyInTheSeedScopeAndTransaction() {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        String message = "Seed SQL runs only in the seed's system scope and transaction.";

        assertThatThrownBy(() -> seedJdbc.count(SeedTable.QC_LOT))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(message);
        assertThatThrownBy(() -> AccessContextHolder.runInSystemScope(
                        "other-task", () -> transaction.executeWithoutResult(s -> seedJdbc.count(SeedTable.QC_LOT))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(message);
        assertThatThrownBy(() -> AccessContextHolder.runInSystemScope(
                        SeedJdbc.SCOPE_REASON, () -> seedJdbc.deleteSynthetic(SeedTable.QC_MEASUREMENT)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(message);
        Long lots = AccessContextHolder.callInSystemScope(
                SeedJdbc.SCOPE_REASON, () -> transaction.execute(s -> seedJdbc.count(SeedTable.QC_LOT)));
        assertThat(lots).isEqualTo(QC_LOTS);
        assertThat(count("SELECT count(*) FROM qc_measurement")).isEqualTo(QC_MEASUREMENTS);
    }

    /**
     * S2.6b review, round 2: the login-id lookup (read-only, no department data) also runs in another system scope with
     * a transaction, as in the QC backfill unit, but never without a scope, in a user or department task scope, or
     * outside a transaction.
     */
    @Test
    void theLoginLookupRunsInAnySystemScopeWithATransactionOnly() {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        String message = "This seed lookup runs only in a system scope and transaction.";
        List<String> heads = List.of("haemchem.head");

        assertThatThrownBy(() -> seedJdbc.userIds(heads))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(message);
        assertThatThrownBy(() -> AccessContextHolder.runInSystemScope("qc-backfill", () -> seedJdbc.userIds(heads)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(message);
        assertThatThrownBy(() -> AccessContextHolder.runInDepartmentTask(
                        SeededDepartments.HAEM_CHEM_ID,
                        "other-task",
                        java.util.Set.of(gy.gov.moh.nphrl.labplatform.identity.Permission.QC_READ),
                        () -> transaction.executeWithoutResult(s -> seedJdbc.userIds(heads))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(message);
        Map<String, UUID> found = AccessContextHolder.callInSystemScope(
                "qc-backfill", () -> transaction.execute(s -> seedJdbc.userIds(heads)));
        assertThat(found).containsOnlyKeys("haemchem.head");
    }

    // ---- the refusal check covers every demo-data table ----

    @Test
    void theSeedTablesAreExactlyTheTablesWithAnIsSyntheticColumn() {
        List<String> tables = jdbc.sql("""
                        SELECT table_name FROM information_schema.columns
                        WHERE table_schema = current_schema() AND column_name = 'is_synthetic'
                        """).query(String.class).list();

        assertThat(tables)
                .containsExactlyInAnyOrderElementsOf(Arrays.stream(SeedTable.values())
                        .map(SeedTable::tableName)
                        .toList());
        // Every one of them is in the refusal check except facility (D66): its real rows are rightly non-synthetic.
        assertThat(Arrays.stream(SeedTable.values()).filter(table -> !table.refusalChecked()))
                .containsExactly(SeedTable.FACILITY);
    }

    /** D66: the real facilities are non-synthetic, and a seed with them present is not refused. */
    @Test
    void realFacilitiesDoNotMakeTheSeedRefuse() {
        assertThat(count("SELECT count(*) FROM facility WHERE NOT is_synthetic"))
                .isEqualTo(10);
        assertThat(jdbc.sql("SELECT code FROM facility WHERE is_synthetic ORDER BY code")
                        .query(String.class)
                        .list())
                .containsExactly("DEMO-A", "DEMO-B", "DEMO-C");
        long nonSynthetic = AccessContextHolder.callInSystemScope(
                SeedJdbc.SCOPE_REASON,
                () -> new TransactionTemplate(transactionManager).execute(status -> seedJdbc.nonSyntheticRows()));
        assertThat(nonSynthetic).isZero();
    }

    // ---- atomicity ----

    @Test
    void aFailureAfterTheQcInsertsLeavesNoQcRowsOnAnEmptyDatabase() {
        String original = checksum();
        deleteQcRows();
        HOOK.onSeed = () -> {
            throw new IllegalStateException("injected failure after the QC inserts");
        };
        try {
            assertThatThrownBy(() -> seeder.run(ANCHOR_DATE, false))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("injected failure after the QC inserts");

            assertThat(count("SELECT count(*) FROM qc_lot")).isZero();
            assertThat(count("SELECT count(*) FROM qc_run")).isZero();
            assertThat(count("SELECT count(*) FROM qc_measurement")).isZero();
        } finally {
            HOOK.onSeed = () -> {};
            seeder.run(ANCHOR_DATE, false);
        }
        assertThat(checksum()).isEqualTo(original);
    }

    @Test
    void aFailedResetKeepsTheExistingRows() {
        String original = checksum();
        HOOK.onSeed = () -> {
            throw new IllegalStateException("injected failure after the QC inserts");
        };

        assertThatThrownBy(() -> seeder.run(ANCHOR_DATE, true)).isInstanceOf(IllegalStateException.class);

        assertThat(checksum()).isEqualTo(original);
    }

    // ---- concurrency ----

    @Test
    void twoConcurrentRunsWriteOnceAndTheSecondFindsTheDataPresent() throws Exception {
        String original = checksum();
        deleteQcRows();
        CountDownLatch firstInside = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        HOOK.onSeed = () -> {
            // Only the first run pauses, inside its transaction, after writing its QC rows.
            HOOK.onSeed = () -> {};
            firstInside.countDown();
            await(releaseFirst);
        };
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Future<SeedReport> first = threads.submit(() -> seeder.run(ANCHOR_DATE, false));
            assertThat(firstInside.await(60, TimeUnit.SECONDS)).isTrue();
            Future<SeedReport> second = threads.submit(() -> seeder.run(ANCHOR_DATE, false));

            // The second run waits on the seed lock while the first holds it.
            assertThatThrownBy(() -> second.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);
            releaseFirst.countDown();

            ComponentReport firstQc = first.get(60, TimeUnit.SECONDS).component("qc");
            ComponentReport secondQc = second.get(60, TimeUnit.SECONDS).component("qc");
            assertThat(firstQc.written()).isTrue();
            assertThat(secondQc.written()).isFalse();
            assertThat(secondQc.counts()).containsEntry("measurements", QC_MEASUREMENTS);
            assertThat(count("SELECT count(*) FROM qc_measurement")).isEqualTo(QC_MEASUREMENTS);
            assertThat(checksum()).isEqualTo(original);
        } finally {
            releaseFirst.countDown();
            threads.shutdownNow();
        }
    }

    @Test
    void theSeedWaitsForThePerTestQcLock() throws Exception {
        String original = checksum();
        UUID glucose = jdbc.sql("SELECT id FROM test_definition WHERE department_id = :department AND code = 'glucose'")
                .param("department", SeededDepartments.HAEM_CHEM_ID)
                .query(UUID.class)
                .single();
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            // Another QC writer holds glucose's lock (the S2.3a key) in an open transaction.
            Future<?> holder = threads.submit(() -> AccessContextHolder.runInSystemScope(
                    "lock-test",
                    () -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                        jdbc.sql("""
                                        SELECT pg_advisory_xact_lock(hashtextextended(
                                            'qc:' || CAST(:department AS text) || ':' || CAST(:test AS text), 0))
                                        """)
                                .param("department", SeededDepartments.HAEM_CHEM_ID)
                                .param("test", glucose)
                                .query(rs -> {});
                        held.countDown();
                        await(release);
                    })));
            assertThat(held.await(60, TimeUnit.SECONDS)).isTrue();

            Future<SeedReport> reset = threads.submit(() -> seeder.run(ANCHOR_DATE, true));
            assertThatThrownBy(() -> reset.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);

            release.countDown();
            holder.get(60, TimeUnit.SECONDS);
            assertThat(reset.get(60, TimeUnit.SECONDS).component("qc").written())
                    .isTrue();
            assertThat(checksum()).isEqualTo(original);
        } finally {
            release.countDown();
            threads.shutdownNow();
        }
    }

    // ---- helpers ----

    /** Empties the QC tables directly (test-only SQL), so a run starts from an unseeded database. */
    private void deleteQcRows() {
        jdbc.sql("DELETE FROM qc_measurement").update();
        jdbc.sql("DELETE FROM qc_run").update();
        jdbc.sql("DELETE FROM qc_lot").update();
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(60, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch not released in time");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    private String checksum() {
        return jdbc.sql(CHECKSUM_SQL).query(String.class).single();
    }

    private static int dayNumber(LocalDate date) {
        return (int) ChronoUnit.DAYS.between(FIRST_DAY, date);
    }

    private static int dayNumber(OffsetDateTime time) {
        return dayNumber(time.atZoneSameInstant(SeedContext.ZONE).toLocalDate());
    }

    /** {@code "<test> L<level> day <d>"} → (value - target mean) / target SD, computed in PostgreSQL. */
    private Map<String, BigDecimal> storedZScores() {
        return jdbc
                .sql("""
                        SELECT t.code, l.level, (m.measured_at AT TIME ZONE 'America/Guyana')::date AS day,
                               (m.value_numeric - l.target_mean) / l.target_sd AS z
                        FROM qc_measurement m
                        JOIN qc_lot l ON l.id = m.qc_lot_id
                        JOIN test_definition t ON t.id = m.test_definition_id
                        WHERE m.control_type = 'NUMERIC'
                        """)
                .query((rs, row) -> Map.entry(
                        rs.getString("code") + " L" + rs.getInt("level") + " day "
                                + dayNumber(rs.getObject("day", LocalDate.class)),
                        rs.getBigDecimal("z")))
                .list()
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private List<Lot> storedLots() {
        return jdbc.sql("""
                        SELECT l.*, t.code FROM qc_lot l JOIN test_definition t ON t.id = l.test_definition_id
                        ORDER BY l.id
                        """)
                .query((rs, row) -> new Lot(
                        rs.getObject("id", UUID.class),
                        rs.getObject("department_id", UUID.class),
                        rs.getObject("test_definition_id", UUID.class),
                        rs.getString("code"),
                        rs.getString("control_type"),
                        rs.getObject("level", Integer.class),
                        rs.getString("control_name"),
                        rs.getString("lot_no"),
                        rs.getBigDecimal("target_mean"),
                        rs.getBigDecimal("target_sd"),
                        rs.getString("expected_value"),
                        rs.getString("limit_side"),
                        rs.getBigDecimal("limit_value"),
                        instant(rs.getObject("valid_from", OffsetDateTime.class)),
                        instant(rs.getObject("valid_to", OffsetDateTime.class))))
                .list();
    }

    private List<Run> storedRuns() {
        return jdbc.sql("SELECT * FROM qc_run ORDER BY id")
                .query((rs, row) -> {
                    OffsetDateTime runAt = rs.getObject("run_at", OffsetDateTime.class);
                    return new Run(
                            rs.getObject("id", UUID.class),
                            rs.getObject("department_id", UUID.class),
                            rs.getObject("test_definition_id", UUID.class),
                            runAt.toInstant(),
                            dayNumber(runAt));
                })
                .list();
    }

    private List<Measurement> storedMeasurements() {
        return jdbc.sql("SELECT * FROM qc_measurement ORDER BY id")
                .query((rs, row) -> {
                    OffsetDateTime measuredAt = rs.getObject("measured_at", OffsetDateTime.class);
                    return new Measurement(
                            rs.getObject("id", UUID.class),
                            rs.getObject("department_id", UUID.class),
                            rs.getObject("test_definition_id", UUID.class),
                            rs.getString("control_type"),
                            rs.getObject("qc_run_id", UUID.class),
                            rs.getObject("qc_lot_id", UUID.class),
                            rs.getBigDecimal("value_numeric"),
                            rs.getString("value_text"),
                            measuredAt.toInstant(),
                            dayNumber(measuredAt));
                })
                .list();
    }

    private static Instant instant(OffsetDateTime time) {
        return time == null ? null : time.toInstant();
    }
}
