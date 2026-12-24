package gy.gov.moh.nphrl.labplatform.qc.internal.evaluation;

import gy.gov.moh.nphrl.labplatform.qc.internal.QcMeasurement;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One raw control reading ({@code qc_measurement}) as the QC evaluator sees it: its id, run, lot (with that lot's
 * own targets) and the time it was measured. The evaluator orders readings by {@code (measuredAt, id)}
 * ({@link QcEvaluator#CANONICAL_ORDER}); the run's own time plays no part.
 *
 * @param valueNumeric numeric and limit controls
 * @param valueText kit controls only, e.g. {@code POS}
 */
public record QcReading(
        UUID id, UUID runId, QcLotTargets lot, Instant measuredAt, BigDecimal valueNumeric, String valueText) {

    public static QcReading numeric(UUID id, UUID runId, QcLotTargets lot, Instant measuredAt, BigDecimal value) {
        return new QcReading(id, runId, lot, measuredAt, value, null);
    }

    /** A limit-control reading, e.g. an ELISA control's optical density (D107). */
    public static QcReading limit(UUID id, UUID runId, QcLotTargets lot, Instant measuredAt, BigDecimal value) {
        return new QcReading(id, runId, lot, measuredAt, value, null);
    }

    public static QcReading categorical(UUID id, UUID runId, QcLotTargets lot, Instant measuredAt, String value) {
        return new QcReading(id, runId, lot, measuredAt, null, value);
    }

    /**
     * A stored reading with the targets of its lot.
     *
     * @throws InvalidQcStreamException if {@code lot} is not the reading's lot
     */
    public static QcReading of(QcMeasurement measurement, QcLotTargets lot) {
        Objects.requireNonNull(measurement, "measurement");
        Objects.requireNonNull(lot, "lot");
        if (!Objects.equals(measurement.getQcLotId(), lot.lotId())) {
            throw new InvalidQcStreamException("Reading " + measurement.getId() + " belongs to lot "
                    + measurement.getQcLotId() + ", not " + lot.lotId() + ".");
        }
        return new QcReading(
                measurement.getId(),
                measurement.getQcRunId(),
                lot,
                measurement.getMeasuredAt(),
                measurement.getValueNumeric(),
                measurement.getValueText());
    }
}
