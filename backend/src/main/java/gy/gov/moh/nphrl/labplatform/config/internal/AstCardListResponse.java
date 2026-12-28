package gy.gov.moh.nphrl.labplatform.config.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Objects;

/**
 * The answer of {@code GET /api/v1/config/ast-cards} (main-application plan, stage 6, step M6.9): the susceptibility
 * cards of the current cards release, in the release's order, each with the organism groups it serves and its entries
 * in the card's own printed order, and the release number and whether the list is confirmed. Before any card release
 * is stored (the case throughout stage 6) it is {@code {"release": null, "confirmed": null, "cards": []}}.
 *
 * <p>Plain reference data (D51, D71, D73, D75): what a card tests, in its printed order. Nothing here sorts by a figure,
 * ranks antibiotics, names one as a choice or gives advice, and no mapping to an outside code system is exposed.
 *
 * @param release the current cards release's number; null while none is stored
 * @param confirmed false for a provisional list; null while no release is stored
 * @param cards every card of the current release, active and retired, in the release's order; empty with no release
 */
@Schema(
        name = "AstCardReferenceList",
        description = "The susceptibility cards of the current cards release, in the release's order; empty, with a"
                + " null release, while no card release is stored",
        requiredProperties = {"release", "confirmed", "cards"})
record AstCardListResponse(
        @Schema(
                types = {"integer", "null"},
                description = "The current cards release's number; null while no card release is stored")
        Integer release,

        @Schema(
                types = {"boolean", "null"},
                description = "false: a provisional list, not yet confirmed; null while no card release is stored")
        Boolean confirmed,

        @Schema(description = "Every card of the current release, active or not, in the release's order")
        List<AstCardResponse> cards) {

    AstCardListResponse {
        cards = List.copyOf(cards);
    }

    /** The answer while no card release is stored. */
    static AstCardListResponse noRelease() {
        return new AstCardListResponse(null, null, List.of());
    }

    /** One card. */
    @Schema(
            name = "AstCardReference",
            description = "One susceptibility card",
            requiredProperties = {"code", "name", "active", "groups", "entries"})
    record AstCardResponse(
            @Schema(description = "Card code, e.g. AST_N401")
            String code,

            @Schema(description = "Display name") String name,

            @Schema(description = "false: retired by a later release; older results may still name it")
            boolean active,

            @Schema(description = "The organism group codes the card serves in the current release, ordered by code")
            List<String> groups,

            @Schema(description = "What the card tests, in the card's own printed order")
            List<AstCardEntryResponse> entries) {

        AstCardResponse {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(name, "name");
            groups = List.copyOf(groups);
            entries = List.copyOf(entries);
        }
    }

    /** One entry of a card: an antibiotic it tests or a screening test. */
    @Schema(
            name = "AstCardEntryReference",
            description = "One entry of a card: an antibiotic it tests, or a screening test",
            requiredProperties = {"position", "kind", "antibioticCode", "screenTestCode", "urineOnly"})
    record AstCardEntryResponse(
            @Schema(description = "Its place in the card's printed order, from 1", minimum = "1")
            int position,

            @Schema(
                    description = "An antibiotic or a screening test",
                    allowableValues = {"ANTIBIOTIC", "SCREEN"})
            String kind,

            @Schema(
                    types = {"string", "null"},
                    description = "The antibiotic code of an ANTIBIOTIC entry; null for a screen")
            String antibioticCode,

            @Schema(
                    types = {"string", "null"},
                    description = "The screening test code of a SCREEN entry; null for an antibiotic")
            String screenTestCode,

            @Schema(description = "true: the antibiotic entry counts for urine isolates only; false for a screen")
            boolean urineOnly) {

        AstCardEntryResponse {
            Objects.requireNonNull(kind, "kind");
        }
    }
}
