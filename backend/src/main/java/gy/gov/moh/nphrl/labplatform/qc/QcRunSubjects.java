package gy.gov.moh.nphrl.labplatform.qc;

import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * What an alert needs to know about QC runs (plan S3.3): their department, test and time, and which control lot to link
 * to (the QC run's Levey-Jennings chart is per lot). Ids, times and rule codes only; no readings' values.
 *
 * <p>Call inside the caller's transaction and scope: only runs the scope can see (department filter) and in whose
 * department it holds {@code QC_READ} are returned; others are simply absent.
 */
public interface QcRunSubjects {

    /** The visible runs among {@code runIds}, by run id. */
    Map<UUID, QcRunSubject> describe(Collection<UUID> runIds);

    /**
     * One QC run as an alert subject.
     *
     * @param runAt when the run was performed (UTC)
     * @param lotsByRule for each rule code found on a reading of the run, the lot of the first such reading (in the
     *     evaluator's order); empty while QC results are being prepared, when stored findings cannot be trusted
     * @param firstLotId the run's first control lot (lowest level, or first kit control by name): the link when no
     *     reading of the run carries the rule
     */
    record QcRunSubject(
            UUID runId,
            UUID departmentId,
            UUID testDefinitionId,
            Instant runAt,
            Map<String, UUID> lotsByRule,
            UUID firstLotId) {

        public QcRunSubject {
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(departmentId, "departmentId");
            Objects.requireNonNull(testDefinitionId, "testDefinitionId");
            Objects.requireNonNull(runAt, "runAt");
            lotsByRule = Map.copyOf(lotsByRule);
        }

        /** The lot to link for {@code ruleCode}: the lot carrying it, else the run's first lot (null for a run without readings). */
        public UUID lotFor(String ruleCode) {
            return lotsByRule.getOrDefault(ruleCode, firstLotId);
        }
    }
}
