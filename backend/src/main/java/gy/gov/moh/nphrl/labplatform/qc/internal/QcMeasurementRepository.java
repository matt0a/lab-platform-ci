package gy.gov.moh.nphrl.labplatform.qc.internal;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/** QC readings. Department-scoped by the Hibernate department filter from S1.6. */
public interface QcMeasurementRepository extends JpaRepository<QcMeasurement, UUID> {

    /** A lot's readings in {@code [from, to)} by time (Levey-Jennings; index qc_measurement_qc_lot_measured_at_idx). */
    List<QcMeasurement> findByQcLotIdAndMeasuredAtGreaterThanEqualAndMeasuredAtLessThanOrderByMeasuredAt(
            UUID qcLotId, Instant from, Instant to);

    /**
     * The same in the evaluator's order, {@code (measured_at, id)} (plan S2.6b: the Levey-Jennings data shows readings
     * in the order the Westgard rules saw them).
     */
    List<QcMeasurement> findByQcLotIdAndMeasuredAtGreaterThanEqualAndMeasuredAtLessThanOrderByMeasuredAtAscIdAsc(
            UUID qcLotId, Instant from, Instant to);

    List<QcMeasurement> findByQcRunId(UUID qcRunId);

    /**
     * Whether the test has a stored reading not yet evaluated (Codex review of S2.6a, round 2): a QC read asks this in
     * its own snapshot, so it never answers from rows the backfill had not evaluated when the snapshot was taken.
     */
    boolean existsByDepartmentIdAndTestDefinitionIdAndEvaluatedAtIsNull(UUID departmentId, UUID testDefinitionId);

    /** The same for every test of a department (an unfiltered runs list). */
    boolean existsByDepartmentIdAndEvaluatedAtIsNull(UUID departmentId);

    /** Whether the test has any stored reading (a test without readings never gets a backfill checkpoint). */
    boolean existsByDepartmentIdAndTestDefinitionId(UUID departmentId, UUID testDefinitionId);

    /** The readings of several runs (one page of the runs list, S2.6a). */
    List<QcMeasurement> findByQcRunIdIn(Collection<UUID> qcRunIds);

    /**
     * The complete QC history of one department and test, all lots and levels (D29: the QC evaluation never works
     * on a truncated history). Unordered: the evaluator orders by {@code (measured_at, id)} itself.
     */
    List<QcMeasurement> findByDepartmentIdAndTestDefinitionId(UUID departmentId, UUID testDefinitionId);
}
