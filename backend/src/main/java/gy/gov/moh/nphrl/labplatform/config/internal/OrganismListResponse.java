package gy.gov.moh.nphrl.labplatform.config.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Objects;

/**
 * The answer of {@code GET /api/v1/config/organisms} (main-application plan, stage 6, step M6.9): the organisms of the
 * current organisms release, in the release's order, each with its group as the same release gives it, and the release
 * number and whether the list is confirmed. Plain reference data: no mapping to an outside code system is exposed, and
 * nothing here ranks anything.
 *
 * @param release the current organisms release's number; null only while none is stored
 * @param confirmed false for a provisional list; null only while no release is stored
 * @param organisms every organism of the current release, active and retired, in the release's order
 */
@Schema(
        name = "OrganismReferenceList",
        description = "The organism reference list of the current organisms release, in the release's order",
        requiredProperties = {"release", "confirmed", "organisms"})
record OrganismListResponse(
        @Schema(
                types = {"integer", "null"},
                description = "The current organisms release's number; null only while no release is stored")
        Integer release,

        @Schema(
                types = {"boolean", "null"},
                description = "false: a provisional list, not yet confirmed; null only while no release is stored")
        Boolean confirmed,

        @Schema(description = "Every organism of the current release, active or not, in the release's order")
        List<OrganismResponse> organisms) {

    OrganismListResponse {
        organisms = List.copyOf(organisms);
    }

    /** One organism of the reference list. */
    @Schema(
            name = "OrganismReference",
            description = "One organism of the reference list",
            requiredProperties = {"code", "name", "group", "kind", "gram", "active", "replacedBy"})
    record OrganismResponse(
            @Schema(description = "Organism code, e.g. ESCHERICHIA_COLI")
            String code,

            @Schema(description = "Display name, e.g. Escherichia coli")
            String name,

            @Schema(description = "The organism's group, as the current release gives it")
            OrganismGroupResponse group,

            @Schema(
                    description = "What the code stands for: one species, several species reported as one, or an"
                            + " organism not on the list",
                    allowableValues = {"SPECIES", "SPECIES_GROUP", "CATCH_ALL"})
            String kind,

            @Schema(
                    description = "The Gram reaction",
                    allowableValues = {"NEGATIVE", "POSITIVE", "YEAST", "OTHER"})
            String gram,

            @Schema(description = "false: retired by a later release; older results may still name it")
            boolean active,

            @Schema(
                    types = {"string", "null"},
                    description = "The code that replaces it after a change of name; null when none")
            String replacedBy) {

        OrganismResponse {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(group, "group");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(gram, "gram");
        }
    }

    /** An organism group, with its caption as runs of text. */
    @Schema(
            name = "OrganismGroupReference",
            description = "An organism group, with its caption as runs of text",
            requiredProperties = {"code", "labelParts", "active"})
    record OrganismGroupResponse(
            @Schema(description = "Organism group code, e.g. ENTEROBACTERALES")
            String code,

            @Schema(description = "The caption as runs of text, each saying whether it is set in italics")
            List<LabelPartResponse> labelParts,

            @Schema(description = "false: retired by a later release")
            boolean active) {

        OrganismGroupResponse {
            Objects.requireNonNull(code, "code");
            labelParts = List.copyOf(labelParts);
        }
    }

    /** One run of a caption. */
    @Schema(
            name = "ReferenceLabelPart",
            description = "One run of a caption: its text and whether it is set in italics",
            requiredProperties = {"text", "italic"})
    record LabelPartResponse(
            @Schema(description = "The run's text") String text,

            @Schema(description = "true: set in italics (organism names)")
            boolean italic) {

        LabelPartResponse {
            Objects.requireNonNull(text, "text");
        }
    }
}
