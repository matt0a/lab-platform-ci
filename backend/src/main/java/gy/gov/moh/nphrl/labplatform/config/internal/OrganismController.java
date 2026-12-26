package gy.gov.moh.nphrl.labplatform.config.internal;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /api/v1/config/organisms} (main-application plan, stage 6, step M6.9): the organism reference list as its
 * current release gives it, with the release number and whether it is confirmed. Reference data, not department-owned
 * and without patient data, so any signed-in user may read it, like the antibiotic and facility lists. The operation
 * takes no parameter (finding 12): the order is the release's. No mapping to an outside code system is exposed.
 */
@RestController
@RequestMapping("/api/v1/config/organisms")
@Tag(name = "config", description = "Departments, their tests and result forms")
class OrganismController {

    private final ReferenceListService lists;

    OrganismController(ReferenceListService lists) {
        this.lists = lists;
    }

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    @Operation(
            operationId = "listOrganisms",
            summary = "Organism reference list",
            description = "The organism reference list of the current organisms release: every organism's code,"
                    + " name, group (with its caption as runs of text), kind and Gram reaction, active or not (older"
                    + " results may name one that is no longer active), in the release's order; and the release's"
                    + " number and whether it is confirmed. Illustrative list until the head of Microbiology supplies"
                    + " the organisms the laboratory identifies.")
    @ApiResponse(responseCode = "200", description = "The organism reference list")
    OrganismListResponse listOrganisms() {
        return lists.organisms();
    }
}
