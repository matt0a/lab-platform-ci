package gy.gov.moh.nphrl.labplatform.imports.internal;

/**
 * A fixed problem code of a file's row and its fixed sentence (main-application plan 5c (c), (d)): the reader's
 * ({@link ReadCode}) and the row validation's ({@link RowCode}). Neither ever holds anything of the file.
 */
interface ProblemCode {

    /** The code as stored in {@code import_row.problems} and answered. */
    String code();

    /** The fixed sentence shown for it. */
    String sentence();
}
