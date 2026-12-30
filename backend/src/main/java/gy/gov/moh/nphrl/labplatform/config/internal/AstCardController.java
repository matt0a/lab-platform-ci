package gy.gov.moh.nphrl.labplatform.config.internal;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /api/v1/config/ast-cards} (main-application plan, stage 6, step M6.9): the susceptibility cards as the
 * current cards release gives them, with the release number and whether it is confirmed. No card release ships in
 * stage 6 (finding 11), so until one is stored the answer is {@code {"release": null, "confirmed": null, "cards": []}}.
 * Reference data, not department-owned and without patient data, so any signed-in user may read it. The operation takes
 * no parameter (finding 12): the order is the release's, and a card's entries come in the card's printed order.
 *
 * <p>Plain reference data (D51, D71, D73, D75): it says what a card tests and in which order the card prints it; it
 * ranks nothing and gives no advice. No mapping to an outside code system is exposed.
 */
@RestController
@RequestMapping("/api/v1/config/ast-cards")
@Tag(name = "config", description = "Departments, their tests and result forms")
class AstCardController {

    private final ReferenceListService lists;

    AstCardController(ReferenceListService lists) {
        this.lists = lists;
    }

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    @Operation(
            operationId = "listAstCards",
            summary = "Susceptibility cards",
            description = "The susceptibility cards of the current cards release, in the release's order: each card's"
                    + " code, name, the organism groups it serves and its entries (antibiotics and screening tests)"
                    + " in the card's own printed order, with the entries that count for urine isolates only marked;"
                    + " and the release's number and whether it is confirmed. The order is the card's printed order"
                    + " and ranks nothing. While no card release is stored the list is empty and the release number"
                    + " and confirmed are null.")
    @ApiResponse(responseCode = "200", description = "The susceptibility cards")
    AstCardListResponse listAstCards() {
        return lists.cards();
    }
}
