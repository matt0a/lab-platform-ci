package gy.gov.moh.nphrl.labplatform.seed.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.config.ResultForms.AttributeError;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * How {@code ClinicalSeedIT} and {@code MicroSeedIT} report stored results whose attributes fail the strict result
 * form validator (plan M1.8, same rule as C30). An {@link AttributeError} holds no stored value, but its
 * {@code pointer} names the submitted member for an {@code additionalProperties} error, and a member name is stored
 * text too. So each error is printed as its rule (the JSON Schema keyword) and a field path built from the schema only:
 * the {@code location} for {@code additionalProperties} (the object holding the member, never the member's name), the
 * {@code pointer} otherwise (every form schema has {@code additionalProperties: false}, so other pointers hold only
 * schema property names, required names and array indices).
 *
 * <p>That relies on every form schema refusing extra members, so the path is also checked on its own, as the
 * production twin {@code ResultService.fieldError} checks it (privacy note N6 of review unit M1-U3): only a plain
 * pointer of form field names, array positions and antibiotic codes ({@link #PLAIN_POINTER}, the same pattern) is
 * printed; anything else is printed as the fixed phrase "(the attributes object)".
 *
 * <p>Which results are invalid is the seed tests' own decision (a result is invalid when the validator returns any
 * error); only what a failure prints is decided here. {@link InvalidStoredAttributesTest} proves it.
 */
final class InvalidStoredAttributes {

    /** At most this many invalid results are listed one by one; the rest are counted. */
    static final int LISTED = 50;

    /** The same pattern as {@code ResultService.PLAIN_POINTER}: field names, array positions, antibiotic codes. */
    static final Pattern PLAIN_POINTER =
            Pattern.compile("(/([a-z][a-z0-9_]{0,63}|0|[1-9][0-9]{0,3}|[A-Z][A-Z0-9_]{0,31}))*");

    private static final String ATTRIBUTES_OBJECT = "(the attributes object)";

    private InvalidStoredAttributes() {}

    /** One invalid result, described by its test code (from the configuration) and each error's rule and path. */
    static String describe(String testCode, List<AttributeError> errors) {
        return testCode + ": "
                + errors.stream()
                        .map(error -> error.keyword() + " at " + schemaPath(error))
                        .collect(Collectors.joining(", "));
    }

    /** The field path without any submitted member name; anything but a plain pointer is the fixed phrase. */
    static String schemaPath(AttributeError error) {
        String path = "additionalProperties".equals(error.keyword()) ? error.location() : error.pointer();
        return path == null || path.isEmpty() || !PLAIN_POINTER.matcher(path).matches() ? ATTRIBUTES_OBJECT : path;
    }

    /** The failure message: counts and the descriptions only. */
    static String message(int checked, List<String> invalid) {
        StringBuilder message = new StringBuilder()
                .append(invalid.size())
                .append(" of ")
                .append(checked)
                .append(" stored results fail the result form validator (stored values and member names are not"
                        + " printed).");
        for (int i = 0; i < Math.min(LISTED, invalid.size()); i++) {
            message.append(System.lineSeparator())
                    .append("  invalid result ")
                    .append(i + 1)
                    .append(": ")
                    .append(invalid.get(i));
        }
        if (invalid.size() > LISTED) {
            message.append(System.lineSeparator())
                    .append("  and ")
                    .append(invalid.size() - LISTED)
                    .append(" more invalid results");
        }
        return message.toString();
    }

    /** Asserts that no result was invalid; on failure the message is {@link #message} alone. */
    static void assertNoneInvalid(int checked, List<String> invalid) {
        assertThat(invalid.size())
                .withFailMessage(() -> message(checked, invalid))
                .isZero();
    }
}
