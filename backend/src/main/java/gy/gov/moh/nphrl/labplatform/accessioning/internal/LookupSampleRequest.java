package gy.gov.moh.nphrl.labplatform.accessioning.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * Body of {@code POST /api/v1/samples/lookup} (D37: the accession number travels in the body, never in a URL path or
 * query string, which proxies and access logs record). Messages are fixed texts; {@link #toString()} leaves the
 * accession number out.
 */
@Schema(
        name = "LookupSampleRequest",
        description = "The accession number of the sample to find",
        requiredProperties = {"accessionNo"})
record LookupSampleRequest(
        @Schema(description = "Accession number NPHRL-YYMMDD-NNNN", pattern = "^NPHRL-[0-9]{6}-[0-9]{4}$")
        @NotNull(message = "is required")
        @Pattern(regexp = "NPHRL-[0-9]{6}-[0-9]{4}", message = "must look like NPHRL-YYMMDD-NNNN")
        String accessionNo) {

    @Override
    public String toString() {
        return "LookupSampleRequest[accessionNo=******]";
    }
}
