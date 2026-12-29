package gy.gov.moh.nphrl.labplatform.seed.internal;

import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Patient;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Result;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The generated Microbiology patients, samples, culture results and isolates (plan S3b.8), in insert order, exactly as
 * {@link SeedJdbc} writes them. Every row is synthetic. Holds patient codes and accession numbers: never log the rows,
 * only their counts.
 *
 * @param patients coded patients of the Microbiology samples (none of them has a sample in another department)
 * @param samples one culture per sample, each from an active facility
 * @param results one culture result per sample ({@code micro/culture}, interpretation = category)
 * @param isolates the isolates of the cultures with {@code ORGANISM_ISOLATED}, as result entry copies them (S3b.4)
 * @param susceptibilities the isolates' susceptibility results (S3b.13), one row per isolate and antibiotic with a
 *     letter, in isolate order and, within an isolate, in panel order; the same letters as the culture's
 *     {@code attributes} ({@code isolates[n].susceptibility}), as result entry copies them
 * @param planted ids of the cultures of the planted stories, in generation order (for tests; not a column)
 * @param letterTests the letters tests (main-application plan, stage 7, M7.3): one {@code ast_test} row per isolate
 *     with at least one letter, in isolate order; each letter is also written as an {@code ast_result} row with its
 *     own id
 */
record MicroSeedData(
        List<Patient> patients,
        List<MicroSample> samples,
        List<Result> results,
        List<Isolate> isolates,
        List<Susceptibility> susceptibilities,
        List<UUID> planted,
        List<LetterTest> letterTests) {

    MicroSeedData {
        patients = List.copyOf(patients);
        samples = List.copyOf(samples);
        results = List.copyOf(results);
        isolates = List.copyOf(isolates);
        susceptibilities = List.copyOf(susceptibilities);
        planted = List.copyOf(planted);
        letterTests = List.copyOf(letterTests);
    }

    /** Data without letters tests (every construction before stage 7's M7.3; only the generator's data has them). */
    MicroSeedData(
            List<Patient> patients,
            List<MicroSample> samples,
            List<Result> results,
            List<Isolate> isolates,
            List<Susceptibility> susceptibilities,
            List<UUID> planted) {
        this(patients, samples, results, isolates, susceptibilities, planted, List.of());
    }

    /** The lists' sizes only: the rows hold patient codes and accession numbers (register item 143). */
    @Override
    public String toString() {
        return "MicroSeedData[patients=" + patients.size() + ", samples=" + samples.size() + ", results="
                + results.size() + ", isolates=" + isolates.size() + ", susceptibilities=" + susceptibilities.size()
                + ", planted=" + planted.size() + ", letterTests=" + letterTests.size() + "]";
    }

    /**
     * A Microbiology {@code sample} row; {@code created_at} is {@code receivedAt} (registered on receipt).
     *
     * @param facilityCode the sending facility's code (for tests; the column is {@code facilityId})
     * @param facilityId the sending facility (always an active one)
     * @param priority {@code ROUTINE} or {@code URGENT}
     * @param day seed day number, 0-179 (not a column)
     */
    record MicroSample(
            UUID id,
            String accessionNo,
            UUID patientId,
            String facilityCode,
            UUID facilityId,
            Instant collectedAt,
            Instant receivedAt,
            String priority,
            int day) {

        /** The row's id only, never the accession number (register item 143). */
        @Override
        public String toString() {
            return "MicroSample[id=" + id + "]";
        }
    }

    /**
     * A {@code result_isolate} row of the Microbiology department, as result entry writes it from the culture's
     * {@code isolates} (S3b.4).
     *
     * @param position 1 to 3, in the order of the culture's isolates
     * @param phenotypes in the form's order; empty when none was detected or the screen is not complete
     */
    record Isolate(
            UUID id, UUID resultId, int position, String organism, boolean screenComplete, List<String> phenotypes) {

        Isolate {
            phenotypes = List.copyOf(phenotypes);
        }
    }

    /**
     * A {@code result_isolate_susceptibility} row of the Microbiology department (S3b.13): one antibiotic's letter on
     * one isolate, as result entry writes it from the isolate's {@code susceptibility} object; from stage 7's M7.3 also
     * an {@code ast_result} row with the same id, under the isolate's {@link LetterTest}.
     *
     * @param antibioticCode a code of the isolate's panel, never one excluded for its organism
     * @param interpretation {@code S}, {@code I} or {@code R}, as recorded
     */
    record Susceptibility(UUID id, UUID isolateId, String antibioticCode, String interpretation) {}

    /**
     * The letters test of one isolate (main-application plan, stage 7, M7.3): an {@code ast_test} row with source
     * {@code FORM_LETTERS}, written after the isolate's letters; its setting, entry time and user are read by SQL.
     *
     * @param id from the generator's stream of letters-test ids ({@code micro/ids/ast-tests}), never an existing stream
     */
    record LetterTest(UUID id, UUID isolateId) {}
}
