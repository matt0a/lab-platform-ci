package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.Antibiotics;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /api/v1/config/antibiotics} (plan S3b.13, U2 review): the antibiotic reference list, so a culture's result
 * page can show the reference name of any stored antibiotic code, including one the current culture form no longer
 * has. Read from {@link Antibiotics} (the loaded {@code antibiotics.json}), never from a form version's titles.
 * Reference data, not department-owned and without patient data, so any signed-in user may read it, like the
 * facilities list; the same names are in the culture form schema.
 *
 * <p>Plain reference data (D51, D71, D75): the fixed order is the file's, by class, and does not depend on any figure.
 */
@RestController
@RequestMapping("/api/v1/config/antibiotics")
@Tag(name = "config", description = "Departments, their tests and result forms")
class AntibioticController {

    private final Antibiotics antibiotics;

    AntibioticController(Antibiotics antibiotics) {
        this.antibiotics = antibiotics;
    }

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    @Operation(
            operationId = "listAntibiotics",
            summary = "Antibiotic reference list",
            description = "The antibiotic reference list: every antibiotic's code, reference name and WHO AWaRe group,"
                    + " active or not (older culture results may name one that is no longer active). A reference"
                    + " list in a fixed order by class, never by any figure. It ranks nothing."
                    + " Illustrative list until the head of Microbiology supplies NPHRL's panels.")
    @ApiResponse(responseCode = "200", description = "The antibiotic reference list")
    AntibioticListResponse listAntibiotics() {
        return new AntibioticListResponse(
                antibiotics.awareEdition(),
                antibiotics.list().stream().map(AntibioticResponse::of).toList());
    }

    /** The reference list and the AWaRe edition its groups come from. */
    @Schema(
            name = "AntibioticReferenceList",
            description = "The antibiotic reference list, in its fixed order by class; the order ranks nothing",
            requiredProperties = {"edition", "antibiotics"})
    record AntibioticListResponse(
            @Schema(description = "The WHO AWaRe edition the groups come from, e.g. WHO AWaRe classification, 2025")
            String edition,

            @Schema(description = "Every antibiotic, active or not, in the list's fixed order by class")
            List<AntibioticResponse> antibiotics) {

        AntibioticListResponse {
            antibiotics = List.copyOf(antibiotics);
        }
    }

    /** One antibiotic of the reference list. */
    @Schema(
            name = "AntibioticReference",
            description = "One antibiotic of the reference list",
            requiredProperties = {"code", "name", "awareGroup", "active"})
    record AntibioticResponse(
            @Schema(description = "Antibiotic code (the WHONET code), e.g. CIP")
            String code,

            @Schema(description = "Reference name, e.g. Ciprofloxacin")
            String name,

            @Schema(
                    description = "The WHO AWaRe group, shown as a plain label",
                    allowableValues = {"ACCESS", "WATCH", "RESERVE"})
            String awareGroup,

            @Schema(description = "false: no longer used by the current culture form; older results may still name it")
            boolean active) {

        static AntibioticResponse of(Antibiotics.Antibiotic antibiotic) {
            return new AntibioticResponse(
                    antibiotic.code(), antibiotic.name(), antibiotic.awareGroup(), antibiotic.active());
        }
    }
}
