package gy.gov.moh.nphrl.labplatform.results;

import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * What an alert needs to know about results (plan S3b.11; modelled on {@code qc.QcRunSubjects}): their department,
 * test and entry time. Ids and a time only; no value, attribute, sample or patient.
 *
 * <p>Call inside the caller's transaction and scope: only results the scope can see (department filter) and in whose
 * department it holds {@code RESULT_READ} are returned; others are simply absent.
 */
public interface ResultSubjects {

    /** The visible results among {@code resultIds}, by result id. */
    Map<UUID, ResultSubject> describe(Collection<UUID> resultIds);

    /**
     * One result as an alert subject.
     *
     * @param enteredAt when the result was entered (UTC)
     */
    record ResultSubject(UUID resultId, UUID departmentId, UUID testDefinitionId, Instant enteredAt) {

        public ResultSubject {
            Objects.requireNonNull(resultId, "resultId");
            Objects.requireNonNull(departmentId, "departmentId");
            Objects.requireNonNull(testDefinitionId, "testDefinitionId");
            Objects.requireNonNull(enteredAt, "enteredAt");
        }
    }
}
