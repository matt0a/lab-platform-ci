package gy.gov.moh.nphrl.labplatform.qc.internal.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.qc.internal.ControlType;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcLot;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcMeasurement;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcRun;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcRunStatus;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcViolation;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * The evaluator's inputs come straight from the S1.4 entities and its outputs go straight back through
 * {@link QcMeasurement#recordEvaluation} and {@link QcRun#applyEvaluation} (no database: ids are set as JPA would).
 */
class QcEvaluationEntityMappingTest {

    private static final UUID DEPARTMENT = UUID.fromString("0190a000-0000-7000-8000-000000000001");
    private static final UUID TEST = UUID.fromString("0190a000-0000-7000-8000-000000000002");
    private static final UUID USER = UUID.fromString("0190a000-0000-7000-8000-000000000003");
    private static final Instant T0 = Instant.parse("2026-11-16T11:00:00Z");

    private final QcStreamFixture ids = new QcStreamFixture();

    private <T> T withId(T entity) {
        ReflectionTestUtils.setField(entity, "id", ids.id());
        return entity;
    }

    @Test
    void numericReadingsMapInAndOut() {
        QcLot level1 = withId(
                QcLot.numeric(DEPARTMENT, TEST, 1, "GLU-L1-2611", new BigDecimal("5.00"), new BigDecimal("0.15"), T0));
        QcLot level2 = withId(
                QcLot.numeric(DEPARTMENT, TEST, 2, "GLU-L2-2611", new BigDecimal("15.0"), new BigDecimal("0.40"), T0));
        QcRun run = withId(new QcRun(DEPARTMENT, TEST, T0));
        QcMeasurement m1 = withId(QcMeasurement.numeric(run, level1, new BigDecimal("5.33"), USER, T0));
        QcMeasurement m2 =
                withId(QcMeasurement.numeric(run, level2, new BigDecimal("15.84"), USER, T0.plusSeconds(240)));

        QcStreamEvaluation result = QcEvaluator.evaluateStream(
                List.of(QcReading.of(m1, QcLotTargets.of(level1)), QcReading.of(m2, QcLotTargets.of(level2))));

        Instant now = T0.plusSeconds(600);
        for (QcMeasurement m : List.of(m1, m2)) {
            ReadingEvaluation evaluation = result.reading(m.getId());
            m.recordEvaluation(evaluation.zScore(), evaluation.violations(), now);
        }
        run.applyEvaluation(result.run(run.getId()).status(), true, now);

        assertThat(m1.getZScore()).isEqualByComparingTo("2.2");
        assertThat(m1.getViolations()).containsExactly(QcViolation.RULE_1_2S);
        assertThat(m2.getViolations()).containsExactlyInAnyOrder(QcViolation.RULE_1_2S, QcViolation.RULE_2_2S);
        assertThat(run.getStatus()).isEqualTo(QcRunStatus.REJECTED);
    }

    @Test
    void kitReadingsMapInAndOut() {
        QcLot positive = withId(QcLot.categorical(DEPARTMENT, TEST, "Positive control", "DENGUE-NS1-PC-01", "POS", T0));
        QcRun run = withId(new QcRun(DEPARTMENT, TEST, T0));
        QcMeasurement reading = withId(QcMeasurement.categorical(run, positive, "NEG", USER, T0));
        QcLotTargets targets = QcLotTargets.of(positive);
        assertThat(targets.controlType()).isEqualTo(ControlType.CATEGORICAL);
        assertThat(targets.expectedValue()).isEqualTo("POS");

        QcStreamEvaluation result = QcEvaluator.evaluateStream(List.of(QcReading.of(reading, targets)));
        ReadingEvaluation evaluation = result.reading(reading.getId());
        reading.recordEvaluation(evaluation.zScore(), evaluation.violations(), T0.plusSeconds(60));
        run.applyEvaluation(result.run(run.getId()).status(), true, T0.plusSeconds(60));

        assertThat(reading.getZScore()).isNull();
        assertThat(reading.getViolations()).containsExactly(QcViolation.KIT_CONTROL_MISMATCH);
        assertThat(run.getStatus()).isEqualTo(QcRunStatus.REJECTED);
    }

    @Test
    void readingTimesAreHeldAtDatabasePrecision() {
        QcLot numericLot =
                withId(QcLot.numeric(DEPARTMENT, TEST, 1, "GLU-L1-2611", BigDecimal.ONE, BigDecimal.ONE, T0));
        QcLot kitLot = withId(QcLot.categorical(DEPARTMENT, TEST, "Positive control", "DENGUE-NS1-PC-01", "POS", T0));
        QcRun run = withId(new QcRun(DEPARTMENT, TEST, T0));

        QcMeasurement numeric = QcMeasurement.numeric(run, numericLot, BigDecimal.ONE, USER, T0.plusNanos(1_900));
        QcMeasurement kit = QcMeasurement.categorical(run, kitLot, "POS", USER, T0.plusNanos(900));
        numeric.recordEvaluation(BigDecimal.ZERO, Set.of(), T0.plusNanos(2_999));

        assertThat(numeric.getMeasuredAt()).isEqualTo(T0.plusNanos(1_000));
        assertThat(kit.getMeasuredAt()).isEqualTo(T0);
        assertThat(numeric.getEvaluatedAt()).isEqualTo(T0.plusNanos(2_000));
    }

    @Test
    void aReadingIsNeverPairedWithAnotherLotsTargets() {
        QcLot lot = withId(QcLot.numeric(DEPARTMENT, TEST, 1, "GLU-L1-2611", BigDecimal.ONE, BigDecimal.ONE, T0));
        QcLot other = withId(QcLot.numeric(DEPARTMENT, TEST, 1, "GLU-L1-2608", BigDecimal.ONE, BigDecimal.ONE, T0));
        QcRun run = withId(new QcRun(DEPARTMENT, TEST, T0));
        QcMeasurement reading = withId(QcMeasurement.numeric(run, lot, BigDecimal.ONE, USER, T0));

        assertThatThrownBy(() -> QcReading.of(reading, QcLotTargets.of(other)))
                .isInstanceOf(InvalidQcStreamException.class);
    }
}
