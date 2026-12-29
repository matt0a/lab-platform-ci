package gy.gov.moh.nphrl.labplatform.identity.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/**
 * One later save of a cancelled save (main-application plan M1.6a, D166): when it was saved and the record it created.
 *
 * @param savedAt when the save completed (the operation's {@code resolved_at})
 * @param resource the created record ({@link OperationView.Resource}: kind, internal id and path); null unless the
 *     caller may read records of that kind in the department
 */
@Schema(
        name = "LaterSave",
        description = "One save made since a cancelled save: when, and the record it created",
        requiredProperties = {"savedAt", "resource"})
record LaterSave(
        @Schema(description = "When the save was made") Instant savedAt,

        @Schema(
                types = {"object", "null"},
                description = "The created record, when you may read it; fetch it from its href")
        OperationView.Resource resource) {

    /** No record id or path: the resource is masked (Spring's body logger prints this at DEBUG and TRACE). */
    @Override
    public String toString() {
        return "LaterSave[savedAt=" + savedAt + ", resource=" + (resource == null ? "null" : "******") + "]";
    }
}
