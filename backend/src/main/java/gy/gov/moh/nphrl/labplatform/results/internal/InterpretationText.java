package gy.gov.moh.nphrl.labplatform.results.internal;

import java.util.regex.Pattern;

/**
 * The text check of an interpretation setting's texts (main-application plan, stage 7, design choice (b)): letters,
 * digits, the space and {@code . , : ; ( ) / + _ -} only, from 1 character up to the column's length (guideline 200,
 * parameter set name 120, software version 40). The characters are checked here, in the writer; the database checks the
 * length only ({@code interpretation_setting_*_check}). A refusal names the field, never the text.
 */
final class InterpretationText {

    /** {@code guideline_text}: at most 200 characters. */
    static final int GUIDELINE_MAX = 200;

    /** {@code parameter_set_name}: at most 120 characters. */
    static final int PARAMETER_SET_NAME_MAX = 120;

    /** {@code software_version}: at most 40 characters. */
    static final int SOFTWARE_VERSION_MAX = 40;

    /** The plan's pattern {@code ^[\p{L}\p{N} .,:;()/+_-]{1,200}$}; the length is then narrowed per field. */
    private static final Pattern ALLOWED = Pattern.compile("[\\p{L}\\p{N} .,:;()/+_-]{1,200}");

    private InterpretationText() {}

    /** True if {@code text} is non-null, at most {@code maxLength} characters long and holds only allowed characters. */
    static boolean allowed(String text, int maxLength) {
        return text != null
                && text.length() <= maxLength
                && ALLOWED.matcher(text).matches();
    }

    /**
     * {@code text} itself if it is null (the column is optional) or {@linkplain #allowed allowed}.
     *
     * @throws IllegalArgumentException naming {@code field} only, never the text
     */
    static String checked(String field, String text, int maxLength) {
        if (text != null && !allowed(text, maxLength)) {
            throw new IllegalArgumentException("The interpretation setting's " + field + " must be 1 to " + maxLength
                    + " letters, digits, spaces or . , : ; ( ) / + _ -");
        }
        return text;
    }
}
