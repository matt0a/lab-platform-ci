package gy.gov.moh.nphrl.labplatform.results.internal;

import java.time.Instant;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * What the classification of a file's rows reads of a live result (main-application plan S5.8): its id, its sample, its
 * {@code @Version}, its attributes and its release time (read, never compared, plan 5c (e)). A projection: never a
 * managed entity, so nothing is dirty-checked in the caller's transaction.
 */
public record LiveResult(UUID id, UUID sampleId, long version, JsonNode attributes, Instant releasedAt) {

    /** Prints no value. */
    @Override
    public String toString() {
        return "LiveResult[id=" + id + ", version=" + version + "]";
    }
}
