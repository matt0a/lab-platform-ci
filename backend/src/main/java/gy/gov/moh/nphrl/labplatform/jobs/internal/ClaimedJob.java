package gy.gov.moh.nphrl.labplatform.jobs.internal;

import java.util.Objects;
import java.util.UUID;

/**
 * One job as a claim returns it to the runner (plan M2.5, M2.6): enough to dispatch it and to write its outcome under
 * its lease. Stays inside {@code jobs.internal}.
 *
 * @param id the job
 * @param departmentId the department whose task scope it runs in
 * @param kind selects the handler
 * @param payloadJson the payload as JSON text, read by the runner into the handler's payload type
 * @param attempts the claims so far, this one included
 * @param leaseToken the fencing token of this claim: every outcome write must carry it
 */
record ClaimedJob(UUID id, UUID departmentId, String kind, String payloadJson, int attempts, UUID leaseToken) {

    ClaimedJob {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(departmentId, "departmentId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(payloadJson, "payloadJson");
        Objects.requireNonNull(leaseToken, "leaseToken");
    }

    /** Never the payload: a job may be logged by id and kind only. */
    @Override
    public String toString() {
        return "ClaimedJob[id=" + id + ", kind=" + kind + ", attempts=" + attempts + "]";
    }
}
