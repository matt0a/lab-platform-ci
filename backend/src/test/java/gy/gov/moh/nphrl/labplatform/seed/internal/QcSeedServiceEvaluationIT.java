package gy.gov.moh.nphrl.labplatform.seed.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.qc.QcReadiness;
import gy.gov.moh.nphrl.labplatform.qc.internal.LimitSide;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcEvaluationOutcome;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcEvaluationService;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcRunStatus;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcViolation;
import gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcEvaluator;
import gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcLotTargets;
import gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcReading;
import gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcStreamEvaluation;
import gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.ReadingEvaluation;
import gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.RunEvaluation;
import gy.gov.moh.nphrl.labplatform.seed.internal.QcSeedData.Lot;
import gy.gov.moh.nphrl.labplatform.seed.internal.QcSeedData.Measurement;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The S1.10 seed evaluated through the QC evaluation service on a seeded PostgreSQL 17 database (plan S2.3a): every
 * test's complete history is evaluated once, in a department task scope of the test's own department. The stored
 * evaluation must equal the S2.2 engine's evaluation of the generated data, the planted findings must come out
 * exactly ({@link QcSeedEvaluationTest} has the same list for the pure engine), rejected runs must have an open
 * review, and evaluating again must write nothing. The complete golden file is S2.3b.
 */
@SpringBootTest(
        properties = {
            "labplatform.security.jwt-secret=fake-test-only-qc-seed-jwt-secret-00000000000000000000",
            "labplatform.seed.user-password=fake-test-only-qc-seed-password",
            "labplatform.seed.enabled=true",
            "labplatform.seed.anchor=" + QcSeedServiceEvaluationIT.ANCHOR,
            "labplatform.jobs.worker.enabled=false"
        })
@ActiveProfiles("ci")
@Import(TestcontainersConfiguration.class)
class QcSeedServiceEvaluationIT {

    static final String ANCHOR = "2026-11-16";

    private static final LocalDate ANCHOR_DATE = LocalDate.parse(ANCHOR);

    /** Set once the seeded database has been evaluated; the tests of this class share that one evaluation. */
    private static boolean evaluated;

    @Autowired
    private QcEvaluationService service;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private QcConfigDirectory qcConfig;

    @Autowired
    private PlatformTransactionManager transactionManager;

    /**
     * Plan S2.6b: the seed closes these planted runs with a corrective action once the backfill has run; S3.13 U4a4b
     * adds the HIV ELISA's antigen positive control failure (its day counted from the test's first run, day 0 here).
     */
    private static final List<String> SEEDED_CLOSURES =
            List.of("creatinine day 120", "haemoglobin day 61", "hiv_elisa day 103");

    @Autowired
    private QcReadiness readiness;

    @BeforeEach
    void evaluateTheSeedOnce() {
        if (!evaluated) {
            // The startup backfill and the seed's corrective actions first, so the reviews below are settled.
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(180);
            while (!readiness.isReady()) {
                assertThat(System.nanoTime()).as("QC ready in time").isLessThan(deadline);
                try {
                    Thread.sleep(50);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("interrupted while waiting");
                }
            }
            evaluateEveryTest();
            evaluated = true;
        }
    }

    @Test
    void everyStoredEvaluationEqualsTheEngineOnTheGeneratedData() {
        QcSeedData generated = AccessContextHolder.callInSystemScope(
                "seed-test",
                () -> new TransactionTemplate(transactionManager)
                        .execute(status ->
                                new QcSeedGenerator().generate(qcConfig.findAll(), SeedContext.of(ANCHOR_DATE))));
        Map<UUID, Lot> lots = generated.lots().stream().collect(Collectors.toMap(Lot::id, Function.identity()));
        Map<UUID, List<QcReading>> byTest = new LinkedHashMap<>();
        for (Measurement measurement : generated.measurements()) {
            byTest.computeIfAbsent(measurement.testDefinitionId(), test -> new ArrayList<>())
                    .add(reading(measurement, lots.get(measurement.lotId())));
        }
        Map<UUID, StoredReading> storedReadings = storedReadings();
        Set<UUID> seededClosures = Set.copyOf(jdbc.sql("SELECT qc_run_id FROM qc_corrective_action")
                .query(UUID.class)
                .list());
        assertThat(seededClosures).hasSize(SEEDED_CLOSURES.size());
        Map<UUID, String> storedRuns = jdbc
                .sql("SELECT id, status, review_state FROM qc_run")
                .query((rs, row) -> Map.entry(
                        rs.getObject("id", UUID.class), rs.getString("status") + "/" + rs.getString("review_state")))
                .list()
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));

        assertThat(storedReadings).hasSize(generated.measurements().size());
        assertThat(storedRuns).hasSize(generated.runs().size());
        for (List<QcReading> readings : byTest.values()) {
            QcStreamEvaluation expected = QcEvaluator.evaluateStream(readings);
            for (ReadingEvaluation reading : expected.readings()) {
                StoredReading stored = storedReadings.get(reading.readingId());
                assertThat(stored.evaluated()).isTrue();
                assertThat(stored.violations()).isEqualTo(reading.violations());
                if (reading.zScore() == null) {
                    assertThat(stored.zScore()).isNull();
                } else {
                    assertThat(stored.zScore()).isEqualByComparingTo(reading.zScore());
                }
            }
            for (RunEvaluation run : expected.runs()) {
                String review = run.status() != QcRunStatus.REJECTED
                        ? "NONE"
                        : seededClosures.contains(run.runId()) ? "CLOSED" : "OPEN";
                assertThat(storedRuns.get(run.runId())).isEqualTo(run.status() + "/" + review);
            }
        }
    }

    @Test
    void thePlantedFindingsComeOutExactly() {
        List<String> expected = new ArrayList<>();
        expected.add("creatinine L1 day 120 1-3s");
        expected.add("haemoglobin L1 day 61 2-2s");
        expected.addAll(ReferenceRejectRules.range("glucose L2", 153, 165, "4-1s"));
        expected.addAll(ReferenceRejectRules.range("glucose L2", 159, 165, "10x"));
        expected.add("dengue_igm Positive control day 140 KIT_CONTROL_MISMATCH");
        expected.add("hiv_elisa L4 day 103 KIT_LIMIT");
        expected.add("hiv_elisa L1 day 137 KIT_LIMIT");
        expected.add("hiv_elisa L2 day 137 KIT_LIMIT");

        List<String> findings = jdbc.sql("""
                        SELECT t.code || ' ' || coalesce('L' || l.level, l.control_name) || ' day '
                               || ((m.measured_at AT TIME ZONE 'America/Guyana')::date - CAST(:firstDay AS date))
                               || ' ' || rule
                        FROM qc_measurement m
                        JOIN qc_lot l ON l.id = m.qc_lot_id
                        JOIN test_definition t ON t.id = m.test_definition_id
                        CROSS JOIN LATERAL unnest(m.violations) AS rule
                        WHERE rule <> '1-2s'
                        """)
                .param("firstDay", ANCHOR_DATE.minusDays(179).toString())
                .query(String.class)
                .list();

        assertThat(findings).containsExactlyInAnyOrderElementsOf(expected);
    }

    @Test
    void onlyThePlantedRunsAreRejectedAndEachHasAnOpenReviewUnlessTheSeedClosedIt() {
        List<String> expected = new ArrayList<>(List.of(
                "creatinine day 120",
                "haemoglobin day 61",
                "dengue_igm day 140",
                "hiv_elisa day 103",
                "hiv_elisa day 137"));
        for (int day = 153; day <= 165; day++) {
            expected.add("glucose day " + day);
        }
        List<String> stillOpen = new ArrayList<>(expected);
        stillOpen.removeAll(SEEDED_CLOSURES);

        List<String> openReviews = runsWhere("r.review_state = 'OPEN'");

        assertThat(runsWhere("r.status = 'REJECTED'")).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(openReviews).containsExactlyInAnyOrderElementsOf(stillOpen);
        assertThat(runsWhere("r.review_state = 'CLOSED'")).containsExactlyInAnyOrderElementsOf(SEEDED_CLOSURES);
    }

    @Test
    void evaluatingTheSeedAgainWritesNothing() {
        String before = checksum();

        List<QcEvaluationOutcome> outcomes = evaluateEveryTest();

        assertThat(outcomes).isNotEmpty().allSatisfy(outcome -> {
            assertThat(outcome.readingsEvaluated()).isPositive();
            assertThat(outcome.changedReadingIds()).isEmpty();
            assertThat(outcome.runChanges()).isEmpty();
        });
        assertThat(checksum()).isEqualTo(before);
    }

    // ---- helpers ----

    /** Evaluates each test of the seed in a department task scope of its department. */
    private List<QcEvaluationOutcome> evaluateEveryTest() {
        List<Map.Entry<UUID, UUID>> tests = jdbc.sql("SELECT DISTINCT department_id, test_definition_id FROM qc_lot")
                .query((rs, row) -> Map.entry(
                        rs.getObject("department_id", UUID.class), rs.getObject("test_definition_id", UUID.class)))
                .list();
        List<QcEvaluationOutcome> outcomes = new ArrayList<>();
        for (Map.Entry<UUID, UUID> test : tests) {
            outcomes.add(AccessContextHolder.callInDepartmentTask(
                    test.getKey(),
                    "qc-seed-test",
                    Set.of(Permission.QC_ENTER),
                    () -> service.reevaluate(test.getKey(), test.getValue())));
        }
        return outcomes;
    }

    /** One branch per control type (S3.13 U4a4b); any other type throws. */
    private static QcReading reading(Measurement measurement, Lot lot) {
        return switch (lot.controlType()) {
            case QcSeedData.NUMERIC -> {
                QcLotTargets targets = QcLotTargets.numeric(lot.id(), lot.level(), lot.targetMean(), lot.targetSd());
                yield QcReading.numeric(
                        measurement.id(),
                        measurement.runId(),
                        targets,
                        measurement.measuredAt(),
                        measurement.valueNumeric());
            }
            case QcSeedData.CATEGORICAL -> {
                QcLotTargets targets = QcLotTargets.categorical(lot.id(), lot.expectedValue());
                yield QcReading.categorical(
                        measurement.id(),
                        measurement.runId(),
                        targets,
                        measurement.measuredAt(),
                        measurement.valueText());
            }
            case QcSeedData.LIMIT -> {
                QcLotTargets targets =
                        QcLotTargets.limit(lot.id(), lot.level(), LimitSide.valueOf(lot.limitSide()), lot.limitValue());
                yield QcReading.limit(
                        measurement.id(),
                        measurement.runId(),
                        targets,
                        measurement.measuredAt(),
                        measurement.valueNumeric());
            }
            default -> throw new IllegalArgumentException("unknown control type " + lot.controlType());
        };
    }

    private Map<UUID, StoredReading> storedReadings() {
        return jdbc
                .sql("""
                        SELECT id, z_score, array_to_string(violations, ',') AS violations,
                               evaluated_at IS NOT NULL AS evaluated
                        FROM qc_measurement
                        """)
                .query((rs, row) -> Map.entry(
                        rs.getObject("id", UUID.class),
                        new StoredReading(
                                rs.getBigDecimal("z_score"),
                                violations(rs.getString("violations")),
                                rs.getBoolean("evaluated"))))
                .list()
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private static Set<QcViolation> violations(String joined) {
        return joined.isEmpty()
                ? Set.of()
                : Arrays.stream(joined.split(",")).map(QcViolation::fromCode).collect(Collectors.toSet());
    }

    /** Runs matching a fixed condition of this class, as {@code "glucose day 153"}. */
    private List<String> runsWhere(String condition) {
        return jdbc.sql("""
                        SELECT t.code || ' day '
                               || ((r.run_at AT TIME ZONE 'America/Guyana')::date - CAST(:firstDay AS date))
                        FROM qc_run r
                        JOIN test_definition t ON t.id = r.test_definition_id
                        WHERE
                        """ + condition)
                .param("firstDay", ANCHOR_DATE.minusDays(179).toString())
                .query(String.class)
                .list();
    }

    /** Evaluations, statuses, reviews and versions of every run and reading; equal means nothing was written. */
    private String checksum() {
        return jdbc.sql("""
                        SELECT md5(
                            (SELECT string_agg(concat_ws('|', id, status, review_state, review_changed_at, version),
                                               ';' ORDER BY id) FROM qc_run)
                            || (SELECT string_agg(concat_ws('|', id, z_score, violations, evaluated_at, version),
                                                  ';' ORDER BY id) FROM qc_measurement))
                        """).query(String.class).single();
    }

    private record StoredReading(BigDecimal zScore, Set<QcViolation> violations, boolean evaluated) {}
}
