package gy.gov.moh.nphrl.labplatform.qc.internal;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/** Corrective actions on QC runs (plan S2.6b). Department-scoped by the Hibernate department filter from S1.6. */
public interface QcCorrectiveActionRepository extends JpaRepository<QcCorrectiveAction, UUID> {

    /** The actions of several runs (the Levey-Jennings data; index qc_corrective_action_run_recorded_at_idx). */
    List<QcCorrectiveAction> findByQcRunIdInOrderByRecordedAtAscIdAsc(Collection<UUID> qcRunIds);

    List<QcCorrectiveAction> findByQcRunIdOrderByRecordedAtAscIdAsc(UUID qcRunId);
}
