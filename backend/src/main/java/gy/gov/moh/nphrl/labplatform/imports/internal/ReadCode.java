package gy.gov.moh.nphrl.labplatform.imports.internal;

/**
 * The fixed codes and sentences of the CSV reader (main-application plan 5c (a), (c), S5.5, with Erratum 1's E5 to E7
 * and E19): a refusal of the whole file, or a problem of one cell or row. A sentence never holds anything of the file:
 * no cell, no header text, no position, no file name.
 *
 * <p>Every code is the plan's, written as the plan writes it ({@link #code()}), except two that the plan gives as a
 * refusal without a name: {@link #NUL_BYTE} ("a NUL byte refuses the file", 5c (c) "Reading safely") and
 * {@link #NOT_READABLE_CSV} (Commons CSV's own failures "are still mapped to fixed codes and never echoed", Erratum 1
 * E7; "any other I/O failure from Commons CSV keeps its own code", E5). Both are listed in S5.5's evidence under "Plan
 * against code".
 */
enum ReadCode implements ProblemCode {

    // ---- the whole file is refused ----

    /** A byte that is not valid UTF-8, anywhere (decoded whole before any row, E6). */
    ENCODING_NOT_UTF8(Scope.FILE, "Save the file as CSV UTF-8."),
    /** A NUL character, anywhere in the decoded text: the plan's refusal without a name (see the class comment). */
    NUL_BYTE(Scope.FILE, "This file holds a character that a CSV file never holds. Save it again as CSV UTF-8."),
    /** The header row holds {@code ;} and no {@code ,}: saved with the regional list separator. */
    WRONG_SEPARATOR(Scope.FILE, "Save the file as CSV (Comma delimited)."),
    /** The header row is not exactly the profile's (plan 5c (a)); names no header and no position. */
    HEADER_NOT_THE_TEMPLATE(
            Scope.FILE,
            "This file is not the template for this test. Download the template and copy your results into it."),
    /** A record longer than the record limit, as E5 measures it, or the allocation guard (E5). */
    RECORD_TOO_LONG(Scope.FILE, "A row of this file is too long to be read. Check the file and upload it again."),
    /** More data rows than the row limit, counted by the reader (never Commons CSV's {@code setMaxRows}, E5). */
    TOO_MANY_ROWS(Scope.FILE, "This file has more rows than one upload can take. Split it into smaller files."),
    /** Reading would pass the request's parse deadline ({@code D - write-allowance}, plan 5c (c) phase 2). */
    FILE_TOO_SLOW_TO_READ(Scope.FILE, "This file took too long to read. Split it into smaller files."),
    /**
     * Commons CSV could not read the text (an unclosed quote, a character after a closing quote): the plan's refusal
     * without a name (see the class comment).
     */
    NOT_READABLE_CSV(Scope.FILE, "This file could not be read as CSV. Save it again as CSV UTF-8."),

    // ---- one cell or row ----

    /** A non-empty cell beyond the profile's last column; the cell is never kept (plan 5c (d)). */
    EXTRA_CELL(
            Scope.ROW, "This row has a value beyond the template's last column. Remove it and upload the file again."),
    /** A cell longer than the cell limit; the cell is never kept. */
    CELL_TOO_LONG(Scope.CELL, "This value is too long."),
    /**
     * Not a plain decimal ({@code -?digits[.digits]}): no exponent, no thousands separator. A number column of either
     * JSON type (number or integer) is read by this one grammar; that an integer field holds a whole number is the form's
     * validation (S5.7).
     */
    NOT_A_NUMBER(Scope.CELL, "Write numbers as plain decimals."),
    /**
     * A plain decimal outside the request body's number bounds (deferred item 51, {@code JsonRequestReader}): more than
     * {@code MAX_NUMBER_LENGTH} characters, a scale beyond {@code MAX_NUMBER_SCALE}, more than {@code MAX_INTEGER_DIGITS}
     * digits before the point or more than {@code MAX_NUMBER_PRECISION} significant digits. Added by S5.7: the plan
     * gives the bounds but no code, so the name is {@code JsonRequestReader}'s own constant's.
     */
    NUMBER_OUT_OF_BOUNDS(Scope.CELL, "This number is too large, too small or has too many digits."),
    /** Not {@code YYYY-MM-DD HH:MM} with optional seconds (or, for a date column, {@code YYYY-MM-DD}), a real date. */
    DATE_NOT_YEAR_MONTH_DAY(
            Scope.CELL,
            "Excel changed the date. Format the released_at column as Text, then write dates as 2027-01-04 10:30."),
    /** Not {@code TRUE}, {@code FALSE}, {@code true} or {@code false}. */
    NOT_TRUE_OR_FALSE(Scope.CELL, "Write TRUE or FALSE."),
    /**
     * A code that does not have its field's pattern (the kit lot): the plan's pair "({@code kit_lot}, {@code pattern})"
     * (5c (c), the Excel table), so its written code is the schema keyword {@code pattern}.
     */
    PATTERN(Scope.CELL, "This value is not in the form the template asks for.", "pattern");

    /** What a code refers to. */
    enum Scope {
        /** The whole file is refused: no row is kept. */
        FILE,
        /** A row: the row is invalid. */
        ROW,
        /** A cell: the row is invalid and the cell is not kept. */
        CELL
    }

    private final Scope scope;
    private final String sentence;
    private final String code;

    ReadCode(Scope scope, String sentence) {
        this(scope, sentence, null);
    }

    ReadCode(Scope scope, String sentence, String code) {
        this.scope = scope;
        this.sentence = sentence;
        this.code = code;
    }

    Scope scope() {
        return scope;
    }

    /** The fixed sentence shown for this code. */
    @Override
    public String sentence() {
        return sentence;
    }

    /** The code as stored and answered: the constant's name, or the plan's spelling where it differs. */
    @Override
    public String code() {
        return code == null ? name() : code;
    }
}
