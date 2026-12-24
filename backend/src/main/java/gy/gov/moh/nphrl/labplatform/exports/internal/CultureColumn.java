package gy.gov.moh.nphrl.labplatform.exports.internal;

import java.util.List;

/**
 * The explicit column allow-list of the Microbiology culture export (plan S3b.12), in file order: the CSV header, the
 * Excel <i>Data</i> sheet and the <i>Columns</i> sheet all come from here. One row per culture. Only these de-identified
 * fields ever leave the database ({@link ExportJdbc#CULTURE_ROWS} selects nothing else): never a patient code, an
 * accession number, a patient key, a row id, a user, free text, the other-specimen site, the age band or the region.
 *
 * <p>Figures only (D51): no column names, ranks or recommends an antibiotic, and there is no per-antibiotic field. The
 * phenotype cells hold the stored codes; the <i>Columns</i> sheet says what each code means
 * ({@link #PHENOTYPE_MEANINGS}).
 *
 * <p>Changing this list changes the files sent outside NPHRL: a reviewed change.
 */
enum CultureColumn {
    ROW("Row", "Row number in this file (replaces the accession number; not stable between exports)", "whole number"),
    FACILITY_CODE(
            "Facility code", "Code of the facility that sent the sample; empty when the sample names none", "code"),
    FACILITY("Facility", "Name of the facility that sent the sample, as the platform lists it", "text"),
    SPECIMEN("Specimen", "Specimen group: BLOOD, URINE or OTHER (every other specimen)", "code"),
    CULTURE_RESULT(
            "Culture result",
            "The recorded culture result: NO_GROWTH, NO_SIGNIFICANT_GROWTH, MIXED_GROWTH, CONTAMINATED,"
                    + " ORGANISM_ISOLATED or REJECTED (see the codes below)",
            "code"),
    RECEIVED_AT(
            "Received",
            "When the sample was received at the laboratory; decides which period a culture belongs to",
            ExportColumn.Formats.TIME_FORMAT),
    ENTERED_AT("Entered", "When the culture result was entered (entry is release)", ExportColumn.Formats.TIME_FORMAT),
    SEX("Sex", "Sex of the patient: F, M or U (unknown)", "code"),
    ISOLATE_1_ORGANISM("Isolate 1 organism", Texts.organism(1), "text"),
    ISOLATE_1_SCREEN("Isolate 1 screen complete", Texts.screen(1), Texts.SCREEN_FORMAT),
    ISOLATE_1_PHENOTYPES("Isolate 1 phenotypes", Texts.phenotypes(1), "codes"),
    ISOLATE_2_ORGANISM("Isolate 2 organism", Texts.organism(2), "text"),
    ISOLATE_2_SCREEN("Isolate 2 screen complete", Texts.screen(2), Texts.SCREEN_FORMAT),
    ISOLATE_2_PHENOTYPES("Isolate 2 phenotypes", Texts.phenotypes(2), "codes"),
    ISOLATE_3_ORGANISM("Isolate 3 organism", Texts.organism(3), "text"),
    ISOLATE_3_SCREEN("Isolate 3 screen complete", Texts.screen(3), Texts.SCREEN_FORMAT),
    ISOLATE_3_PHENOTYPES("Isolate 3 phenotypes", Texts.phenotypes(3), "codes"),
    SYNTHETIC("Synthetic", "true for generated demonstration data (every MVP record)", "true or false");

    /** Isolates per culture: the culture form allows at most three. */
    static final int MAX_ISOLATES = 3;

    /**
     * What each culture result code means, in the culture form's own words ({@code x-enum-labels} of
     * {@code culture.v2.schema.json}, the Microbiology bench worksheets' wording since S3.13 U2), for the
     * <i>Columns</i> sheet.
     */
    static final List<CodeMeaning> CATEGORY_MEANINGS = List.of(
            new CodeMeaning("NO_GROWTH", "No growth"),
            new CodeMeaning("NO_SIGNIFICANT_GROWTH", "No significant growth after 48 hrs"),
            new CodeMeaning("MIXED_GROWTH", "Mixed growth"),
            new CodeMeaning("CONTAMINATED", "Possible contamination"),
            new CodeMeaning("ORGANISM_ISOLATED", "Organism isolated"),
            new CodeMeaning("REJECTED", "Rejected, not cultured"));

    /** What each specimen group code means, for the <i>Columns</i> sheet. */
    static final List<CodeMeaning> SPECIMEN_MEANINGS = List.of(
            new CodeMeaning("BLOOD", "Blood"),
            new CodeMeaning("URINE", "Urine"),
            new CodeMeaning("OTHER", "Any other specimen (grouped; the site is not exported)"));

    /**
     * What each resistance phenotype code means (D51, D71, D73; plan S3b.12, pinned verbatim): the code, a colon, then
     * the culture form's own wording for it (the part in brackets of its {@code x-enum-labels} entry, or the whole label
     * with a lower-case first letter where the label has no code), and the standard name in brackets where the form's
     * wording differs from it (CRE only). These six cells are the only place in the file where an antibiotic or an
     * antibiotic class may be named: they name a kind of resistance, never a choice of treatment.
     */
    static final List<CodeMeaning> PHENOTYPE_MEANINGS = List.of(
            new CodeMeaning("ESBL", "ESBL: extended-spectrum beta-lactamase"),
            new CodeMeaning(
                    "CRE", "CRE: carbapenemase or carbapenem resistance (carbapenem-resistant Enterobacterales)"),
            new CodeMeaning("MBL", "MBL: metallo-beta-lactamase"),
            new CodeMeaning("MRSA", "MRSA: methicillin-resistant Staphylococcus aureus"),
            new CodeMeaning("VRE", "VRE: vancomycin-resistant enterococcus"),
            new CodeMeaning("ICR", "ICR: inducible clindamycin resistance"));

    /** One code of a coded column and its meaning. */
    record CodeMeaning(String code, String meaning) {}

    private final String header;
    private final String meaning;
    private final String format;

    CultureColumn(String header, String meaning, String format) {
        this.header = header;
        this.meaning = meaning;
        this.format = format;
    }

    /** The column header. */
    String header() {
        return header;
    }

    /** What the column holds, for the <i>Columns</i> sheet. */
    String meaning() {
        return meaning;
    }

    /** Its unit or text form, for the <i>Columns</i> sheet. */
    String format() {
        return format;
    }

    /** Shared text of the isolate columns. */
    private static final class Texts {

        static final String SCREEN_FORMAT = "true or false; empty when the culture has no isolate at this position";

        private Texts() {}

        /**
         * The form's "Other organism" label says "this list", which a reader outside the laboratory cannot see: the
         * meaning says which list (browser review S3b.12).
         */
        static final String OTHER_ORGANISM =
                "\"Other organism (not on this list)\" means an organism that is not on the laboratory's entry form list.";

        static String organism(int position) {
            return "Organism of isolate " + position + " (in the order reported), by its name in the culture form the"
                    + " result was entered on; empty when the culture has no isolate " + position + ". "
                    + OTHER_ORGANISM;
        }

        static String screen(int position) {
            return "Whether the resistance screen of isolate " + position + " was complete";
        }

        static String phenotypes(int position) {
            return "Resistance phenotypes detected in isolate " + position + ", as codes (see the codes below), several"
                    + " separated by a semicolon. Empty when none was detected or when the screen is not complete: the"
                    + " screen complete column tells the two apart";
        }
    }
}
