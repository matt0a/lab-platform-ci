package gy.gov.moh.nphrl.labplatform.seed.internal;

import gy.gov.moh.nphrl.labplatform.results.ResultFlag;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * The generated patients, samples and results (plan S1.9), in insert order, exactly as {@link SeedJdbc} writes them.
 * Every row is synthetic. Holds patient codes and accession numbers: never log the rows, only their counts.
 */
record ClinicalSeedData(List<Patient> patients, List<Sample> samples, List<Result> results) {

    ClinicalSeedData {
        patients = List.copyOf(patients);
        samples = List.copyOf(samples);
        results = List.copyOf(results);
    }

    /** The lists' sizes only: the rows hold patient codes and accession numbers (register item 143). */
    @Override
    public String toString() {
        return "ClinicalSeedData[patients=" + patients.size() + ", samples=" + samples.size() + ", results="
                + results.size() + "]";
    }

    /**
     * A coded {@code patient} row: no identifiers, only sex, age band and region.
     *
     * @param createdAt when the patient's first sample was received
     */
    record Patient(UUID id, String patientCode, String sex, String ageBand, int region, Instant createdAt) {

        /** The row's id only, never the patient code (register item 143). */
        @Override
        public String toString() {
            return "Patient[id=" + id + "]";
        }
    }

    /**
     * A {@code sample} row; {@code created_at} is {@code receivedAt} (registered on receipt).
     *
     * @param priority {@code ROUTINE} or {@code URGENT}
     * @param day seed day number, 0-179 (not a column)
     */
    record Sample(
            UUID id,
            String accessionNo,
            UUID patientId,
            UUID departmentId,
            Instant collectedAt,
            Instant receivedAt,
            String priority,
            int day) {

        /** The row's id only, never the accession number (register item 143). */
        @Override
        public String toString() {
            return "Sample[id=" + id + "]";
        }
    }

    /**
     * A {@code result} row, entered by the department's data-entry login with status {@code ENTERED}.
     *
     * @param testCode for tests only (the column is {@code testDefinitionId})
     * @param formVersion the version of {@code formSchemaId}, for tests only
     * @param valueNumeric the form's value field, as result entry copies it (S1.8)
     * @param interpretation the form's interpretation field, as result entry copies it (S1.8)
     * @param flags from {@link ResultFlag#of}, in declaration order
     * @param attributes the result form's fields, read with exact decimals (as the jsonb column returns them)
     * @param releasedAt null while unreleased
     * @param day seed day number of the sample, 0-179 (not a column)
     */
    record Result(
            UUID id,
            UUID sampleId,
            UUID departmentId,
            UUID testDefinitionId,
            UUID formSchemaId,
            String testCode,
            int formVersion,
            Instant receivedAt,
            BigDecimal valueNumeric,
            String interpretation,
            List<ResultFlag> flags,
            JsonNode attributes,
            Instant enteredAt,
            Instant releasedAt,
            int day) {

        Result {
            flags = List.copyOf(flags);
        }
    }
}
