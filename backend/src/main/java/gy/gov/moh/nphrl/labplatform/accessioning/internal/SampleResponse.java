package gy.gov.moh.nphrl.labplatform.accessioning.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

/** A registered sample with its coded patient. {@link #toString()} leaves out the identifiers. */
@Schema(
        name = "Sample",
        description = "A registered sample with its coded patient",
        requiredProperties = {
            "id",
            "accessionNo",
            "department",
            "patientCode",
            "sex",
            "ageBand",
            "region",
            "collectedAt",
            "receivedAt",
            "priority",
            "facility",
            "createdAt"
        })
record SampleResponse(
        UUID id,

        @Schema(description = "Accession number NPHRL-YYMMDD-NNNN")
        String accessionNo,

        @Schema(description = "Department code") String department,

        @Schema(description = "Coded patient, e.g. P-7F3K9Q")
        String patientCode,

        @Schema(allowableValues = {"F", "M", "U"}) String sex,

        @Schema(description = "Age band in years, e.g. 25-34")
        String ageBand,

        @Schema(minimum = "1", maximum = "10") int region,

        @Schema(
                types = {"string", "null"},
                format = "date-time")
        Instant collectedAt,

        Instant receivedAt,
        @Schema(allowableValues = {"ROUTINE", "URGENT"}) String priority,

        @Schema(
                types = {"object", "null"},
                description = "The facility that sent the sample, or null when none was recorded. Shown even after the"
                        + " facility is no longer offered")
        SampleFacility facility,

        @Schema(description = "When the sample was registered")
        Instant createdAt) {

    /**
     * The facility of a sample: code and display name (S3b.2).
     *
     * @param code facility code, e.g. NARH
     * @param name display name
     */
    @Schema(
            name = "SampleFacility",
            description = "The facility that sent a sample",
            requiredProperties = {"code", "name"})
    record SampleFacility(
            @Schema(description = "Facility code, e.g. NARH")
            String code,

            @Schema(description = "Display name") String name) {}

    static SampleResponse of(Sample sample, Patient patient, String departmentCode, SampleFacility facility) {
        return new SampleResponse(
                sample.getId(),
                sample.getAccessionNo(),
                departmentCode,
                patient.getPatientCode(),
                patient.getSex().name(),
                patient.getAgeBand().code(),
                patient.getRegion(),
                sample.getCollectedAt(),
                sample.getReceivedAt(),
                sample.getPriority().name(),
                facility,
                sample.getCreatedAt());
    }

    @Override
    public String toString() {
        return "SampleResponse[id=" + id + ", department=" + department + "]";
    }
}
