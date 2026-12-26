package gy.gov.moh.nphrl.labplatform.imports.internal;

/**
 * The fixed codes and sentences of the row validation (main-application plan 5c (c), (e), S5.7): a problem of one cell
 * or row after the reader. A sentence never holds anything of the file.
 *
 * <p>The plan names {@link #REQUIRED}, {@link #NOT_AN_ALLOWED_VALUE}, {@link #CHANGED_TO_A_TIME} (with its sentence),
 * {@link #SAMPLE_NOT_FOUND}, {@link #BEFORE_RECEIPT} and {@link #IN_THE_FUTURE}. A form's other failed keywords keep
 * the keyword as their code, as the plan writes the kit lot's ({@code pattern}, already {@link ReadCode#PATTERN}):
 * {@code minimum}, {@code maximum}, {@code type}, {@code false} (a field the form's rules forbid with this result),
 * {@code maxLength}, {@code minLength}, {@code multipleOf}; any keyword not listed is {@link #NOT_VALID}. Each is
 * listed in S5.7's evidence under "Plan against code".
 */
enum RowCode implements ProblemCode {

    /** A required value is missing: the form's {@code required} (directly or through its rules), or the release time. */
    REQUIRED("This value is required."),
    /** An enum cell names neither a code nor a label of the field (matched after normalising case and spaces). */
    NOT_AN_ALLOWED_VALUE("This value is not one of the allowed values."),
    /** An enum cell in clock-time form that is neither a code nor a label: Excel turned a titre label into a time. */
    CHANGED_TO_A_TIME(
            "Excel changed this value into a time. Format the titre column as Text and write the number after 1:,"
                    + " for example 8."),
    /** No sample with this accession number in the department: unknown, or another department's (the same code). */
    SAMPLE_NOT_FOUND("No sample with this accession number was found in this department."),
    /**
     * The same identity (the sample, with the file's one test) in more than one row of the file: every such row is
     * {@code INVALID} with this code on {@code accession_no} (plan 5c (e)). Set by the upload (S5.10) from S5.8's
     * classification, not by this class's checks.
     */
    DUPLICATE_IN_FILE("This sample appears in more than one row of this file."),
    /** The release time is before the sample's receipt. */
    BEFORE_RECEIPT("The release time is before the sample was received."),
    /** The release time is later than the upload. */
    IN_THE_FUTURE("The release time is in the future."),
    /** The form's {@code minimum} or {@code exclusiveMinimum}. */
    MINIMUM("This value is below the lowest plausible value.", "minimum"),
    /** The form's {@code maximum} or {@code exclusiveMaximum}. */
    MAXIMUM("This value is above the highest plausible value.", "maximum"),
    /** The form's {@code type}: for example a number with decimals in a whole-number field. */
    TYPE("This value has the wrong type.", "type"),
    /** A field the form's rules forbid with this result (the schema {@code false}). */
    FORBIDDEN("This value must be left empty for this result.", "false"),
    /** The form's {@code maxLength}. */
    TOO_LONG("This value is too long.", "maxLength"),
    /** The form's {@code minLength}. */
    TOO_SHORT("This value is too short.", "minLength"),
    /** The form's {@code multipleOf}. */
    TOO_MANY_DECIMALS("This value has too many decimal places.", "multipleOf"),
    /** The form's {@code pattern} on a value the reader did not already check. */
    PATTERN("This value is not in the form the template asks for.", "pattern"),
    /** Any other keyword of the form. */
    NOT_VALID("This value is not valid.");

    private final String sentence;
    private final String code;

    RowCode(String sentence) {
        this(sentence, null);
    }

    RowCode(String sentence, String code) {
        this.sentence = sentence;
        this.code = code;
    }

    @Override
    public String sentence() {
        return sentence;
    }

    @Override
    public String code() {
        return code == null ? name() : code;
    }

    /** The code of a failed keyword of the form. */
    static RowCode ofKeyword(String keyword) {
        return switch (keyword) {
            case "required" -> REQUIRED;
            case "enum", "const" -> NOT_AN_ALLOWED_VALUE;
            case "minimum", "exclusiveMinimum" -> MINIMUM;
            case "maximum", "exclusiveMaximum" -> MAXIMUM;
            case "type" -> TYPE;
            case "false" -> FORBIDDEN;
            case "maxLength" -> TOO_LONG;
            case "minLength" -> TOO_SHORT;
            case "multipleOf" -> TOO_MANY_DECIMALS;
            case "pattern" -> PATTERN;
            default -> NOT_VALID;
        };
    }
}
