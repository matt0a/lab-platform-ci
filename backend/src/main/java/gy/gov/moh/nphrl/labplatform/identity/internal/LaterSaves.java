package gy.gov.moh.nphrl.labplatform.identity.internal;

import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * What the caller has saved since a cancelled save (main-application plan M1.6a, D166): their completed saves of the
 * same department and kind, issued at or after it, oldest first. Metadata only: no key, no status, no payload and no
 * identifier of a patient or sample.
 *
 * @param saves at most five ({@code OperationService.LATER_SAVES_SHOWN}), oldest first
 * @param more true when there are more than those shown
 */
@Schema(
        name = "LaterSaves",
        description = "Your saves of the same kind in the same department since a cancelled save was started, oldest"
                + " first, at most five. Evidence to compare with, not a verdict: unrelated saves can be among them.",
        requiredProperties = {"saves", "more"})
record LaterSaves(
        @ArraySchema(arraySchema = @Schema(description = "At most five, oldest first"))
        List<LaterSave> saves,

        @Schema(description = "True when more saves were made since then than the five shown")
        boolean more) {

    LaterSaves {
        saves = List.copyOf(saves);
    }

    /** The count and {@code more} only: no record id or path (Spring's body logger prints this at DEBUG and TRACE). */
    @Override
    public String toString() {
        return "LaterSaves[saves=" + saves.size() + ", more=" + more + "]";
    }
}
