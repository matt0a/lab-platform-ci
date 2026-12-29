package gy.gov.moh.nphrl.labplatform.imports.corpus;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * The synthetic samples the corpus's rows name (plan section 5c, step S5.2): accession numbers in the platform's format
 * ({@code NPHRL-YYMMDD-NNNN}, the date part being the Guyana day of receipt), synthetic patient codes ({@code P-} and
 * six characters of the platform's alphabet), the patient's sex and the receipt time in Guyana local time. A later
 * step registers them before it uploads a file. No file of the corpus holds a patient code: the profiles have no
 * patient column.
 */
public final class CorpusSamples {

    /** No release time of a valid row is later than this (Guyana local time). */
    public static final LocalDateTime LATEST_RELEASE = LocalDateTime.of(2026, 11, 30, 23, 59);

    /** One synthetic sample. Its {@code toString} names only its department. */
    public record Sample(
            String department, String accessionNo, String patientCode, String sex, LocalDateTime receivedAt) {

        @Override
        public String toString() {
            return "Sample[" + department + "]";
        }
    }

    /** Twelve Haematology / Chemistry samples, received 23 to 27 November 2026. */
    public static final List<Sample> HAEM_CHEM = List.of(
            haemChem("NPHRL-261123-0101", "P-7F3K9Q", "F", "2026-11-23T08:10"),
            haemChem("NPHRL-261123-0102", "P-2D8M4R", "M", "2026-11-23T08:40"),
            haemChem("NPHRL-261123-0103", "P-9C2H7T", "F", "2026-11-23T09:15"),
            haemChem("NPHRL-261124-0104", "P-4K7P3W", "M", "2026-11-24T08:05"),
            haemChem("NPHRL-261124-0105", "P-6B9E2X", "F", "2026-11-24T10:20"),
            haemChem("NPHRL-261124-0106", "P-3G5J8Y", "M", "2026-11-24T11:00"),
            haemChem("NPHRL-261125-0107", "P-8A4N6Z", "F", "2026-11-25T08:30"),
            haemChem("NPHRL-261125-0108", "P-5H2R9C", "M", "2026-11-25T09:45"),
            haemChem("NPHRL-261126-0109", "P-2M6T4D", "F", "2026-11-26T08:20"),
            haemChem("NPHRL-261126-0110", "P-7Q3W8E", "M", "2026-11-26T13:10"),
            haemChem("NPHRL-261127-0111", "P-9X5B2F", "F", "2026-11-27T08:00"),
            haemChem("NPHRL-261127-0112", "P-4Y8C7G", "M", "2026-11-27T09:30"));

    /** Twelve Serology samples, received 23 to 27 November 2026. */
    public static final List<Sample> SEROLOGY = List.of(
            serology("NPHRL-261123-0201", "P-3Z6D9H", "F", "2026-11-23T08:20"),
            serology("NPHRL-261123-0202", "P-8E2F5J", "M", "2026-11-23T09:00"),
            serology("NPHRL-261123-0203", "P-5G7H3K", "F", "2026-11-23T10:30"),
            serology("NPHRL-261124-0204", "P-2J4K8M", "M", "2026-11-24T08:15"),
            serology("NPHRL-261124-0205", "P-6N9P2Q", "F", "2026-11-24T09:40"),
            serology("NPHRL-261124-0206", "P-9R3S6T", "M", "2026-11-24T11:20"),
            serology("NPHRL-261125-0207", "P-4T8U2V", "F", "2026-11-25T08:45"),
            serology("NPHRL-261125-0208", "P-7V2W9X", "M", "2026-11-25T10:05"),
            serology("NPHRL-261126-0209", "P-3W5X7Y", "F", "2026-11-26T08:35"),
            serology("NPHRL-261126-0210", "P-8Y4Z3A", "M", "2026-11-26T09:50"),
            serology("NPHRL-261127-0211", "P-5A9B6C", "F", "2026-11-27T08:25"),
            serology("NPHRL-261127-0212", "P-2C3D8E", "M", "2026-11-27T10:15"));

    private CorpusSamples() {}

    /** The department's samples. */
    public static List<Sample> of(String department) {
        return switch (department) {
            case SyntheticFiles.HAEM_CHEM -> HAEM_CHEM;
            case SyntheticFiles.SEROLOGY -> SEROLOGY;
            default -> List.of();
        };
    }

    /** The department's sample with this accession number, if any. */
    public static Optional<Sample> find(String department, String accessionNo) {
        return of(department).stream()
                .filter(sample -> sample.accessionNo().equals(accessionNo))
                .findFirst();
    }

    /** Haematology / Chemistry sample {@code n} (1 to 12). */
    static Sample h(int n) {
        return HAEM_CHEM.get(n - 1);
    }

    /** Serology sample {@code n} (1 to 12). */
    static Sample s(int n) {
        return SEROLOGY.get(n - 1);
    }

    private static Sample haemChem(String accessionNo, String patientCode, String sex, String receivedAt) {
        return new Sample(SyntheticFiles.HAEM_CHEM, accessionNo, patientCode, sex, LocalDateTime.parse(receivedAt));
    }

    private static Sample serology(String accessionNo, String patientCode, String sex, String receivedAt) {
        return new Sample(SyntheticFiles.SEROLOGY, accessionNo, patientCode, sex, LocalDateTime.parse(receivedAt));
    }
}
