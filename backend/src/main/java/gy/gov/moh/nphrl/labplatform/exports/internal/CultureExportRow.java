package gy.gov.moh.nphrl.labplatform.exports.internal;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * One exported culture (plan S3b.12): exactly the fields of {@link CultureColumn}. No patient code, accession number,
 * patient key, result id, user, free text, other-specimen site, age band or region exists in this type, so none can
 * reach a file.
 *
 * @param row row number in this file, from 1
 * @param facilityCode the sample's facility code, or null when the sample names none
 * @param facilityName the facility's name as {@code Facilities} lists it, or null when the sample names none
 * @param specimen the specimen group: {@code BLOOD}, {@code URINE} or {@code OTHER}
 * @param category the culture result code
 * @param receivedAt sample receipt time
 * @param enteredAt when the result was entered
 * @param sex patient sex code
 * @param isolates the culture's isolates in position order, at most {@value CultureColumn#MAX_ISOLATES}
 * @param synthetic true when the result, its sample and its patient are synthetic
 */
record CultureExportRow(
        long row,
        String facilityCode,
        String facilityName,
        String specimen,
        String category,
        Instant receivedAt,
        Instant enteredAt,
        String sex,
        List<Isolate> isolates,
        boolean synthetic) {

    CultureExportRow {
        Objects.requireNonNull(specimen, "specimen");
        Objects.requireNonNull(receivedAt, "receivedAt");
        isolates = List.copyOf(isolates);
        if (isolates.size() > CultureColumn.MAX_ISOLATES) {
            // Fixed text, no identifier: the export fails (500) and nothing is written.
            throw new IllegalStateException("A culture has more isolates than the form allows.");
        }
    }

    /** The isolate at {@code position} (1 to 3), or null when the culture has none there. */
    Isolate isolate(int position) {
        return position <= isolates.size() ? isolates.get(position - 1) : null;
    }

    /**
     * One isolate.
     *
     * @param organism the organism's name in the result's own form version, or its stored code when that version's list
     *     does not have it
     * @param screenComplete whether the resistance screen was complete
     * @param phenotypes the stored phenotype codes, in stored order
     */
    record Isolate(String organism, boolean screenComplete, List<String> phenotypes) {

        Isolate {
            Objects.requireNonNull(organism, "organism");
            phenotypes = List.copyOf(phenotypes);
        }

        /** The phenotype codes separated by semicolons; empty when none was detected or the screen is not complete. */
        String phenotypesText() {
            return screenComplete ? String.join(";", phenotypes) : "";
        }
    }
}
