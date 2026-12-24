package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.Facilities;
import gy.gov.moh.nphrl.labplatform.shared.ApiDocs;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /api/v1/facilities} (plan S3b.2): the facilities that send samples, for the registration form and for
 * displaying a sample's facility. Reference data, not department-owned and without patient data, so any signed-in
 * user may read it.
 */
@RestController
@RequestMapping("/api/v1/facilities")
@Tag(name = "config", description = "Departments, their tests and result forms")
class FacilityController {

    static final String INCLUDE_INACTIVE = "inactive";
    static final String INCLUDE_INVALID = "must be inactive, or left out";

    private final Facilities facilities;

    FacilityController(Facilities facilities) {
        this.facilities = facilities;
    }

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    @Operation(
            operationId = "listFacilities",
            summary = "Facilities",
            description = "The facilities that send samples, ordered by name: the active ones (offered at sample"
                    + " registration), or with include=inactive also those no longer offered, which older samples may"
                    + " still name. Send a facility's code when registering a sample. Illustrative list until the head"
                    + " of Microbiology supplies the laboratory's facility list.")
    @ApiResponse(responseCode = "200", description = "The facilities")
    @ApiResponse(
            responseCode = "400",
            description = "include is something other than inactive",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.VALIDATION_PROBLEM)))
    List<FacilityResponse> listFacilities(
            @Parameter(
                            description = "inactive: also list the facilities no longer offered",
                            schema = @Schema(allowableValues = {INCLUDE_INACTIVE}))
                    @RequestParam(name = "include", required = false)
                    String include) {
        if (include != null && !include.equals(INCLUDE_INACTIVE)) {
            throw Problems.invalid("include", INCLUDE_INVALID);
        }
        return facilities.list(include != null).stream()
                .map(FacilityResponse::of)
                .toList();
    }

    /** One facility. */
    @Schema(
            name = "Facility",
            description = "A facility that sends samples",
            requiredProperties = {"code", "name", "region", "active"})
    record FacilityResponse(
            @Schema(description = "Facility code, e.g. NARH: send it when registering a sample")
            String code,

            @Schema(description = "Display name") String name,

            @Schema(description = "Guyana administrative region of the facility", minimum = "1", maximum = "10")
            int region,

            @Schema(description = "false: no longer offered at registration; older samples still show it")
            boolean active) {

        static FacilityResponse of(Facilities.Facility facility) {
            return new FacilityResponse(facility.code(), facility.name(), facility.region(), facility.active());
        }
    }
}
