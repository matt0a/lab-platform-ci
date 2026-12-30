package gy.gov.moh.nphrl.labplatform.exports.internal;

/**
 * The explicit column allow-list of every export (plan S3.1), in file order: the CSV header, the Excel <i>Data</i>
 * sheet and the <i>Columns</i> sheet all come from here. Only these typed, de-identified fields ever leave the
 * database ({@link ExportJdbc} selects nothing else): never a patient code, an accession number, a row id, a user id or
 * login, a corrective action, a free-text value ({@code result.value_text}) or the JSON attributes.
 *
 * <p>Per result type: numeric tests fill {@code Value}, {@code Unit} and {@code Flags}; qualitative tests fill
 * {@code Interpretation} and, where the form has a numeric field (the optical density of the Dengue IgM ELISA and the
 * HIV Ag/Ab ELISA, the Syphilis RPR titre), {@code Value}.
 *
 * <p>Changing this list changes the files the departments receive (and the frontend's checks, S3.2): a reviewed change.
 */
enum ExportColumn {
    ROW("Row", "Row number in this file (replaces the accession number; not stable between exports)", "whole number"),
    TEST_CODE("Test code", "Code of the test", "text"),
    TEST("Test", "Name of the test", "text"),
    VALUE(
            "Value",
            "Measured value of a numeric test, or the numeric field of a qualitative test (optical density of the"
                    + " Dengue IgM ELISA and the HIV Ag/Ab ELISA; Syphilis RPR titre as 1:n)",
            "number, in the unit of the next column; decimal point"),
    UNIT("Unit", "Unit of the value (numeric tests)", "text"),
    INTERPRETATION("Interpretation", "Coded result of a qualitative test, e.g. POSITIVE, NEGATIVE, REACTIVE", "code"),
    FLAGS(
            "Flags",
            "Abnormal flags against the reference and critical ranges: LOW, HIGH, CRITICAL_LOW, CRITICAL_HIGH;"
                    + " several are separated by a semicolon; empty when none",
            "codes"),
    PRIORITY("Priority", "Sample priority: ROUTINE or URGENT", "code"),
    COLLECTED_AT("Collected", "When the sample was collected; empty when not recorded", Formats.TIME_FORMAT),
    RECEIVED_AT(
            "Received",
            "When the sample was received at the laboratory; decides which period a result belongs to",
            Formats.TIME_FORMAT),
    RELEASED_AT("Released", "When the result was released; empty while it is not released yet", Formats.TIME_FORMAT),
    TURNAROUND_HOURS(
            "Turnaround (hours)",
            "Released minus received, in hours; empty while the result is not released yet. The summary's turnaround"
                    + " figures use released results only, as the dashboard does",
            "number, rounded to 2 decimals; decimal point"),
    REGION("Region", "Administrative region of the patient (1 to 10)", "whole number"),
    SEX("Sex", "Sex of the patient: F, M or U (unknown)", "code"),
    AGE_BAND("Age band", "Age band of the patient, e.g. 25-34 or 65+", "text"),
    SYNTHETIC("Synthetic", "true for generated demonstration data (every MVP record)", "true or false");

    private final String header;
    private final String meaning;
    private final String format;

    ExportColumn(String header, String meaning, String format) {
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

    /** Shared text of the time columns. */
    static final class Formats {

        static final String TIME_FORMAT = "Guyana time (UTC-4). CSV: ISO 8601 with offset, e.g."
                + " 2026-11-16T09:30:00-04:00. Excel: a date and time cell";

        private Formats() {}
    }
}
