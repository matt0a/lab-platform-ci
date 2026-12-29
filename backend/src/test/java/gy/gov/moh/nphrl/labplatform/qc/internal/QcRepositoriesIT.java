package gy.gov.moh.nphrl.labplatform.qc.internal;

import static gy.gov.moh.nphrl.labplatform.ConstraintAssertions.assertViolates;
import static gy.gov.moh.nphrl.labplatform.SqlFixtures.utc;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.WithSystemScope;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Repository slice tests for the qc module on PostgreSQL 17 (V5, V31): save/reload of lots, runs and measurements
 * (including the {@code text[]} violations), the numeric/categorical/limit split enforced by conditional CHECKs, and the
 * composite keys that stop a reading from mixing runs and lots of different tests, departments or control types.
 * Readings are stored raw and evaluated later (z-score, violations, evaluated_at) under optimistic locking, without
 * the raw reading ever being written again. Each test rolls back.
 */
@WithSystemScope
@DataJpaTest
@Import(TestcontainersConfiguration.class)
class QcRepositoriesIT {

    private static final UUID HAEM_CHEM = SeededDepartments.HAEM_CHEM_ID;
    private static final UUID SEROLOGY = SeededDepartments.SEROLOGY_ID;
    private static final Instant LOT_START = Instant.parse("2026-08-01T00:00:00Z");
    private static final Instant RUN_AT = Instant.parse("2026-11-16T12:00:00Z");
    private static final Instant EVALUATED_AT = Instant.parse("2026-11-17T06:00:00Z");

    @Autowired
    private QcLotRepository lots;

    @Autowired
    private QcRunRepository runs;

    @Autowired
    private QcMeasurementRepository measurements;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcClient jdbc;

    private UUID enteredBy;
    private UUID glucose;
    private UUID creatinine;
    private UUID ns1;
    private UUID elisa;

    @BeforeEach
    void fixtures() {
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        enteredBy = fixtures.user("haemchem.head");
        glucose = fixtures.numericTest(HAEM_CHEM, "glucose", "mmol/L");
        creatinine = fixtures.numericTest(HAEM_CHEM, "creatinine", "umol/L");
        ns1 = fixtures.qualitativeTest(SEROLOGY, "dengue_ns1");
        elisa = fixtures.qualitativeTest(SEROLOGY, "elisa_limit");
    }

    // ---- save and reload ----

    @Test
    void numericLotRunAndMeasurementAreSavedAndReloaded() {
        QcLot lot = lots.saveAndFlush(glucoseLevel2());
        QcRun run = runs.saveAndFlush(new QcRun(HAEM_CHEM, glucose, RUN_AT));
        QcMeasurement measurement =
                QcMeasurement.numeric(run, lot, new BigDecimal("16.36"), enteredBy, RUN_AT.plusSeconds(300));
        measurement.recordEvaluation(
                new BigDecimal("3.40"), Set.of(QcViolation.RULE_1_3S, QcViolation.RULE_1_2S), EVALUATED_AT);
        QcMeasurement saved = measurements.saveAndFlush(measurement);
        entityManager.clear();

        QcLot reloadedLot = lots.findById(lot.getId()).orElseThrow();
        assertThat(reloadedLot.getId().version()).isEqualTo(7);
        assertThat(reloadedLot.getControlType()).isEqualTo(ControlType.NUMERIC);
        assertThat(reloadedLot.getLevel()).isEqualTo(2);
        assertThat(reloadedLot.getControlName()).isNull();
        assertThat(reloadedLot.getLotNo()).isEqualTo("GLU-L2-2611");
        assertThat(reloadedLot.getTargetMean()).isEqualByComparingTo("15.0");
        assertThat(reloadedLot.getTargetSd()).isEqualByComparingTo("0.4");
        assertThat(reloadedLot.getExpectedValue()).isNull();
        assertThat(reloadedLot.getValidFrom()).isEqualTo(LOT_START);
        assertThat(reloadedLot.getValidTo()).isNull();
        assertThat(reloadedLot.isSynthetic()).isTrue();

        QcRun reloadedRun = runs.findById(run.getId()).orElseThrow();
        assertThat(reloadedRun.getDepartmentId()).isEqualTo(HAEM_CHEM);
        assertThat(reloadedRun.getTestDefinitionId()).isEqualTo(glucose);
        assertThat(reloadedRun.getRunAt()).isEqualTo(RUN_AT);
        assertThat(reloadedRun.getStatus()).isEqualTo(QcRunStatus.ACCEPTED);
        assertThat(reloadedRun.isSynthetic()).isTrue();

        QcMeasurement reloaded = measurements.findById(saved.getId()).orElseThrow();
        assertThat(reloaded.getId().version()).isEqualTo(7);
        assertThat(reloaded.getDepartmentId()).isEqualTo(HAEM_CHEM);
        assertThat(reloaded.getTestDefinitionId()).isEqualTo(glucose);
        assertThat(reloaded.getControlType()).isEqualTo(ControlType.NUMERIC);
        assertThat(reloaded.getQcRunId()).isEqualTo(run.getId());
        assertThat(reloaded.getQcLotId()).isEqualTo(lot.getId());
        assertThat(reloaded.getValueNumeric()).isEqualByComparingTo("16.36");
        assertThat(reloaded.getValueText()).isNull();
        assertThat(reloaded.getZScore()).isEqualByComparingTo("3.4");
        assertThat(reloaded.getViolations()).containsExactlyInAnyOrder(QcViolation.RULE_1_2S, QcViolation.RULE_1_3S);
        assertThat(reloaded.getEnteredBy()).isEqualTo(enteredBy);
        assertThat(reloaded.getMeasuredAt()).isEqualTo(RUN_AT.plusSeconds(300));
        assertThat(reloaded.getEvaluatedAt()).isEqualTo(EVALUATED_AT);
        assertThat(reloaded.isEvaluated()).isTrue();
        assertThat(reloaded.getVersion()).isZero();
        assertThat(reloaded.isSynthetic()).isTrue();

        // Stored as the rule codes in a real text[].
        List<String> stored = jdbc.sql("SELECT unnest(violations) FROM qc_measurement WHERE id = :id")
                .param("id", saved.getId())
                .query(String.class)
                .list();
        assertThat(stored).containsExactly("1-2s", "1-3s");
    }

    @Test
    void categoricalLotAndKitControlMismatchAreSavedAndReloaded() {
        QcLot lot = lots.saveAndFlush(ns1PositiveControl());
        QcRun run = runs.saveAndFlush(new QcRun(SEROLOGY, ns1, RUN_AT));
        QcMeasurement measurement = QcMeasurement.categorical(run, lot, "NEG", enteredBy, RUN_AT);
        measurement.recordEvaluation(null, Set.of(QcViolation.KIT_CONTROL_MISMATCH), EVALUATED_AT);
        QcMeasurement saved = measurements.saveAndFlush(measurement);
        entityManager.clear();

        QcLot reloadedLot = lots.findById(lot.getId()).orElseThrow();
        assertThat(reloadedLot.getControlType()).isEqualTo(ControlType.CATEGORICAL);
        assertThat(reloadedLot.getControlName()).isEqualTo("Positive control");
        assertThat(reloadedLot.getExpectedValue()).isEqualTo("POS");
        assertThat(reloadedLot.getLevel()).isNull();
        assertThat(reloadedLot.getTargetMean()).isNull();
        assertThat(reloadedLot.getTargetSd()).isNull();

        QcMeasurement reloaded = measurements.findById(saved.getId()).orElseThrow();
        assertThat(reloaded.getControlType()).isEqualTo(ControlType.CATEGORICAL);
        assertThat(reloaded.getValueText()).isEqualTo("NEG");
        assertThat(reloaded.getValueNumeric()).isNull();
        assertThat(reloaded.getZScore()).isNull();
        assertThat(reloaded.getViolations()).containsExactly(QcViolation.KIT_CONTROL_MISMATCH);
    }

    @Test
    void limitLotAndKitLimitReadingAreSavedAndReloaded() {
        QcLot lot = lots.saveAndFlush(elisaAntigenPositiveControl());
        QcRun run = runs.saveAndFlush(new QcRun(SEROLOGY, elisa, RUN_AT));
        QcMeasurement measurement = QcMeasurement.limit(run, lot, new BigDecimal("0.840"), enteredBy, RUN_AT);
        measurement.recordEvaluation(null, Set.of(QcViolation.KIT_LIMIT), EVALUATED_AT);
        QcMeasurement saved = measurements.saveAndFlush(measurement);
        entityManager.clear();

        QcLot reloadedLot = lots.findById(lot.getId()).orElseThrow();
        assertThat(reloadedLot.getId().version()).isEqualTo(7);
        assertThat(reloadedLot.getControlType()).isEqualTo(ControlType.LIMIT);
        assertThat(reloadedLot.getLevel()).isEqualTo(4);
        assertThat(reloadedLot.getControlName()).isEqualTo("Antigen positive control");
        assertThat(reloadedLot.getLotNo()).isEqualTo("HIVE-2611");
        assertThat(reloadedLot.getLimitSide()).isEqualTo(LimitSide.ABOVE);
        assertThat(reloadedLot.getLimitValue()).isEqualByComparingTo("0.9");
        assertThat(reloadedLot.getTargetMean()).isNull();
        assertThat(reloadedLot.getTargetSd()).isNull();
        assertThat(reloadedLot.getExpectedValue()).isNull();
        assertThat(reloadedLot.isSynthetic()).isTrue();

        QcMeasurement reloaded = measurements.findById(saved.getId()).orElseThrow();
        assertThat(reloaded.getControlType()).isEqualTo(ControlType.LIMIT);
        assertThat(reloaded.getDepartmentId()).isEqualTo(SEROLOGY);
        assertThat(reloaded.getTestDefinitionId()).isEqualTo(elisa);
        assertThat(reloaded.getQcLotId()).isEqualTo(lot.getId());
        assertThat(reloaded.getValueNumeric()).isEqualByComparingTo("0.840");
        assertThat(reloaded.getValueText()).isNull();
        assertThat(reloaded.getZScore()).isNull();
        assertThat(reloaded.getViolations()).containsExactly(QcViolation.KIT_LIMIT);
        assertThat(reloaded.getEvaluatedAt()).isEqualTo(EVALUATED_AT);

        // Stored as written: the side as text, the limit as numeric, the rule code in the text[].
        List<String> stored =
                jdbc.sql("""
                        SELECT l.limit_side || ' ' || l.limit_value || ' ' || array_to_string(m.violations, ',')
                          FROM qc_measurement m JOIN qc_lot l ON l.id = m.qc_lot_id
                         WHERE m.id = :id
                        """).param("id", saved.getId()).query(String.class).list();
        assertThat(stored).containsExactly("ABOVE 0.900 KIT_LIMIT");
    }

    @Test
    void limitReadingRefusesAZScoreAndForeignRulesBeforeTheDatabase() {
        QcLot lot = lots.saveAndFlush(elisaAntigenPositiveControl());
        QcRun run = runs.saveAndFlush(new QcRun(SEROLOGY, elisa, RUN_AT));
        QcMeasurement limit = QcMeasurement.limit(run, lot, new BigDecimal("0.840"), enteredBy, RUN_AT);

        assertThatThrownBy(() -> limit.recordEvaluation(BigDecimal.ONE, Set.of(QcViolation.KIT_LIMIT), EVALUATED_AT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a limit reading has no z-score");
        assertThatThrownBy(() -> limit.recordEvaluation(null, Set.of(QcViolation.RULE_1_3S), EVALUATED_AT))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> limit.recordEvaluation(null, Set.of(QcViolation.KIT_CONTROL_MISMATCH), EVALUATED_AT))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(limit.isEvaluated()).isFalse();
        // The factories keep a limit reading numeric and on a limit lot.
        assertThatThrownBy(() -> QcMeasurement.limit(run, lot, null, enteredBy, RUN_AT))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> QcMeasurement.categorical(run, lot, "POS", enteredBy, RUN_AT))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> QcMeasurement.numeric(run, lot, new BigDecimal("0.840"), enteredBy, RUN_AT))
                .isInstanceOf(IllegalArgumentException.class);
        // A Westgard reading cannot carry KIT_LIMIT either.
        QcLot glucoseLot = lots.saveAndFlush(glucoseLevel2());
        QcRun glucoseRun = runs.saveAndFlush(new QcRun(HAEM_CHEM, glucose, RUN_AT));
        QcMeasurement numeric =
                QcMeasurement.numeric(glucoseRun, glucoseLot, new BigDecimal("15.2"), enteredBy, RUN_AT);
        assertThatThrownBy(() -> numeric.recordEvaluation(BigDecimal.ONE, Set.of(QcViolation.KIT_LIMIT), EVALUATED_AT))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void limitLotFactoryRefusesAnIncompleteLimit() {
        BigDecimal limit = new BigDecimal("0.900");
        String name = "Antigen positive control";

        assertThatThrownBy(() -> QcLot.limit(SEROLOGY, elisa, 0, name, "HIVE-2611", LimitSide.ABOVE, limit, LOT_START))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> QcLot.limit(SEROLOGY, elisa, 10, name, "HIVE-2611", LimitSide.ABOVE, limit, LOT_START))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> QcLot.limit(SEROLOGY, elisa, 4, " ", "HIVE-2611", LimitSide.ABOVE, limit, LOT_START))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> QcLot.limit(SEROLOGY, elisa, 4, name, "HIVE-2611", null, limit, LOT_START))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> QcLot.limit(SEROLOGY, elisa, 4, name, "HIVE-2611", LimitSide.ABOVE, null, LOT_START))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void limitReadingWithAZScoreIsRejectedByTheDatabase() {
        UUID elisaRun = insertRun(SEROLOGY, elisa, "REJECTED");
        UUID antigenControl = insertLimitLot();

        assertViolates(
                "qc_measurement_limit_value_check",
                () -> insertMeasurement(Map.of(
                        "department",
                        SEROLOGY,
                        "test",
                        elisa,
                        "controlType",
                        "LIMIT",
                        "run",
                        elisaRun,
                        "lot",
                        antigenControl,
                        "valueNumeric",
                        "0.840",
                        "zScore",
                        "-1.0")));
    }

    @Test
    void limitReadingWithATextValueIsRejectedByTheDatabase() {
        UUID elisaRun = insertRun(SEROLOGY, elisa, "REJECTED");
        UUID antigenControl = insertLimitLot();

        assertViolates(
                "qc_measurement_limit_value_check",
                () -> insertMeasurement(Map.of(
                        "department",
                        SEROLOGY,
                        "test",
                        elisa,
                        "controlType",
                        "LIMIT",
                        "run",
                        elisaRun,
                        "lot",
                        antigenControl,
                        "valueText",
                        "POS",
                        "zScore",
                        "")));
    }

    @Test
    void unevaluatedReadingStoresNoZScoreAndAnEmptyArray() {
        QcLot lot = lots.saveAndFlush(glucoseLevel2());
        QcRun run = runs.saveAndFlush(new QcRun(HAEM_CHEM, glucose, RUN_AT));
        QcMeasurement saved =
                measurements.saveAndFlush(QcMeasurement.numeric(run, lot, new BigDecimal("15.1"), enteredBy, RUN_AT));
        entityManager.clear();

        QcMeasurement reloaded = measurements.findById(saved.getId()).orElseThrow();
        assertThat(reloaded.isEvaluated()).isFalse();
        assertThat(reloaded.getEvaluatedAt()).isNull();
        assertThat(reloaded.getZScore()).isNull();
        assertThat(reloaded.getViolations()).isEmpty();
    }

    // ---- evaluation recorded after the raw reading (seed backfill, stage 2 engine) ----

    @Test
    void evaluationsAreRecordedLaterOnUnevaluatedNumericAndCategoricalReadings() {
        QcLot glucoseLot = lots.saveAndFlush(glucoseLevel2());
        QcLot positiveControl = lots.saveAndFlush(ns1PositiveControl());
        QcRun glucoseRun = runs.saveAndFlush(new QcRun(HAEM_CHEM, glucose, RUN_AT));
        QcRun ns1Run = runs.saveAndFlush(new QcRun(SEROLOGY, ns1, RUN_AT));
        UUID numericId = measurements
                .saveAndFlush(QcMeasurement.numeric(glucoseRun, glucoseLot, new BigDecimal("16.36"), enteredBy, RUN_AT))
                .getId();
        UUID categoricalId = measurements
                .saveAndFlush(QcMeasurement.categorical(ns1Run, positiveControl, "NEG", enteredBy, RUN_AT))
                .getId();
        entityManager.clear();

        // Later (e.g. at startup): load the unevaluated rows, record the evaluations, flush.
        QcMeasurement numeric = measurements.findById(numericId).orElseThrow();
        QcMeasurement categorical = measurements.findById(categoricalId).orElseThrow();
        assertThat(numeric.isEvaluated()).isFalse();
        assertThat(categorical.isEvaluated()).isFalse();
        numeric.recordEvaluation(
                new BigDecimal("3.40"), Set.of(QcViolation.RULE_1_2S, QcViolation.RULE_1_3S), EVALUATED_AT);
        categorical.recordEvaluation(null, Set.of(QcViolation.KIT_CONTROL_MISMATCH), EVALUATED_AT);
        measurements.flush();
        entityManager.clear();

        QcMeasurement reloadedNumeric = measurements.findById(numericId).orElseThrow();
        assertThat(reloadedNumeric.getZScore()).isEqualByComparingTo("3.4");
        assertThat(reloadedNumeric.getViolations())
                .containsExactlyInAnyOrder(QcViolation.RULE_1_2S, QcViolation.RULE_1_3S);
        assertThat(reloadedNumeric.getEvaluatedAt()).isEqualTo(EVALUATED_AT);
        assertThat(reloadedNumeric.getVersion()).isEqualTo(1);
        assertThat(reloadedNumeric.getValueNumeric()).isEqualByComparingTo("16.36");

        QcMeasurement reloadedCategorical = measurements.findById(categoricalId).orElseThrow();
        assertThat(reloadedCategorical.getZScore()).isNull();
        assertThat(reloadedCategorical.getViolations()).containsExactly(QcViolation.KIT_CONTROL_MISMATCH);
        assertThat(reloadedCategorical.getEvaluatedAt()).isEqualTo(EVALUATED_AT);
        assertThat(reloadedCategorical.getVersion()).isEqualTo(1);
        assertThat(reloadedCategorical.getValueText()).isEqualTo("NEG");

        // A re-evaluation replaces the previous one.
        reloadedNumeric.recordEvaluation(
                new BigDecimal("3.40"), Set.of(QcViolation.RULE_1_3S), EVALUATED_AT.plusSeconds(60));
        measurements.flush();
        entityManager.clear();
        QcMeasurement reEvaluated = measurements.findById(numericId).orElseThrow();
        assertThat(reEvaluated.getViolations()).containsExactly(QcViolation.RULE_1_3S);
        assertThat(reEvaluated.getVersion()).isEqualTo(2);
    }

    @Test
    void recordingAnEvaluationNeverWritesTheRawReading() throws Exception {
        QcLot lot = lots.saveAndFlush(glucoseLevel2());
        QcLot otherLot = lots.saveAndFlush(QcLot.numeric(
                HAEM_CHEM, glucose, 1, "GLU-L1-2611", new BigDecimal("5.0"), new BigDecimal("0.15"), LOT_START));
        QcRun run = runs.saveAndFlush(new QcRun(HAEM_CHEM, glucose, RUN_AT));
        QcMeasurement managed =
                measurements.saveAndFlush(QcMeasurement.numeric(run, lot, new BigDecimal("15.2"), enteredBy, RUN_AT));

        // Tamper with every raw field of the managed entity (bypassing the API), then record an evaluation. The
        // UPDATE that follows must carry only the evaluation columns (raw columns are updatable = false).
        setField(managed, "valueNumeric", new BigDecimal("99.9"));
        setField(managed, "measuredAt", RUN_AT.plusSeconds(3600));
        setField(managed, "qcLotId", otherLot.getId());
        setField(managed, "qcRunId", UUID.randomUUID());
        setField(managed, "valueText", "POS");
        setField(managed, "enteredBy", UUID.randomUUID());
        setField(managed, "departmentId", SEROLOGY);
        setField(managed, "testDefinitionId", creatinine);
        managed.recordEvaluation(new BigDecimal("0.5"), Set.of(), EVALUATED_AT);
        measurements.flush();
        entityManager.clear();

        QcMeasurement reloaded = measurements.findById(managed.getId()).orElseThrow();
        assertThat(reloaded.getValueNumeric()).isEqualByComparingTo("15.2");
        assertThat(reloaded.getMeasuredAt()).isEqualTo(RUN_AT);
        assertThat(reloaded.getQcLotId()).isEqualTo(lot.getId());
        assertThat(reloaded.getQcRunId()).isEqualTo(run.getId());
        assertThat(reloaded.getValueText()).isNull();
        assertThat(reloaded.getEnteredBy()).isEqualTo(enteredBy);
        assertThat(reloaded.getDepartmentId()).isEqualTo(HAEM_CHEM);
        assertThat(reloaded.getTestDefinitionId()).isEqualTo(glucose);
        assertThat(reloaded.getZScore()).isEqualByComparingTo("0.5");
        assertThat(reloaded.getEvaluatedAt()).isEqualTo(EVALUATED_AT);
        assertThat(reloaded.getVersion()).isEqualTo(1);
    }

    @Test
    void staleEvaluationIsRejectedByOptimisticLocking() {
        QcLot lot = lots.saveAndFlush(glucoseLevel2());
        QcRun run = runs.saveAndFlush(new QcRun(HAEM_CHEM, glucose, RUN_AT));
        QcMeasurement stale =
                measurements.saveAndFlush(QcMeasurement.numeric(run, lot, new BigDecimal("15.2"), enteredBy, RUN_AT));

        // Another evaluator records its evaluation first (version 0 -> 1) behind this session's back.
        jdbc.sql("""
                        UPDATE qc_measurement SET z_score = 0.5, evaluated_at = now(), version = version + 1
                         WHERE id = :id
                        """).param("id", stale.getId()).update();

        stale.recordEvaluation(new BigDecimal("0.5"), Set.of(), EVALUATED_AT);
        assertThatThrownBy(() -> measurements.saveAndFlush(stale))
                .isInstanceOf(OptimisticLockingFailureException.class);
    }

    @Test
    void evaluationRulesAreCheckedPerControlType() {
        QcLot glucoseLot = lots.saveAndFlush(glucoseLevel2());
        QcLot positiveControl = lots.saveAndFlush(ns1PositiveControl());
        QcRun glucoseRun = runs.saveAndFlush(new QcRun(HAEM_CHEM, glucose, RUN_AT));
        QcRun ns1Run = runs.saveAndFlush(new QcRun(SEROLOGY, ns1, RUN_AT));
        QcMeasurement numeric =
                QcMeasurement.numeric(glucoseRun, glucoseLot, new BigDecimal("15.2"), enteredBy, RUN_AT);
        QcMeasurement categorical = QcMeasurement.categorical(ns1Run, positiveControl, "POS", enteredBy, RUN_AT);

        assertThatThrownBy(() -> numeric.recordEvaluation(null, Set.of(), EVALUATED_AT))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> numeric.recordEvaluation(
                        BigDecimal.ONE, Set.of(QcViolation.KIT_CONTROL_MISMATCH), EVALUATED_AT))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> categorical.recordEvaluation(BigDecimal.ONE, Set.of(), EVALUATED_AT))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> categorical.recordEvaluation(null, Set.of(QcViolation.RULE_1_3S), EVALUATED_AT))
                .isInstanceOf(IllegalArgumentException.class);
        // A refused evaluation leaves the reading unevaluated.
        assertThat(numeric.isEvaluated()).isFalse();
        assertThat(categorical.isEvaluated()).isFalse();
    }

    @Test
    void runStatusChangeAndLotRetirementIncrementTheirVersions() {
        QcLot lot = lots.saveAndFlush(glucoseLevel2());
        QcRun run = runs.saveAndFlush(new QcRun(HAEM_CHEM, glucose, RUN_AT));

        run.applyEvaluation(QcRunStatus.REJECTED, true, EVALUATED_AT);
        runs.saveAndFlush(run);
        lot.retire(RUN_AT);
        lots.saveAndFlush(lot);
        entityManager.clear();

        QcRun reloadedRun = runs.findById(run.getId()).orElseThrow();
        assertThat(reloadedRun.getStatus()).isEqualTo(QcRunStatus.REJECTED);
        assertThat(reloadedRun.getReviewState()).isEqualTo(QcReviewState.OPEN);
        assertThat(reloadedRun.getReviewChangedAt()).isEqualTo(EVALUATED_AT);
        assertThat(reloadedRun.getVersion()).isEqualTo(1);
        QcLot reloadedLot = lots.findById(lot.getId()).orElseThrow();
        assertThat(reloadedLot.getValidTo()).isEqualTo(RUN_AT);
        assertThat(reloadedLot.getVersion()).isEqualTo(1);
    }

    @Test
    void leveyJenningsQueryReturnsOneLotsReadingsInTimeOrder() {
        QcLot level2 = lots.saveAndFlush(glucoseLevel2());
        QcLot level1 = lots.saveAndFlush(QcLot.numeric(
                HAEM_CHEM, glucose, 1, "GLU-L1-2611", new BigDecimal("5.0"), new BigDecimal("0.15"), LOT_START));
        for (int day = 3; day >= 0; day--) {
            Instant at = RUN_AT.minus(Duration.ofDays(day));
            QcRun run = runs.save(new QcRun(HAEM_CHEM, glucose, at));
            measurements.save(QcMeasurement.numeric(run, level2, new BigDecimal("15.0"), enteredBy, at));
            measurements.save(QcMeasurement.numeric(run, level1, new BigDecimal("5.0"), enteredBy, at));
        }
        measurements.flush();
        entityManager.clear();

        List<QcMeasurement> chart =
                measurements.findByQcLotIdAndMeasuredAtGreaterThanEqualAndMeasuredAtLessThanOrderByMeasuredAt(
                        level2.getId(), RUN_AT.minus(Duration.ofDays(2)), RUN_AT.plusSeconds(1));
        assertThat(chart)
                .extracting(QcMeasurement::getMeasuredAt)
                .containsExactly(RUN_AT.minus(Duration.ofDays(2)), RUN_AT.minus(Duration.ofDays(1)), RUN_AT);
        assertThat(chart).allSatisfy(m -> assertThat(m.getQcLotId()).isEqualTo(level2.getId()));
        assertThat(lots.findByDepartmentIdAndTestDefinitionIdOrderByValidFrom(HAEM_CHEM, glucose))
                .hasSize(2);
        assertThat(lots.findByDepartmentIdAndTestDefinitionIdOrderByValidFrom(SEROLOGY, glucose))
                .isEmpty();
    }

    @Test
    void factoriesRefuseInconsistentReadingsBeforeTheDatabase() {
        QcLot glucoseLot = lots.saveAndFlush(glucoseLevel2());
        QcLot creatinineLot = lots.saveAndFlush(QcLot.numeric(
                HAEM_CHEM, creatinine, 1, "CRE-L1-2611", new BigDecimal("90"), new BigDecimal("4"), LOT_START));
        QcLot ns1Lot = lots.saveAndFlush(ns1PositiveControl());
        QcRun glucoseRun = runs.saveAndFlush(new QcRun(HAEM_CHEM, glucose, RUN_AT));
        QcRun ns1Run = runs.saveAndFlush(new QcRun(SEROLOGY, ns1, RUN_AT));
        BigDecimal value = new BigDecimal("15.0");

        assertThatThrownBy(() -> QcMeasurement.numeric(glucoseRun, creatinineLot, value, enteredBy, RUN_AT))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> QcMeasurement.numeric(ns1Run, ns1Lot, value, enteredBy, RUN_AT))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> QcMeasurement.categorical(glucoseRun, glucoseLot, "POS", enteredBy, RUN_AT))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> QcMeasurement.categorical(ns1Run, ns1Lot, "pos", enteredBy, RUN_AT))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> QcLot.numeric(
                        HAEM_CHEM, glucose, 1, "GLU-L1-2611", new BigDecimal("5.0"), BigDecimal.ZERO, LOT_START))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> QcLot.categorical(SEROLOGY, ns1, "Positive control", "NS1-PC", "pos", LOT_START))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(QcViolation.fromCode("R-4s")).isEqualTo(QcViolation.RULE_R_4S);
    }

    // ---- qc_lot constraints (direct SQL) ----

    @Test
    void numericLotWithoutSdIsRejected() {
        assertViolates("qc_lot_numeric_fields_check", () -> insertNumericLot(glucose, "15.0", null));
    }

    @Test
    void numericLotWithoutMeanIsRejected() {
        assertViolates("qc_lot_numeric_fields_check", () -> insertNumericLot(glucose, null, "0.4"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "0.000", "-0.4"})
    void numericLotWithSdNotAboveZeroIsRejected(String sd) {
        assertViolates("qc_lot_target_sd_positive_check", () -> insertNumericLot(glucose, "15.0", sd));
    }

    @Test
    void categoricalLotWithoutExpectedValueIsRejected() {
        assertViolates("qc_lot_categorical_fields_check", () -> insertCategoricalLot(ns1, SEROLOGY, null));
    }

    @Test
    void categoricalLotWithATargetSdIsRejected() {
        assertViolates(
                "qc_lot_categorical_fields_check",
                () -> jdbc.sql("""
                                INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, control_name,
                                                    lot_no, expected_value, target_sd, valid_from)
                                VALUES (:id, :department, :test, 'CATEGORICAL', 'Positive control', 'NS1-PC',
                                        'POS', 0.4, now())
                                """)
                        .param("id", UUID.randomUUID())
                        .param("department", SEROLOGY)
                        .param("test", ns1)
                        .update());
    }

    @Test
    void unknownControlTypeIsRejected() {
        assertViolates(
                "qc_lot_control_type_check",
                () -> jdbc.sql("""
                                INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, lot_no,
                                                    valid_from)
                                VALUES (:id, :department, :test, 'QUALITATIVE', 'X-1', now())
                                """)
                        .param("id", UUID.randomUUID())
                        .param("department", SEROLOGY)
                        .param("test", ns1)
                        .update());
    }

    @Test
    void lotForATestOfAnotherDepartmentIsRejected() {
        assertViolates("qc_lot_test_definition_fk", () -> insertCategoricalLot(ns1, HAEM_CHEM, "POS"));
    }

    @Test
    void duplicateLotForTheSameTestAndLevelIsRejected() {
        insertNumericLot(glucose, "15.0", "0.4");
        assertViolates("qc_lot_test_lot_level_control_key", () -> insertNumericLot(glucose, "15.1", "0.5"));
    }

    @Test
    void lotValidityMustEndAfterItStarts() {
        assertViolates(
                "qc_lot_valid_range_check",
                () -> jdbc.sql("""
                                INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, level, lot_no,
                                                    target_mean, target_sd, valid_from, valid_to)
                                VALUES (:id, :department, :test, 'NUMERIC', 2, 'GLU-L2-2611', 15.0, 0.4,
                                        :from, :from)
                                """)
                        .param("id", UUID.randomUUID())
                        .param("department", HAEM_CHEM)
                        .param("test", glucose)
                        .param("from", utc(LOT_START))
                        .update());
    }

    // ---- qc_run constraints (direct SQL) ----

    @Test
    void runForATestOfAnotherDepartmentIsRejected() {
        assertViolates("qc_run_test_definition_fk", () -> insertRun(SEROLOGY, glucose, "ACCEPTED"));
    }

    @Test
    void unknownRunStatusIsRejected() {
        assertViolates("qc_run_status_check", () -> insertRun(HAEM_CHEM, glucose, "PASSED"));
    }

    // ---- qc_measurement constraints (direct SQL) ----

    @Test
    void measurementWhoseRunIsGlucoseAndLotIsCreatinineIsRejected() {
        UUID glucoseRun = insertRun(HAEM_CHEM, glucose, "ACCEPTED");
        UUID creatinineLot = insertNumericLot(creatinine, "90", "4");

        // Department and test copied from the run: the lot doesn't match. (The reverse, test copied from the lot,
        // is the next test: each rejected write needs its own transaction.)
        assertViolates(
                "qc_measurement_qc_lot_fk",
                () -> insertMeasurement(Map.of("test", glucose, "run", glucoseRun, "lot", creatinineLot)));
    }

    @Test
    void measurementWithTheLotsTestButAnotherTestsRunIsRejected() {
        UUID glucoseRun = insertRun(HAEM_CHEM, glucose, "ACCEPTED");
        UUID creatinineLot = insertNumericLot(creatinine, "90", "4");

        assertViolates(
                "qc_measurement_qc_run_fk",
                () -> insertMeasurement(Map.of("test", creatinine, "run", glucoseRun, "lot", creatinineLot)));
    }

    @Test
    void measurementInARunOfAnotherDepartmentIsRejected() {
        UUID ns1Run = insertRun(SEROLOGY, ns1, "ACCEPTED");
        UUID glucoseLot = insertNumericLot(glucose, "15.0", "0.4");

        assertViolates(
                "qc_measurement_qc_run_fk",
                () -> insertMeasurement(Map.of("test", glucose, "run", ns1Run, "lot", glucoseLot)));
    }

    @Test
    void numericReadingAgainstACategoricalLotIsRejected() {
        UUID ns1Run = insertRun(SEROLOGY, ns1, "ACCEPTED");
        UUID positiveControl = insertCategoricalLot(ns1, SEROLOGY, "POS");

        // A reading that claims to be NUMERIC: its control type doesn't match the lot's.
        assertViolates(
                "qc_measurement_qc_lot_fk",
                () -> insertMeasurement(Map.of(
                        "department",
                        SEROLOGY,
                        "test",
                        ns1,
                        "run",
                        ns1Run,
                        "lot",
                        positiveControl,
                        "controlType",
                        "NUMERIC",
                        "valueNumeric",
                        "1.0")));
    }

    @Test
    void numericValueOnAReadingThatCopiedTheCategoricalTypeIsRejected() {
        UUID ns1Run = insertRun(SEROLOGY, ns1, "ACCEPTED");
        UUID positiveControl = insertCategoricalLot(ns1, SEROLOGY, "POS");

        assertViolates(
                "qc_measurement_categorical_value_check",
                () -> insertMeasurement(Map.of(
                        "department",
                        SEROLOGY,
                        "test",
                        ns1,
                        "run",
                        ns1Run,
                        "lot",
                        positiveControl,
                        "controlType",
                        "CATEGORICAL",
                        "valueNumeric",
                        "1.0")));
    }

    @Test
    void categoricalReadingAgainstANumericLotIsRejected() {
        UUID glucoseRun = insertRun(HAEM_CHEM, glucose, "ACCEPTED");
        UUID glucoseLot = insertNumericLot(glucose, "15.0", "0.4");

        // A reading that claims to be CATEGORICAL: its control type doesn't match the lot's.
        assertViolates(
                "qc_measurement_qc_lot_fk",
                () -> insertMeasurement(Map.of(
                        "run",
                        glucoseRun,
                        "lot",
                        glucoseLot,
                        "controlType",
                        "CATEGORICAL",
                        "valueNumeric",
                        "",
                        "valueText",
                        "POS",
                        "zScore",
                        "")));
    }

    @Test
    void textValueOnAReadingThatCopiedTheNumericTypeIsRejected() {
        UUID glucoseRun = insertRun(HAEM_CHEM, glucose, "ACCEPTED");
        UUID glucoseLot = insertNumericLot(glucose, "15.0", "0.4");

        assertViolates(
                "qc_measurement_numeric_value_check",
                () -> insertMeasurement(
                        Map.of("run", glucoseRun, "lot", glucoseLot, "valueNumeric", "", "valueText", "POS")));
    }

    @Test
    void categoricalMeasurementWithAZScoreIsRejected() {
        UUID ns1Run = insertRun(SEROLOGY, ns1, "ACCEPTED");
        UUID positiveControl = insertCategoricalLot(ns1, SEROLOGY, "POS");

        assertViolates(
                "qc_measurement_categorical_value_check",
                () -> insertMeasurement(Map.of(
                        "department",
                        SEROLOGY,
                        "test",
                        ns1,
                        "run",
                        ns1Run,
                        "lot",
                        positiveControl,
                        "controlType",
                        "CATEGORICAL",
                        "valueNumeric",
                        "",
                        "valueText",
                        "POS",
                        "zScore",
                        "0.5")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{1-5s}", "{1-2S}", "{KIT_CONTROL_MISMATCH}", "{NULL}"})
    void numericReadingWithAnUnknownOrForeignViolationIsRejected(String violations) {
        UUID glucoseRun = insertRun(HAEM_CHEM, glucose, "ACCEPTED");
        UUID glucoseLot = insertNumericLot(glucose, "15.0", "0.4");

        assertViolates(
                "qc_measurement_violations_check",
                () -> insertMeasurement(Map.of("run", glucoseRun, "lot", glucoseLot, "violations", violations)));
    }

    @Test
    void categoricalReadingWithAWestgardViolationIsRejected() {
        UUID ns1Run = insertRun(SEROLOGY, ns1, "ACCEPTED");
        UUID positiveControl = insertCategoricalLot(ns1, SEROLOGY, "POS");

        assertViolates(
                "qc_measurement_violations_check",
                () -> insertMeasurement(Map.of(
                        "department",
                        SEROLOGY,
                        "test",
                        ns1,
                        "run",
                        ns1Run,
                        "lot",
                        positiveControl,
                        "controlType",
                        "CATEGORICAL",
                        "valueNumeric",
                        "",
                        "valueText",
                        "NEG",
                        "zScore",
                        "",
                        "violations",
                        "{1-3s}")));
    }

    @Test
    void allWestgardCodesAreAcceptedOnANumericReading() {
        UUID glucoseRun = insertRun(HAEM_CHEM, glucose, "REJECTED");
        UUID glucoseLot = insertNumericLot(glucose, "15.0", "0.4");

        insertMeasurement(Map.of("run", glucoseRun, "lot", glucoseLot, "violations", "{1-2s,1-3s,2-2s,R-4s,4-1s,10x}"));

        assertThat(measurements.findByQcRunId(glucoseRun).getFirst().getViolations())
                .containsExactlyInAnyOrder(
                        QcViolation.RULE_1_2S,
                        QcViolation.RULE_1_3S,
                        QcViolation.RULE_2_2S,
                        QcViolation.RULE_R_4S,
                        QcViolation.RULE_4_1S,
                        QcViolation.RULE_10X);
    }

    @Test
    void runWithMeasurementsCannotBeDeleted() {
        UUID glucoseRun = insertRun(HAEM_CHEM, glucose, "ACCEPTED");
        UUID glucoseLot = insertNumericLot(glucose, "15.0", "0.4");
        insertMeasurement(Map.of("run", glucoseRun, "lot", glucoseLot));

        assertViolates(
                "qc_measurement_qc_run_fk",
                () -> jdbc.sql("DELETE FROM qc_run WHERE id = :id")
                        .param("id", glucoseRun)
                        .update());
    }

    @Test
    void unevaluatedReadingWithAZScoreIsRejected() {
        UUID glucoseRun = insertRun(HAEM_CHEM, glucose, "ACCEPTED");
        UUID glucoseLot = insertNumericLot(glucose, "15.0", "0.4");

        assertViolates(
                "qc_measurement_evaluation_check",
                () -> insertMeasurement(Map.of("run", glucoseRun, "lot", glucoseLot, "evaluatedAt", "")));
    }

    @Test
    void unevaluatedReadingWithViolationsIsRejected() {
        UUID glucoseRun = insertRun(HAEM_CHEM, glucose, "ACCEPTED");
        UUID glucoseLot = insertNumericLot(glucose, "15.0", "0.4");

        assertViolates(
                "qc_measurement_evaluation_check",
                () -> insertMeasurement(Map.of(
                        "run",
                        glucoseRun,
                        "lot",
                        glucoseLot,
                        "evaluatedAt",
                        "",
                        "zScore",
                        "",
                        "violations",
                        "{1-3s}")));
    }

    @Test
    void evaluatedNumericReadingWithoutAZScoreIsRejected() {
        UUID glucoseRun = insertRun(HAEM_CHEM, glucose, "ACCEPTED");
        UUID glucoseLot = insertNumericLot(glucose, "15.0", "0.4");

        assertViolates(
                "qc_measurement_evaluation_check",
                () -> insertMeasurement(Map.of("run", glucoseRun, "lot", glucoseLot, "zScore", "")));
    }

    @Test
    void unevaluatedReadingsCanBeInsertedRawAsTheSeedDoes() {
        UUID glucoseRun = insertRun(HAEM_CHEM, glucose, "ACCEPTED");
        UUID glucoseLot = insertNumericLot(glucose, "15.0", "0.4");

        insertMeasurement(Map.of("run", glucoseRun, "lot", glucoseLot, "evaluatedAt", "", "zScore", ""));

        QcMeasurement raw = measurements.findByQcRunId(glucoseRun).getFirst();
        assertThat(raw.isEvaluated()).isFalse();
        assertThat(raw.getVersion()).isZero();
    }

    private static void setField(Object target, String name, Object value) throws ReflectiveOperationException {
        java.lang.reflect.Field field = QcMeasurement.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private QcLot glucoseLevel2() {
        return QcLot.numeric(
                HAEM_CHEM, glucose, 2, "GLU-L2-2611", new BigDecimal("15.0"), new BigDecimal("0.4"), LOT_START);
    }

    private QcLot elisaAntigenPositiveControl() {
        return QcLot.limit(
                SEROLOGY,
                elisa,
                4,
                "Antigen positive control",
                "HIVE-2611",
                LimitSide.ABOVE,
                new BigDecimal("0.900"),
                LOT_START);
    }

    private UUID insertLimitLot() {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, level, control_name,
                                            lot_no, limit_side, limit_value, valid_from)
                        VALUES (:id, :department, :test, 'LIMIT', 4, 'Antigen positive control', 'HIVE-2611',
                                'ABOVE', 0.900, now())
                        """)
                .param("id", id)
                .param("department", SEROLOGY)
                .param("test", elisa)
                .update();
        return id;
    }

    private QcLot ns1PositiveControl() {
        return QcLot.categorical(SEROLOGY, ns1, "Positive control", "NS1-PC-2611", "POS", LOT_START);
    }

    private UUID insertNumericLot(UUID test, String mean, String sd) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, level, lot_no,
                                            target_mean, target_sd, valid_from)
                        VALUES (:id, :department, :test, 'NUMERIC', 2, 'LOT-L2-2611', CAST(:mean AS numeric),
                                CAST(:sd AS numeric), now())
                        """)
                .param("id", id)
                .param("department", HAEM_CHEM)
                .param("test", test)
                .param("mean", mean)
                .param("sd", sd)
                .update();
        return id;
    }

    private UUID insertCategoricalLot(UUID test, UUID departmentId, String expected) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, control_name, lot_no,
                                            expected_value, valid_from)
                        VALUES (:id, :department, :test, 'CATEGORICAL', 'Positive control', 'NS1-PC-2611',
                                :expected, now())
                        """)
                .param("id", id)
                .param("department", departmentId)
                .param("test", test)
                .param("expected", expected)
                .update();
        return id;
    }

    private UUID insertRun(UUID departmentId, UUID test, String status) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_run (id, department_id, test_definition_id, run_at, status)
                        VALUES (:id, :department, :test, now(), :status)
                        """)
                .param("id", id)
                .param("department", departmentId)
                .param("test", test)
                .param("status", status)
                .update();
        return id;
    }

    /**
     * Inserts a measurement by SQL: a valid, evaluated NUMERIC Haem/Chem glucose reading unless overridden. Keys:
     * department, test, controlType, run, lot, valueNumeric / valueText / zScore / evaluatedAt (text, "" for NULL),
     * violations (array literal). "run" and "lot" are required.
     */
    private UUID insertMeasurement(Map<String, Object> overrides) {
        Map<String, Object> row = new HashMap<>();
        row.put("department", HAEM_CHEM);
        row.put("test", glucose);
        row.put("controlType", "NUMERIC");
        row.put("valueNumeric", "15.2");
        row.put("valueText", "");
        row.put("zScore", "0.5");
        row.put("violations", "{}");
        row.put("evaluatedAt", "2026-11-17T06:00:00Z");
        row.put("enteredBy", enteredBy);
        row.putAll(overrides);
        for (String key : List.of("valueNumeric", "valueText", "zScore", "evaluatedAt")) {
            if ("".equals(row.get(key))) {
                row.put(key, null);
            }
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_measurement (id, department_id, test_definition_id, control_type, qc_run_id,
                                                    qc_lot_id, value_numeric, value_text, measured_at, z_score,
                                                    violations, evaluated_at, entered_by)
                        VALUES (:id, :department, :test, :controlType, :run, :lot, CAST(:valueNumeric AS numeric),
                                CAST(:valueText AS text), now(), CAST(:zScore AS numeric), CAST(:violations AS text[]),
                                CAST(:evaluatedAt AS timestamptz), :enteredBy)
                        """).param("id", id).params(row).update();
        return id;
    }
}
